package org.assemblyengine.engine.plan.compose;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.sync.protocol.Nbt;
import org.assemblyengine.sync.protocol.Registry;

/// What the plan makes of the payload text of a part: whether the text is one the plan can use, the
/// first cause that keeps its block from taking it, and the payload the part's cells are planned
/// with. A text sets the tags at the paths of its block's family's `design_set`, which the plan
/// writes into the family's default payload, and the plan holds the result to the quota a client
/// reads a block entity's update tag under.
///
/// An instance caches what it works out by block and text, so a box of cells that one part fills is
/// judged once. It is not safe to share between threads.
public final class PartPayloads {
  /// The quota a client reads the update tag of a block entity under.
  private static final long QUOTA = 2_097_152L;

  /// What the update tag holds besides the payload (its keys and the block entity's own fields) is
  /// charged against the same quota.
  private static final long RESERVED = 65_536L;

  /// The most a planned payload may be charged.
  static final long BOUND = QUOTA - RESERVED;

  private static final int FLOAT = 5;
  private static final int DOUBLE = 6;
  private static final int ARRAY_LENGTH_BYTES = 4;
  private static final int STRING_LENGTH_BYTES = 2;
  private static final Plan NO_PAYLOAD = new Plan.Planned(Optional.empty());

  /// What a block makes of a part's payload text.
  public sealed interface Plan {
    /// The block takes the part: the payload its cells are planned with, empty when the block has
    /// none.
    ///
    /// @param payload the planned payload in the base64 form of the sync protocol
    record Planned(Optional<String> payload) implements Plan {}

    /// The block does not take the part, for the cause of `AE5001` that names why.
    ///
    /// @param cause the first cause that holds
    record Refused(Cause cause) implements Plan {}
  }

  /// A block and the payload text a part gives it, which the cache is keyed by.
  private record Key(String block, Optional<String> text) {}

  /// What reading a payload text gave: the tree, or none when the text is not a payload text.
  private record Read(Optional<Nbt.Compound> tree) {}

  private final Registry registry;
  private final Map<String, String> defaults;
  private final Map<String, List<List<String>>> designSets;
  private final Map<String, Read> texts = new LinkedHashMap<>();
  private final Map<Key, Plan> plans = new LinkedHashMap<>();

  /// A judge of the parts of a site against its registry dump and its block pack families.
  ///
  /// @param registry the registry dump, which says which blocks have a block entity
  /// @param defaults the `default_payload` of each family that declares one, by block id
  /// @param designSets the `design_set` of each family that declares one, by block id
  public PartPayloads(
      Registry registry, Map<String, String> defaults, Map<String, List<List<String>>> designSets) {
    this.registry = registry;
    this.defaults = defaults;
    this.designSets = designSets;
  }

  /// Whether the part's payload text is not one the plan can plan: the text breaks the grammar or a
  /// limit of it, or the payload it makes is charged more than the client's quota allows. A part
  /// with no text is never invalid, and the charge is judged only for a block with a block entity
  /// whose family has a default payload, whatever else is wrong with the text.
  public boolean invalid(Part part) {
    if (part.payload().isEmpty()) {
      return false;
    }

    Optional<Nbt.Compound> design = tree(part.payload().get());
    if (design.isEmpty()) {
      return true;
    }

    return overBound(part.content().block(), design.get());
  }

  /// What the block of a set cell makes of the payload text of the part that set it. The text must
  /// be one the plan can plan.
  public Plan plan(Lowered.SetCell cell) {
    return plans.computeIfAbsent(new Key(cell.block(), cell.payload()), this::judged);
  }

  /// Every cause of `AE5001` that a set cell's own block gives: the registry dump does not list it,
  /// it does not take the part's payload text, or it does not take a property the part sets.
  public SortedSet<Cause> causes(Lowered.SetCell cell) {
    var causes = new TreeSet<Cause>();
    Registry.Family family = registry.blocks().get(cell.block());
    if (family == null) {
      causes.add(Cause.UNLISTED_BLOCK);
      return causes;
    }

    // Payload validation reports the first applicable cause for this block and text.
    if (plan(cell) instanceof Plan.Refused refused) {
      causes.add(refused.cause());
    }
    if (!Composition.valid(cell.properties(), family.states())) {
      causes.add(Cause.INVALID_STATE);
    }
    return causes;
  }

  /// The first cause that keeps the block from taking the part, or the payload its cells are
  /// planned with: a text on a block with no block entity, a block entity with no default payload
  /// to write, and a text that names a tag the family does not let a design set or gives one of
  /// another type.
  private Plan judged(Key key) {
    String block = key.block();
    Registry.Family family = registry.blocks().get(block);
    if (family == null) {
      return NO_PAYLOAD;
    }

    if (!family.traits().blockEntity()) {
      return key.text().isPresent() ? new Plan.Refused(Cause.NO_BLOCK_ENTITY) : NO_PAYLOAD;
    }

    String base = defaults.get(block);
    if (base == null) {
      return new Plan.Refused(Cause.BLOCK_ENTITY);
    }
    if (key.text().isEmpty()) {
      return new Plan.Planned(Optional.of(base));
    }

    return designed(block, base, tree(key.text().get()).orElseThrow(PartPayloads::unchecked));
  }

  /// The plan of a text that sets tags: the first of the cause that the family has no `design_set`
  /// or the text names a tag outside it, the cause that a tag has another type than the default's,
  /// and the default payload with the tags the text gives replaced.
  private Plan designed(String block, String base, Nbt.Compound design) {
    List<List<String>> paths = designSets.getOrDefault(block, List.of());
    if (paths.isEmpty() || undeclared(design, paths, List.of())) {
      return new Plan.Refused(Cause.UNDECLARED_FIELD);
    }

    // A design set needs a default payload the read decoded, so the base is a payload.
    Nbt.Compound root = Nbt.parse(base).orElseThrow(PartPayloads::unchecked);
    if (mistyped(root, design, paths)) {
      return new Plan.Refused(Cause.FIELD_TYPE);
    }

    return new Plan.Planned(Optional.of(Nbt.encode(overlay(root, design, paths))));
  }

  /// Whether an entry of the compound lies outside every design-set tag and is not a compound on
  /// the way to one. An entry at or below a design-set path is not judged here.
  private static boolean undeclared(
      Nbt.Compound compound, List<List<String>> paths, List<String> above) {
    for (Map.Entry<String, Nbt.Tag> entry : compound.entries().entrySet()) {
      List<String> at = append(above, entry.getKey());
      if (paths.stream().anyMatch(path -> startsWith(at, path))) {
        continue;
      }

      boolean onTheWay = paths.stream().anyMatch(path -> startsWith(path, at));
      if (!onTheWay
          || !(entry.getValue() instanceof Nbt.Compound child)
          || undeclared(child, paths, at)) {
        return true;
      }
    }
    return false;
  }

  /// Whether the design holds, at a design-set path, a tag of another type than the base's, or a
  /// list with an element whose type is not the element type of the base's list. A list with no
  /// element is not judged by its elements.
  private static boolean mistyped(
      Nbt.Compound base, Nbt.Compound design, List<List<String>> paths) {
    for (List<String> path : paths) {
      Optional<Nbt.Tag> given = find(design, path);
      if (given.isEmpty()) {
        continue;
      }

      Nbt.Tag wanted = find(base, path).orElseThrow(PartPayloads::unchecked);
      if (PayloadText.typeOf(given.get()) != PayloadText.typeOf(wanted)) {
        return true;
      }

      if (given.get() instanceof Nbt.Listed list
          && !list.elements().isEmpty()
          && wanted instanceof Nbt.Listed wantedList
          && list.elementType() != wantedList.elementType()) {
        return true;
      }
    }
    return false;
  }

  /// The base with the tag the design holds at each design-set path put in its place.
  private static Nbt.Compound overlay(
      Nbt.Compound base, Nbt.Compound design, List<List<String>> paths) {
    Nbt.Compound result = base;
    for (List<String> path : paths) {
      Optional<Nbt.Tag> given = find(design, path);
      if (given.isPresent()) {
        result = put(result, path, 0, given.get());
      }
    }
    return result;
  }

  /// Whether the payload the part's text makes is charged more than the bound, when its block has a
  /// block entity and a family with a default payload the plan can read.
  private boolean overBound(String block, Nbt.Compound design) {
    Registry.Family family = registry.blocks().get(block);
    String base = defaults.get(block);
    if (family == null || !family.traits().blockEntity() || base == null) {
      return false;
    }

    // A default payload nothing reads as a tree is a payload the server refuses, and it has no
    // charge to work out.
    Optional<Nbt.Compound> root = Nbt.parse(base);
    return root.isPresent()
        && charge(overlay(root.get(), design, designSets.getOrDefault(block, List.of()))) > BOUND;
  }

  /// The tree a payload text writes, or none when it is not a payload text.
  private Optional<Nbt.Compound> tree(String text) {
    return texts.computeIfAbsent(text, source -> new Read(PayloadText.read(source))).tree();
  }

  /// What a client's reader charges against its quota for a payload: each tag it makes has a charge
  /// of its own, and a list, an array, a string and a compound's names add to it by their length,
  /// so the charge is not the length of the text or of the bytes.
  static long charge(Nbt.Compound root) {
    return charge((Nbt.Tag) root);
  }

  /// The charge of a tag: its own, and for a list or a compound that of everything inside it.
  private static long charge(Nbt.Tag tag) {
    return switch (tag) {
      case Nbt.Raw raw -> chargeRaw(raw);
      case Nbt.Listed list ->
          37
              + 4L * list.elements().size()
              + list.elements().stream().mapToLong(PartPayloads::charge).sum();
      case Nbt.Compound compound ->
          48
              + compound.entries().entrySet().stream()
                  .mapToLong(entry -> 64 + 2L * entry.getKey().length() + charge(entry.getValue()))
                  .sum();
    };
  }

  /// The charge of a tag the sync protocol holds as its bytes: a number, a string or an array.
  private static long chargeRaw(Nbt.Raw raw) {
    return switch (raw.type()) {
      case PayloadText.BYTE -> 9;
      case PayloadText.SHORT -> 10;
      case PayloadText.INT, FLOAT -> 12;
      case PayloadText.LONG, DOUBLE -> 16;
      // An array holds its element count and then its elements, which are charged by their width.
      case PayloadText.BYTE_ARRAY, PayloadText.INT_ARRAY, PayloadText.LONG_ARRAY ->
          24 + raw.bytes().length() - ARRAY_LENGTH_BYTES;
      case PayloadText.STRING -> 36 + 2L * utf16Units(raw.bytes());
      default -> throw new EngineFault("payload-tag-type", "no such tag type " + raw.type());
    };
  }

  /// The UTF-16 units of a string tag held as the two bytes of its length and its modified UTF-8:
  /// the bytes that begin a character, since a supplementary character is two three-byte units.
  private static long utf16Units(String bytes) {
    return bytes.substring(STRING_LENGTH_BYTES).chars().filter(b -> (b & 0xC0) != 0x80).count();
  }

  /// The tag at a path of names from the root, through compounds only.
  private static Optional<Nbt.Tag> find(Nbt.Compound root, List<String> path) {
    Nbt.Tag at = root;
    for (String name : path) {
      if (!(at instanceof Nbt.Compound compound) || !compound.entries().containsKey(name)) {
        return Optional.empty();
      }
      at = compound.entries().get(name);
    }
    return Optional.of(at);
  }

  /// A copy of the compound with the tag at the path from the name at `at` on set to the value,
  /// making the compounds on the way that it lacks.
  private static Nbt.Compound put(Nbt.Compound compound, List<String> path, int at, Nbt.Tag value) {
    SortedMap<String, Nbt.Tag> entries = new TreeMap<>(CodePointOrder.INSTANCE);
    entries.putAll(compound.entries());

    String name = path.get(at);
    if (at == path.size() - 1) {
      entries.put(name, value);
    } else {
      Nbt.Tag below = entries.get(name);
      Nbt.Compound child =
          below instanceof Nbt.Compound existing
              ? existing
              : new Nbt.Compound(new TreeMap<>(CodePointOrder.INSTANCE));
      entries.put(name, put(child, path, at + 1, value));
    }
    return new Nbt.Compound(entries);
  }

  /// Whether `longer` begins with all of `prefix`, as a path equal to it does.
  private static boolean startsWith(List<String> longer, List<String> prefix) {
    return longer.size() >= prefix.size() && longer.subList(0, prefix.size()).equals(prefix);
  }

  private static List<String> append(List<String> path, String name) {
    var longer = new ArrayList<>(path);
    longer.add(name);
    return longer;
  }

  private static EngineFault unchecked() {
    return new EngineFault("payload-checked", "a payload the plan reads was checked before");
  }
}

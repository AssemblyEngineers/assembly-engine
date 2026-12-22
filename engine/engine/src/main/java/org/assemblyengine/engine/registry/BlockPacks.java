package org.assemblyengine.engine.registry;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.registry.Family.Behavior;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Nbt;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.Physics;

/// The block packs among a site's checked components: each one's `families.json`, read from the
/// bytes of its jar, and the rules between packs. It is the block pack part of the component load
/// and reads data only, so it loads no class.
final class BlockPacks {
  private static final List<String> FAMILY_OPTIONAL =
      List.of(
          "connections",
          "corner",
          "default_payload",
          "design_set",
          "merge",
          "physics",
          "post",
          "raises_post");
  // A payload holds none of these, so no path of a mask or a design set starts with one.
  private static final Set<String> NOT_IN_A_PAYLOAD = Set.of("id", "x", "y", "z");
  private static final List<String> MASK = List.of("fields", "properties", "transition");
  private static final List<String> CONNECTION =
      List.of("connected", "direction", "neighbors", "unconnected");
  private static final List<String> POST = List.of("lowered", "property", "raised");
  private static final List<String> CORNER =
      List.of(
          "facing",
          "half",
          "inner_left",
          "inner_right",
          "outer_left",
          "outer_right",
          "property",
          "straight");
  private static final String DIRECTION_RULE = "must be a direction";
  private static final String ROLE_RULE = "must be a role";
  private static final String PROPERTIES_RULE = "must have at least one member";
  // The kinds of `families.json`, which are the lowercase names of the enums the registry dump
  // uses.
  private static final Map<String, Registry.Direction> DIRECTIONS =
      byName(Registry.Direction.values());
  private static final Map<String, Physics.Role> ROLES = byName(Physics.Role.values());
  // The directions of a post's four sides, each of which needs one rule.
  private static final List<Registry.Direction> SIDES =
      List.of(
          Registry.Direction.NORTH,
          Registry.Direction.SOUTH,
          Registry.Direction.WEST,
          Registry.Direction.EAST);

  private BlockPacks() {}

  /// One family as its pack declares it.
  ///
  /// @param value the value of the block id's member of `families.json`
  /// @param mask its `mask`
  /// @param defaultPayload its `default_payload`, when it has one
  /// @param behavior the rules of its connections, physics, post and corner
  /// @param merge its `merge` in the order it lists it, when it declares one, even an empty one
  /// @param designSet its `design_set` in the order it lists it, when it declares one, even an
  ///   empty one
  record Declaration(
      JsonValue value,
      Mask mask,
      Optional<String> defaultPayload,
      Behavior behavior,
      Optional<List<String>> merge,
      Optional<List<List<String>>> designSet) {}

  /// A block pack whose `families.json` keeps its schema.
  ///
  /// @param id the component id
  /// @param path the jar's path, relative to the site directory
  /// @param families its declarations by block id
  private record Pack(String id, String path, SortedMap<String, Declaration> families) {
    private Pack {
      families = Collections.unmodifiableSortedMap(new TreeMap<>(families));
    }
  }

  /// What reading every pack's `families.json` gave.
  ///
  /// @param kept the packs whose file keeps its schema
  /// @param unread a finding for each pack whose file is no value or does not keep its schema
  private record Packs(List<Pack> kept, List<Finding> unread) {
    private Packs {
      kept = List.copyOf(kept);
      unread = List.copyOf(unread);
    }
  }

  /// Checks the block packs among components whose lock, jars and libraries keep their rules.
  ///
  /// The checks run in two stages, and a finding in the first ends the check before the second:
  /// each pack's `families.json` reads and keeps its schema and no block is declared by two packs,
  /// and then each family keeps the rules between its own members and those of the families it
  /// names.
  ///
  /// @param held each such component's jar, by component id
  static Outcome<List<Family>> check(SortedMap<String, Jar.Held> held) {
    Packs packs = readPacks(held);

    List<Finding> unusable =
        Stream.concat(packs.unread().stream(), sharedBlocks(packs.kept()).stream()).toList();
    if (!unusable.isEmpty()) {
      return new Outcome.Refused<>(unusable);
    }

    List<Finding> broken = familyRules(packs.kept());
    if (!broken.isEmpty()) {
      return new Outcome.Refused<>(broken);
    }

    return new Outcome.Done<>(families(packs.kept()));
  }

  /// Reads the `families.json` of each pack that has one.
  private static Packs readPacks(SortedMap<String, Jar.Held> held) {
    var kept = new ArrayList<Pack>();
    var unread = new ArrayList<Finding>();

    for (Map.Entry<String, Jar.Held> entry : held.entrySet()) {
      String id = entry.getKey();
      Jar.Held jar = entry.getValue();
      Optional<Reading<SortedMap<String, Declaration>>> read =
          jar.families().map(bytes -> read(bytes, jar.path()));
      if (read.isEmpty()) {
        continue;
      }

      switch (read.get()) {
        case Reading.Refused<SortedMap<String, Declaration>> broken ->
            unread.add(
                new Finding.Named(
                    Code.BLOCK_PACK_FILE,
                    broken.refusal().cause(),
                    new Place.WholeFile(jar.path()),
                    id));
        case Reading.Accepted<SortedMap<String, Declaration>> declared ->
            kept.add(new Pack(id, jar.path(), declared.value()));
      }
    }

    return new Packs(kept, unread);
  }

  /// A finding for each pack that declares a block another pack also declares. Only the packs whose
  /// file keeps its schema are compared.
  private static List<Finding> sharedBlocks(List<Pack> packs) {
    var declaring = new TreeMap<String, List<Pack>>(CodePointOrder.INSTANCE);
    for (Pack pack : packs) {
      for (String block : pack.families().keySet()) {
        declaring.computeIfAbsent(block, _ -> new ArrayList<>()).add(pack);
      }
    }

    return declaring.entrySet().stream()
        .filter(shared -> shared.getValue().size() > 1)
        .flatMap(shared ->
            shared.getValue().stream()
                .map(pack -> family(Cause.SHARED_FAMILY, pack, shared.getKey())))
        .toList();
  }

  /// A finding for each rule a family breaks: its transition, its connections and corner, its post
  /// and its merge.
  private static List<Finding> familyRules(List<Pack> packs) {
    // Each block now has at most one declaration, so a transition is checked against it alone,
    // and a family's connections and post with it.
    var declarations = new TreeMap<String, Declaration>(CodePointOrder.INSTANCE);
    packs.forEach(pack -> declarations.putAll(pack.families()));

    return packs.stream().flatMap(pack -> packRules(pack, declarations).stream()).toList();
  }

  /// A finding for each rule a family of the pack breaks, in the order of the blocks.
  private static List<Finding> packRules(Pack pack, Map<String, Declaration> declarations) {
    var findings = new ArrayList<Finding>();
    for (Map.Entry<String, Declaration> family : pack.families().entrySet()) {
      String block = family.getKey();
      for (Cause cause : brokenRules(block, family.getValue(), declarations)) {
        findings.add(family(cause, pack, block));
      }
    }
    return findings;
  }

  /// The rules a family breaks, in the order of the checks: transition, connections, corner, post,
  /// merge, design set.
  private static List<Cause> brokenRules(
      String block, Declaration declaration, Map<String, Declaration> declarations) {
    return Stream.of(
            transitionRules(block, declaration, declarations),
            connectionRules(declaration),
            cornerRules(declaration.behavior()),
            postRules(declaration.behavior()),
            mergeRules(declaration),
            designRules(declaration))
        .flatMap(List::stream)
        .toList();
  }

  /// A `design_set` is checked with the rest: it lists a path, no path repeats or contains another,
  /// none is a field the mask names or lies on one, and the default payload holds a tag at each
  /// path. A family has one finding of each cause, however many of its paths break the rule.
  private static List<Cause> designRules(Declaration declaration) {
    if (declaration.designSet().isEmpty()) {
      return List.of();
    }

    List<List<String>> paths = declaration.designSet().get();
    var causes = new ArrayList<Cause>();
    if (paths.isEmpty()) {
      causes.add(Cause.EMPTY_DESIGN_SET);
    }
    if (overlapping(paths)) {
      causes.add(Cause.OVERLAPPING_DESIGN_SET);
    }
    if (masked(paths, declaration.mask().fields())) {
      causes.add(Cause.MASKED_DESIGN_SET);
    }
    // The schema gives a design set a default payload, so the payload is always there.
    if (!sampled(declaration.defaultPayload().orElseThrow(), paths)) {
      causes.add(Cause.UNSAMPLED_DESIGN_SET);
    }
    return causes;
  }

  /// Whether a path is equal to another or the prefix of another.
  private static boolean overlapping(List<List<String>> paths) {
    for (int first = 0; first < paths.size(); first++) {
      for (int second = first + 1; second < paths.size(); second++) {
        if (startsWith(paths.get(first), paths.get(second))
            || startsWith(paths.get(second), paths.get(first))) {
          return true;
        }
      }
    }
    return false;
  }

  /// Whether a path is equal to a masked field, a prefix of one, or has one as its prefix. The game
  /// keeps a masked tag from the cell on every write, so the design's value of it would be written
  /// once and then ignored.
  private static boolean masked(List<List<String>> paths, List<List<String>> fields) {
    return paths.stream()
        .anyMatch(path ->
            fields.stream().anyMatch(field -> startsWith(path, field) || startsWith(field, path)));
  }

  /// Whether the payload is one the protocol accepts and holds a tag at each path, none of them a
  /// list with no element. An empty list has no element type, so a sample proves nothing of the
  /// elements a design gives it.
  private static boolean sampled(String payload, List<List<String>> paths) {
    Optional<Nbt.Compound> root = Nbt.parse(payload);
    if (root.isEmpty()) {
      return false;
    }

    return paths.stream()
        .allMatch(path ->
            tagAt(root.get(), path)
                .filter(tag -> !(tag instanceof Nbt.Listed list && list.elements().isEmpty()))
                .isPresent());
  }

  /// The tag at a path of names from the root, through compounds only.
  private static Optional<Nbt.Tag> tagAt(Nbt.Compound root, List<String> path) {
    Nbt.Tag at = root;
    for (String name : path) {
      if (!(at instanceof Nbt.Compound compound) || !compound.entries().containsKey(name)) {
        return Optional.empty();
      }
      at = compound.entries().get(name);
    }
    return Optional.of(at);
  }

  /// Whether `longer` begins with all of `prefix`, as a path equal to it does.
  private static boolean startsWith(List<String> longer, List<String> prefix) {
    return longer.size() >= prefix.size() && longer.subList(0, prefix.size()).equals(prefix);
  }

  /// The family's `transition` lists a block that does not list the family's block back.
  private static List<Cause> transitionRules(
      String block, Declaration declaration, Map<String, Declaration> declarations) {
    return symmetric(block, declaration, declarations)
        ? List.of()
        : List.of(Cause.ASYMMETRIC_TRANSITION);
  }

  /// A connection rule or the corner predicts a property the family's mask does not own.
  private static List<Cause> connectionRules(Declaration declaration) {
    Behavior behavior = declaration.behavior();
    var predicted = new ArrayList<>(behavior.connections().keySet());
    behavior.corner().ifPresent(corner -> predicted.add(corner.property()));

    boolean masked = declaration.mask().properties().containsAll(predicted);
    return masked ? List.of() : List.of(Cause.UNMASKED_CONNECTION);
  }

  /// The family's corner predicts a property that a connection rule or its post also predicts, so
  /// the two would overwrite each other.
  private static List<Cause> cornerRules(Behavior behavior) {
    boolean repeated =
        behavior
            .corner()
            .map(Corner::property)
            .filter(property ->
                behavior.connections().containsKey(property)
                    || behavior.post().map(Post::property).equals(Optional.of(property)))
            .isPresent();
    return repeated ? List.of(Cause.PREDICTED_CORNER) : List.of();
  }

  /// The family's post predicts a property a connection rule predicts, or has no rule for each of
  /// its four sides.
  private static List<Cause> postRules(Behavior behavior) {
    Optional<Post> post = behavior.post();
    if (post.isEmpty()) {
      return List.of();
    }

    var causes = new ArrayList<Cause>();
    if (behavior.connections().containsKey(post.get().property())) {
      causes.add(Cause.PREDICTED_POST);
    }
    if (!lined(behavior.connections())) {
      causes.add(Cause.UNLINED_POST);
    }
    return causes;
  }

  /// A `merge` is checked with the rest: an empty one names no property twice, and a merged
  /// property is the plan's to set, so it cannot also be game-owned.
  private static List<Cause> mergeRules(Declaration declaration) {
    Optional<List<String>> declared = declaration.merge();
    if (declared.isEmpty()) {
      return List.of();
    }

    List<String> merge = declared.get();
    var causes = new ArrayList<Cause>();
    if (merge.isEmpty()) {
      causes.add(Cause.EMPTY_MERGE);
    } else if (merge.stream().distinct().count() != merge.size()) {
      causes.add(Cause.REPEATED_MERGE);
    }
    if (merge.stream().anyMatch(declaration.mask().properties()::contains)) {
      causes.add(Cause.MASKED_MERGE);
    }
    return causes;
  }

  /// The family of each block, by block id, with its declaration fingerprint.
  private static List<Family> families(List<Pack> packs) {
    var families = new TreeMap<String, Family>(CodePointOrder.INSTANCE);
    for (Pack pack : packs) {
      var origin = new Family.Origin(pack.id(), pack.path());
      pack.families()
          .forEach((block, declaration) ->
              families.put(block, declaredFamily(block, origin, declaration)));
    }

    return List.copyOf(families.values());
  }

  /// The family of a block as its pack declares it, with its declaration fingerprint.
  private static Family declaredFamily(
      String block, Family.Origin origin, Declaration declaration) {
    String text = new String(CanonicalJson.write(declaration.value()), StandardCharsets.UTF_8);
    var declared = new Family.Declared(text, fingerprint(block, declaration.value()).text());
    var writes =
        new Family.Writes(
            declaration.defaultPayload(),
            declaration.mask(),
            declaration.merge().orElse(List.of()),
            declaration.designSet().orElse(List.of()));

    return new Family(block, origin, declared, writes, declaration.behavior());
  }

  /// The declaration fingerprint of a family: the fingerprint of the array of its block id and its
  /// declaration.
  static Fingerprint fingerprint(String block, JsonValue declaration) {
    return Fingerprint.of(new JsonArray(List.of(new JsonString(block), declaration)));
  }

  /// Whether every block a family's `transition` lists is a family whose `transition` lists the
  /// family's block.
  private static boolean symmetric(
      String block, Declaration declaration, Map<String, Declaration> declarations) {
    return declaration.mask().transition().stream()
        .allMatch(other -> {
          Declaration back = declarations.get(other);
          return back != null && back.mask().transition().contains(block);
        });
  }

  /// Whether the rules are exactly four, one for each side of a post.
  private static boolean lined(SortedMap<String, Connection> connections) {
    List<Registry.Direction> directions =
        connections.values().stream().map(Connection::direction).toList();
    return directions.size() == SIDES.size() && directions.containsAll(SIDES);
  }

  /// The finding of a family's rule, placed at its pack's jar and naming its block.
  private static Finding family(Cause cause, Pack pack, String block) {
    return new Finding.Named(
        Code.BLOCK_PACK_FAMILY, cause, new Place.WholeFile(pack.path()), block);
  }

  /// Reads `families.json` as a value and checks it against its schema.
  private static Reading<SortedMap<String, Declaration>> read(byte[] bytes, String path) {
    try {
      return switch (CanonicalJson.readValue(bytes)) {
        case ReadResult.Refused _ ->
            new Reading.Refused<>(new Refusal(Cause.NOT_A_VALUE, "families file is not a value"));
        case ReadResult.Accepted accepted ->
            new Reading.Accepted<>(
                families(Tree.of(accepted.value(), Cause.INVALID_MEMBERS, path)));
      };
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// The declarations of a value that `schemas/families.schema.json` accepts. Every key is checked
  /// before the first family is read.
  ///
  /// @throws Abort with the first member found wrong when the schema refuses the value
  static SortedMap<String, Declaration> families(Tree root) {
    var families = new TreeMap<String, Declaration>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Tree> entry : root.resourceIdEntries().entrySet()) {
      families.put(entry.getKey(), declaration(entry.getKey(), entry.getValue()));
    }
    return families;
  }

  /// One family, whose members are read in a fixed order: the mask, the default payload, the
  /// connections, the physics, the post, `raises_post`, the corner and the merge.
  private static Declaration declaration(String block, Tree node) {
    Tree family = node.object(List.of("mask"), FAMILY_OPTIONAL);

    Mask mask = mask(family.member("mask"));
    Optional<String> payload =
        family.optional("default_payload").map(member -> defaultPayload(block, member));

    SortedMap<String, Connection> connections =
        family
            .optional("connections")
            .map(BlockPacks::connections)
            .orElseGet(() -> new TreeMap<>(CodePointOrder.INSTANCE));
    Optional<Physics> physics = family.optional("physics").map(BlockPacks::physics);
    Optional<Post> post = family.optional("post").map(BlockPacks::post);
    Optional<Tree> raises = family.optional("raises_post");
    raises.ifPresent(member -> {
      if (!member.bool()) {
        throw member.mismatch("must be true");
      }
    });
    Optional<Corner> corner = family.optional("corner").map(BlockPacks::corner);

    // The schema lets a `merge` be empty or repeat a name, which `brokenRules` refuses.
    Optional<List<String>> merge = family.optional("merge").map(BlockPacks::names);

    // The schema lets a `design_set` be empty or repeat a path, which `designRules` refuses.
    Optional<List<List<String>>> designSet = family.optional("design_set").map(BlockPacks::paths);
    if (designSet.isPresent() && payload.isEmpty()) {
      throw family.member("design_set").mismatch("needs a default_payload");
    }

    Behavior behavior = new Behavior(connections, physics, post, raises.isPresent(), corner);
    return new Declaration(family.value(), mask, payload, behavior, merge, designSet);
  }

  /// The payload tag paths of a `design_set`: each at least one name, none empty, the first not a
  /// name a payload lacks.
  private static List<List<String>> paths(Tree node) {
    var paths = new ArrayList<List<String>>();
    for (Tree path : node.array()) {
      List<String> names = path.array(1).stream().map(Tree::nonEmptyString).toList();
      if (NOT_IN_A_PAYLOAD.contains(names.getFirst())) {
        throw path.array().getFirst().mismatch("must not be a tag a payload does not hold");
      }
      paths.add(names);
    }
    return paths;
  }

  /// A family's `default_payload`, which a content must accept.
  private static String defaultPayload(String block, Tree member) {
    String text = member.string();
    // A content checks its payload by the pattern the schema's `Payload` copies.
    member.build(() -> new Content.WithPayload(block, Map.of(), text));
    return text;
  }

  /// A family's `connections`, by the property each rule predicts.
  private static SortedMap<String, Connection> connections(Tree node) {
    var connections = new TreeMap<String, Connection>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Tree> rule : node.nameEntries().entrySet()) {
      connections.put(rule.getKey(), connection(rule.getValue()));
    }
    return connections;
  }

  /// A family's `physics`, checked by the schema's `Physics`: `kept` goes only with the role
  /// `leaf`, and has at least one property.
  private static Physics physics(Tree node) {
    node.object(List.of("role"), List.of("kept"));
    Physics.Role role = kind(node.member("role"), ROLES, ROLE_RULE);
    Map<String, String> kept =
        node.optional("kept").map(properties -> keptProperties(properties, role)).orElse(Map.of());

    return new Physics(role, kept);
  }

  /// The properties a leaf keeps, which only a leaf has.
  private static Map<String, String> keptProperties(Tree properties, Physics.Role role) {
    if (role != Physics.Role.LEAF) {
      throw properties.mismatch("must go only with the role leaf");
    }

    return propertyValues(properties);
  }

  /// A family's `post`, checked by the schema's `Post`.
  private static Post post(Tree node) {
    node.object(POST, List.of());
    String property = node.member("property").name();
    String raised = node.member("raised").name();
    String lowered = node.member("lowered").name();

    return new Post(property, raised, lowered);
  }

  /// A connection rule, checked by the schema's `Connection`: only a rule for a side has `covered`.
  private static Connection connection(Tree node) {
    node.object(CONNECTION, List.of("covered"));
    Registry.Direction direction = kind(node.member("direction"), DIRECTIONS, DIRECTION_RULE);
    String connected = node.member("connected").name();
    String unconnected = node.member("unconnected").name();
    List<Connection.Neighbor> neighbors = neighbors(node.member("neighbors"));
    Optional<String> covered = node.optional("covered").map(member -> covered(member, direction));

    return new Connection(direction, connected, unconnected, neighbors, covered);
  }

  /// The value of a side that the block above covers.
  private static String covered(Tree member, Registry.Direction direction) {
    if (!SIDES.contains(direction)) {
      throw member.mismatch("must go only with a side");
    }
    return member.name();
  }

  /// A family's `corner`, checked by the schema's `Corner`.
  private static Corner corner(Tree node) {
    node.object(CORNER, List.of());

    return new Corner(
        node.member("property").name(),
        node.member("facing").name(),
        node.member("half").name(),
        node.member("straight").name(),
        node.member("inner_left").name(),
        node.member("inner_right").name(),
        node.member("outer_left").name(),
        node.member("outer_right").name());
  }

  /// The neighbors of a connection rule: at least one, none repeated. Each is checked as it is
  /// read, so a repeat ends the read before the entries after it are read.
  private static List<Connection.Neighbor> neighbors(Tree listed) {
    var neighbors = new ArrayList<Connection.Neighbor>();
    for (Tree entry : listed.array(1)) {
      Connection.Neighbor neighbor = neighbor(entry);
      if (neighbors.contains(neighbor)) {
        throw entry.mismatch("must not repeat an entry");
      }
      neighbors.add(neighbor);
    }
    return neighbors;
  }

  /// A neighbor: a face that must be sturdy, or a block with the state it must have.
  private static Connection.Neighbor neighbor(Tree entry) {
    Optional<Tree> sturdy = entry.optional("sturdy");
    if (sturdy.isPresent()) {
      entry.object(List.of("sturdy"), List.of());
      return new Connection.Neighbor.Sturdy(kind(sturdy.get(), DIRECTIONS, DIRECTION_RULE));
    }

    entry.object(List.of("block"), List.of("when"));
    String block = entry.member("block").resourceId();
    SortedMap<String, String> when =
        entry
            .optional("when")
            .map(BlockPacks::propertyValues)
            .orElseGet(() -> new TreeMap<>(CodePointOrder.INSTANCE));

    return new Connection.Neighbor.Block(block, when);
  }

  /// A mask, checked by the protocol's `Mask`, which the schema's `Mask` is. The three arrays are
  /// read before the mask is built from them.
  private static Mask mask(Tree node) {
    node.object(MASK, List.of());
    List<String> properties = strings(node.member("properties"));
    List<List<String>> fields =
        node.member("fields").array().stream().map(BlockPacks::strings).toList();
    List<String> transition = strings(node.member("transition"));

    return node.build(() -> new Mask(properties, fields, transition));
  }

  /// The block state properties of an object, with their values: at least one.
  private static SortedMap<String, String> propertyValues(Tree node) {
    Map<String, Tree> held = node.nameEntries();
    if (held.isEmpty()) {
      throw node.mismatch(PROPERTIES_RULE);
    }

    var values = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    held.forEach((property, value) -> values.put(property, value.name()));
    return values;
  }

  /// The names of an array, in order, checked by the schema's `Name`.
  private static List<String> names(Tree node) {
    return node.array().stream().map(Tree::name).toList();
  }

  /// The strings of an array, in order.
  private static List<String> strings(Tree node) {
    return node.array().stream().map(Tree::string).toList();
  }

  /// The kind a string names, which is one of the lowercase names of the enum.
  private static <E extends Enum<E>> E kind(Tree node, Map<String, E> kinds, String rule) {
    return Optional.ofNullable(kinds.get(node.string())).orElseThrow(() -> node.mismatch(rule));
  }

  /// Each constant of an enum by its lowercase name, which is how `families.json` and the registry
  /// dump spell it.
  private static <E extends Enum<E>> Map<String, E> byName(E[] constants) {
    return Arrays.stream(constants)
        .collect(
            Collectors.toUnmodifiableMap(
                constant -> constant.name().toLowerCase(Locale.ROOT), constant -> constant));
  }
}

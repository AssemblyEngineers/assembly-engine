package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.RecipeJson.array;
import static org.assemblyengine.engine.plan.cells.RecipeJson.content;
import static org.assemblyengine.engine.plan.cells.RecipeJson.position;
import static org.assemblyengine.engine.plan.cells.RecipeJson.readContent;
import static org.assemblyengine.engine.plan.cells.RecipeJson.readList;
import static org.assemblyengine.engine.plan.cells.RecipeJson.readOptional;
import static org.assemblyengine.engine.plan.cells.RecipeJson.readStrings;
import static org.assemblyengine.engine.plan.cells.RecipeJson.string;
import static org.assemblyengine.engine.plan.cells.RecipeJson.strings;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Encodes and validates the engine's private recipe checkpoint.
public final class RecipeCodec {
  private RecipeCodec() {}

  /// The two shared outcomes in the checkpoint.
  private enum SharedKind {
    WON,
    CONFLICT;

    /// Refuses an unknown outcome.
    static SharedKind read(Tree node) {
      return switch (node.string()) {
        case "won" -> WON;
        case "conflict" -> CONFLICT;
        default -> throw node.mismatch("has an unknown shared outcome");
      };
    }
  }

  /// Project the local ownership names before retaining this recipe for a world session.
  public static DesignRecipe qualified(DesignRecipe recipe, ElementScope scope) {
    if (!(recipe instanceof RecipeData data))
      throw new EngineFault("recipe-codec", "the recipe was not captured by the engine");
    return data.qualified(scope);
  }

  /// Encodes an engine-captured recipe without demanding its design.
  public static byte[] encode(DesignRecipe recipe) {
    if (!(recipe instanceof RecipeData data)) {
      throw new EngineFault("recipe-codec", "the recipe was not captured by the engine");
    }

    var members = new LinkedHashMap<String, JsonValue>();
    members.put("version", new JsonInteger(1));
    members.put("boxes", array(data.boxes(), RecipeCodec::box));
    members.put("sparse", array(data.sparse(), RecipeCodec::sparse));
    members.put("shared", array(data.shared().entrySet(), RecipeCodec::shared));
    members.put("setting_boxes", array(data.settingBoxes(), RecipeJson::string));
    members.put("setting_sparse", array(data.settingSparse(), RecipeJson::string));

    members.put(
        "held",
        array(data.held().stream().sorted(CodePointOrder.INSTANCE).toList(), RecipeJson::string));
    members.put("snapshot", RecipeSnapshot.write(data.snapshot()));
    members.put("registry", readCanonical(data.registry().toBytes()));
    members.put("families", RecipeFamilies.write(data.families()));

    return CanonicalJson.write(new JsonObject(members));
  }

  /// Accepts only canonical JSON.
  private static JsonValue readCanonical(byte[] bytes) {
    return switch (CanonicalJson.read(bytes)) {
      case ReadResult.Accepted accepted -> accepted.value();
      case ReadResult.Refused refused -> throw new EngineFault("recipe-codec", refused.reason());
    };
  }

  /// Preserves a compact box and both of its block states.
  private static JsonValue box(RecipeData.BoxElement element) {
    Composition.Block block = element.block();
    return new JsonObject(
        Map.of(
            "name",
            string(element.name()),
            "min",
            position(element.box().min()),
            "max",
            position(element.box().max()),
            "block",
            string(block.id()),
            "payload",
            block.payload().<JsonValue>map(RecipeJson::string).orElse(JsonNull.NULL),
            "defaults",
            strings(block.state()),
            "partner",
            block.partner().<JsonValue>map(value -> string(value.name())).orElse(JsonNull.NULL),
            "other",
            block.other().<JsonValue>map(RecipeJson::strings).orElse(JsonNull.NULL)));
  }

  /// Writes sparse positions and their composed content.
  private static JsonValue sparse(RecipeData.SparseElement element) {
    return new JsonObject(
        Map.of(
            "name",
            string(element.name()),
            "cells",
            array(element.cells().entrySet(), cell -> sparseCell(cell, element.runningWater()))));
  }

  /// The checkpoint needs the flag even when an in-place cell has no entry in a plan.
  private static JsonObject sparseCell(
      Map.Entry<Position, Content> cell, Set<Position> runningWater) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("at", position(cell.getKey()));
    members.put("content", content(cell.getValue()));
    if (runningWater.contains(cell.getKey())) members.put("running_water", JsonBoolean.TRUE);
    return new JsonObject(members);
  }

  /// Writes the distinct outcomes at a shared cell.
  private static JsonValue shared(Map.Entry<Position, RecipeData.Shared> entry) {
    return switch (entry.getValue()) {
      case RecipeData.Shared.Won won ->
          new JsonObject(
              Map.of(
                  "at",
                  position(entry.getKey()),
                  "kind",
                  string("won"),
                  "source",
                  string(won.source()),
                  "content",
                  content(won.content())));
      case RecipeData.Shared.Conflict conflict ->
          new JsonObject(
              Map.of(
                  "at",
                  position(entry.getKey()),
                  "kind",
                  string("conflict"),
                  "contenders",
                  array(conflict.contenders(), RecipeJson::string)));
    };
  }

  /// Decodes a validated checkpoint, or reports an engine invariant failure.
  public static DesignRecipe decode(byte[] bytes) {
    Optional<RecipeData> streamed = streamed(bytes);
    if (streamed.isPresent()) {
      return streamed.orElseThrow();
    }

    try {
      Tree root = Tree.of(readCanonical(bytes), Cause.INVALID_MEMBERS, "recipe");
      return read(root, RecipeSnapshot::read);
    } catch (Abort | IllegalArgumentException failure) {
      throw new EngineFault("recipe-codec", "invalid recipe checkpoint", failure);
    }
  }

  /// Decodes a recipe whose snapshot tiles are read straight from its bytes, so the run numbers of
  /// a large snapshot are never held as a tree. Every other member is read as a value and checked
  /// by the same steps as the tree. A recipe that breaks a rule gives nothing, and the tree reader
  /// then reports the rule it breaks.
  private static Optional<RecipeData> streamed(byte[] bytes) {
    try {
      CanonicalStream stream = CanonicalJson.stream(bytes);
      Optional<RecipeSnapshot.Streamed> parsed =
          stream.next() == Token.START_OBJECT ? members(bytes, stream) : Optional.empty();
      if (parsed.isEmpty() || stream.next() != Token.END) return Optional.empty();

      RecipeSnapshot.Streamed parts = parsed.orElseThrow();
      Tree root = Tree.of(parts.members(), Cause.INVALID_MEMBERS, "recipe");
      return Optional.of(read(root, node -> RecipeSnapshot.read(node, parts.tiles())));
    } catch (CanonicalStream.NotCanonical | Abort | IllegalArgumentException _) {
      // The tree reader refuses the same recipe and gives the reason.
      return Optional.empty();
    }
  }

  /// Reads the members of a recipe after its opening brace, each as a value except the tiles of its
  /// snapshot, which are decoded from the bytes. It gives nothing when the recipe has no snapshot
  /// object or a tile breaks a rule.
  private static Optional<RecipeSnapshot.Streamed> members(byte[] bytes, CanonicalStream stream)
      throws CanonicalStream.NotCanonical {
    var members = new LinkedHashMap<String, JsonValue>();
    List<StoredSnapshot> tiles = List.of();
    for (Token token = stream.next(); token != Token.END_OBJECT; token = stream.next()) {
      String key = stream.string();
      Token value = stream.next();
      if (!key.equals("snapshot")) {
        members.put(key, stream.value());
        continue;
      }

      Optional<RecipeSnapshot.Streamed> snapshot =
          value == Token.START_OBJECT ? RecipeSnapshot.stream(bytes, stream) : Optional.empty();
      if (snapshot.isEmpty()) return Optional.empty();
      members.put(key, snapshot.orElseThrow().members());
      tiles = snapshot.orElseThrow().tiles();
    }

    return members.containsKey("snapshot")
        ? Optional.of(new RecipeSnapshot.Streamed(new JsonObject(members), tiles))
        : Optional.empty();
  }

  /// Validates every part before returning the recipe, reading the snapshot member with `snapshot`.
  private static RecipeData read(Tree root, Function<Tree, SnapshotTiles> snapshot) {
    root.object(
        List.of(
            "version",
            "boxes",
            "sparse",
            "shared",
            "setting_boxes",
            "setting_sparse",
            "held",
            "snapshot",
            "registry",
            "families"),
        List.of());
    if (root.member("version").integer() != 1) throw root.mismatch("has an unsupported version");

    List<RecipeData.BoxElement> boxes =
        root.member("boxes").array().stream().map(RecipeCodec::readBox).toList();
    List<RecipeData.SparseElement> sparse =
        root.member("sparse").array().stream().map(RecipeCodec::readSparse).toList();

    var boxNames = new LinkedHashSet<String>();
    var allNames = new LinkedHashSet<String>();
    for (var box : boxes) {
      if (!boxNames.add(box.name()) || !allNames.add(box.name())) {
        throw root.mismatch("has duplicate element names");
      }
    }
    var sparseNames = new LinkedHashSet<String>();
    for (var element : sparse) {
      if (!sparseNames.add(element.name()) || !allNames.add(element.name())) {
        throw root.mismatch("has duplicate element names");
      }
    }

    List<String> settingBoxes = references(root.member("setting_boxes"), boxNames);
    List<String> settingSparse = references(root.member("setting_sparse"), sparseNames);
    List<String> held = readList(root.member("held"));
    if (Set.copyOf(held).size() != held.size()) throw root.mismatch("has repeated held names");
    SortedMap<Position, RecipeData.Shared> shared = readShared(root.member("shared"), allNames);
    checkShared(root.member("shared"), shared, boxes, sparse);

    Registry registry =
        switch (Registry.read(CanonicalJson.write(root.member("registry").value()))) {
          case Parsed.Accepted<Registry> accepted -> accepted.value();
          case Parsed.Invalid<Registry> _ -> throw root.mismatch("has an invalid registry");
        };

    return new RecipeData(
        boxes,
        sparse,
        shared,
        settingBoxes,
        settingSparse,
        Set.copyOf(held),
        snapshot.apply(root.member("snapshot")),
        registry,
        RecipeFamilies.read(root.member("families")));
  }

  /// Refuses repeated or unknown element references.
  private static List<String> references(Tree node, Set<String> names) {
    List<String> refs = readList(node);
    if (Set.copyOf(refs).size() != refs.size() || !names.containsAll(refs))
      throw node.mismatch("has repeated or unknown names");
    return refs;
  }

  /// Every named participant must actually set the shared position.
  private static void checkShared(
      Tree node,
      SortedMap<Position, RecipeData.Shared> shared,
      List<RecipeData.BoxElement> boxes,
      List<RecipeData.SparseElement> sparse) {
    for (var entry : shared.entrySet()) {
      Position at = entry.getKey();
      var setters = new LinkedHashSet<String>();
      for (var box : boxes) {
        if (Boxes.contains(box.box(), new Box(at, at))) setters.add(box.name());
      }
      for (var element : sparse) {
        if (element.cells().containsKey(at)) setters.add(element.name());
      }

      if (setters.size() < 2) throw node.mismatch("has a position with fewer than two setters");
      switch (entry.getValue()) {
        case RecipeData.Shared.Won won -> {
          if (!setters.contains(won.source()))
            throw node.mismatch("has a source outside the shared position");
        }
        case RecipeData.Shared.Conflict conflict -> {
          if (!setters.containsAll(conflict.contenders()))
            throw node.mismatch("has a contender outside the shared position");
        }
      }
    }
  }

  /// Checks the compact box and its state data.
  private static RecipeData.BoxElement readBox(Tree node) {
    node.object(
        List.of("name", "min", "max", "block", "payload", "defaults", "partner", "other"),
        List.of());
    String name = node.member("name").nonEmptyString();
    Box box =
        node.build(() ->
            new Box(
                RecipeJson.readPosition(node.member("min")),
                RecipeJson.readPosition(node.member("max"))));
    checkBoxSpan(node, box);
    return new RecipeData.BoxElement(name, box, readBlock(node));
  }

  /// Reads the block's default and partner state without expanding its box.
  private static Composition.Block readBlock(Tree node) {
    String block = node.member("block").resourceId();
    Optional<String> payload = readOptional(node.member("payload"));
    Map<String, String> defaults = readStrings(node.member("defaults"));
    Optional<String> direction = readOptional(node.member("partner"));
    Optional<Registry.Direction> partner =
        direction.map(value -> node.build(() -> Registry.Direction.valueOf(value)));
    Tree otherNode = node.member("other");
    Optional<Map<String, String>> other =
        otherNode.value() == JsonNull.NULL ? Optional.empty() : Optional.of(readStrings(otherNode));

    node.build(() ->
        payload
            .<Content>map(value -> new Content.WithPayload(block, defaults, value))
            .orElseGet(() -> new Content.Plain(block, defaults)));
    return new Composition.Block(block, payload, defaults, partner, other);
  }

  /// A demanded box must have representable widths and terminating inclusive iteration.
  private static void checkBoxSpan(Tree node, Box box) {
    try {
      for (long[] axis :
          List.of(
              new long[] {box.min().x(), box.max().x()},
              new long[] {box.min().y(), box.max().y()},
              new long[] {box.min().z(), box.max().z()})) {
        Math.addExact(axis[1], 1);
        Math.addExact(Math.subtractExact(axis[1], axis[0]), 1);
      }
    } catch (ArithmeticException overflow) {
      throw node.mismatch("has an unrepresentable box span");
    }
  }

  /// Refuses repeated sparse positions.
  private static RecipeData.SparseElement readSparse(Tree node) {
    node.object(List.of("name", "cells"), List.of());
    var cells = new TreeMap<Position, Content>();
    var runningWater = new LinkedHashSet<Position>();
    for (Tree cell : node.member("cells").array()) {
      cell.object(List.of("at", "content"), List.of("running_water"));
      Position at = RecipeJson.readPosition(cell.member("at"));
      Content set = readContent(cell.member("content"));
      if (cells.putIfAbsent(at, set) != null) throw cell.mismatch("repeats a position");
      if (cell.flag("running_water")) {
        if (!set.equals(WriteCell.AIR)) throw cell.mismatch("admits running water only in air");
        runningWater.add(at);
      }
    }

    return new RecipeData.SparseElement(node.member("name").nonEmptyString(), cells, runningWater);
  }

  /// Refuses repeated positions and unknown outcome references.
  private static SortedMap<Position, RecipeData.Shared> readShared(Tree node, Set<String> names) {
    var shared = new TreeMap<Position, RecipeData.Shared>();
    for (Tree entry : node.array()) {
      Position at = RecipeJson.readPosition(entry.member("at"));
      RecipeData.Shared value =
          switch (SharedKind.read(entry.member("kind"))) {
            case WON -> {
              entry.object(List.of("at", "kind", "source", "content"), List.of());
              String source = entry.member("source").nonEmptyString();
              if (!names.contains(source)) throw entry.mismatch("names an unknown source");
              yield new RecipeData.Shared.Won(source, readContent(entry.member("content")));
            }
            case CONFLICT -> {
              entry.object(List.of("at", "kind", "contenders"), List.of());
              List<String> contenders = references(entry.member("contenders"), names);
              if (contenders.size() < 2) throw entry.mismatch("needs at least two contenders");
              yield new RecipeData.Shared.Conflict(contenders);
            }
          };
      if (shared.putIfAbsent(at, value) != null) throw entry.mismatch("repeats a position");
    }
    return shared;
  }
}

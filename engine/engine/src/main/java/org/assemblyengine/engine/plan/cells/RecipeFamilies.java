package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.RecipeJson.array;
import static org.assemblyengine.engine.plan.cells.RecipeJson.readList;
import static org.assemblyengine.engine.plan.cells.RecipeJson.readStrings;
import static org.assemblyengine.engine.plan.cells.RecipeJson.string;
import static org.assemblyengine.engine.plan.cells.RecipeJson.strings;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.Physics;

/// The copied family rules consumed by prediction and equality.
final class RecipeFamilies {
  private RecipeFamilies() {}

  /// The variants of a connection's neighbor.
  private enum NeighborKind {
    BLOCK,
    STURDY;

    /// Refuses an unknown neighbor kind.
    static NeighborKind read(Tree node) {
      return switch (node.string()) {
        case "block" -> BLOCK;
        case "sturdy" -> STURDY;
        default -> throw node.mismatch("has an unknown neighbor kind");
      };
    }
  }

  /// Writes the copied declarations in canonical member order.
  static JsonValue write(FamilyDeclarations families) {
    return new JsonObject(
        Map.of(
            "connections", object(families.connections(), RecipeFamilies::connections),
            "physics", object(families.physics(), RecipeFamilies::physics),
            "posts", object(families.posts(), RecipeFamilies::post),
            "raisers",
                array(
                    families.raisers().stream().sorted(CodePointOrder.INSTANCE).toList(),
                    RecipeJson::string),
            "masks", object(families.masks(), RecipeFamilies::mask)));
  }

  private static <T> JsonValue object(Map<String, T> values, Function<T, JsonValue> write) {
    var result = new LinkedHashMap<String, JsonValue>();
    values.forEach((key, value) -> result.put(key, write.apply(value)));
    return new JsonObject(result);
  }

  private static JsonValue connections(SortedMap<String, Connection> rules) {
    return object(rules, RecipeFamilies::connection);
  }

  /// Preserves a rule and its ordered neighbors.
  private static JsonValue connection(Connection rule) {
    return new JsonObject(
        Map.of(
            "direction", string(rule.direction().name()),
            "connected", string(rule.connected()),
            "unconnected", string(rule.unconnected()),
            "neighbors", array(rule.neighbors(), RecipeFamilies::neighbor)));
  }

  /// Writes the selected neighbor kind.
  private static JsonValue neighbor(Connection.Neighbor neighbor) {
    return switch (neighbor) {
      case Connection.Neighbor.Block block ->
          new JsonObject(
              Map.of(
                  "kind",
                  string("block"),
                  "block",
                  string(block.block()),
                  "when",
                  strings(block.when())));
      case Connection.Neighbor.Sturdy sturdy ->
          new JsonObject(Map.of("kind", string("sturdy"), "face", string(sturdy.face().name())));
    };
  }

  private static JsonValue physics(Physics physics) {
    return new JsonObject(
        Map.of("role", string(physics.role().name()), "kept", strings(physics.kept())));
  }

  /// Writes a post's property and values.
  private static JsonValue post(Post post) {
    return new JsonObject(
        Map.of(
            "property",
            string(post.property()),
            "raised",
            string(post.raised()),
            "lowered",
            string(post.lowered())));
  }

  /// Writes the values equality excludes.
  private static JsonValue mask(Mask mask) {
    return new JsonObject(
        Map.of(
            "properties",
            array(mask.properties(), RecipeJson::string),
            "fields",
            array(mask.fields(), path -> array(path, RecipeJson::string)),
            "transition",
            array(mask.transition(), RecipeJson::string)));
  }

  /// Reconstructs declarations needed by prediction and equality.
  static FamilyDeclarations read(Tree node) {
    node.object(List.of("connections", "physics", "posts", "raisers", "masks"), List.of());
    var connections = new LinkedHashMap<String, SortedMap<String, Connection>>();
    node.member("connections")
        .resourceIdEntries()
        .forEach((block, rules) -> {
          var byProperty = new TreeMap<String, Connection>(CodePointOrder.INSTANCE);
          rules.nameEntries().forEach((name, rule) -> byProperty.put(name, readConnection(rule)));
          connections.put(block, byProperty);
        });
    var physics = new LinkedHashMap<String, Physics>();
    node.member("physics")
        .resourceIdEntries()
        .forEach((block, value) -> physics.put(block, readPhysics(value)));
    var posts = new LinkedHashMap<String, Post>();
    node.member("posts")
        .resourceIdEntries()
        .forEach((block, value) -> posts.put(block, readPost(value)));
    List<String> raisers = node.member("raisers").array().stream().map(Tree::resourceId).toList();
    if (Set.copyOf(raisers).size() != raisers.size()) throw node.mismatch("has repeated raisers");
    var masks = new LinkedHashMap<String, Mask>();
    node.member("masks")
        .resourceIdEntries()
        .forEach((block, value) -> masks.put(block, readMask(value)));
    return new FamilyDeclarations(
        Map.of(), connections, physics, posts, Set.copyOf(raisers), Map.of(), masks);
  }

  /// Refuses empty or repeated neighbor rules.
  private static Connection readConnection(Tree node) {
    node.object(List.of("direction", "connected", "unconnected", "neighbors"), List.of());
    Registry.Direction direction =
        node.build(() -> Registry.Direction.valueOf(node.member("direction").string()));
    var neighbors =
        node.member("neighbors").array().stream().map(RecipeFamilies::readNeighbor).toList();
    if (neighbors.isEmpty() || Set.copyOf(neighbors).size() != neighbors.size())
      throw node.mismatch("needs distinct neighbors");
    return new Connection(
        direction, node.member("connected").name(), node.member("unconnected").name(), neighbors);
  }

  /// Selects exactly one neighbor kind.
  private static Connection.Neighbor readNeighbor(Tree node) {
    return switch (NeighborKind.read(node.member("kind"))) {
      case BLOCK -> {
        node.object(List.of("kind", "block", "when"), List.of());
        yield new Connection.Neighbor.Block(
            node.member("block").resourceId(), readStrings(node.member("when")));
      }
      case STURDY -> {
        node.object(List.of("kind", "face"), List.of());
        yield node.build(() ->
            new Connection.Neighbor.Sturdy(
                Registry.Direction.valueOf(node.member("face").string())));
      }
    };
  }

  /// Reads a physics role and the properties it keeps.
  private static Physics readPhysics(Tree node) {
    node.object(List.of("role", "kept"), List.of());
    Physics.Role role = node.build(() -> Physics.Role.valueOf(node.member("role").string()));
    Map<String, String> kept = readStrings(node.member("kept"));
    if (role != Physics.Role.LEAF && !kept.isEmpty()) {
      throw node.mismatch("has kept properties on a role other than leaf");
    }

    return new Physics(role, kept);
  }

  /// Reads a post's property and values.
  private static Post readPost(Tree node) {
    node.object(List.of("property", "raised", "lowered"), List.of());
    return new Post(
        node.member("property").name(),
        node.member("raised").name(),
        node.member("lowered").name());
  }

  /// Validates an equality mask with the protocol model.
  private static Mask readMask(Tree node) {
    node.object(List.of("properties", "fields", "transition"), List.of());
    return node.build(() ->
        new Mask(
            readList(node.member("properties")),
            node.member("fields").array().stream().map(RecipeJson::readList).toList(),
            readList(node.member("transition"))));
  }
}

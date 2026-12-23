package org.assemblyengine.build.fixtures;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.build.reference.Language;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// What `ae/workspace/section` answers, worked out from the kit model, the registry dump and the
/// families by the rules of the kit grid fixtures' README and those it cites. It shares nothing
/// with the engine's prediction, so a state both agree on is not one rule's mistake.
///
/// The path is one plane here: the cells before and after a cell hold what it holds, so a step
/// along the path comes back to the same cell of the plane.
final class KitSectionReference {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final List<String> SIDES = List.of("north", "south", "west", "east");
  private static final List<String> NEIGHBORS =
      List.of("down", "up", "north", "south", "west", "east");
  private static final Set<String> FREE =
      Set.of(
          "minecraft:air",
          "minecraft:cave_air",
          "minecraft:void_air",
          "minecraft:fire",
          "minecraft:soul_fire",
          "minecraft:water",
          "minecraft:lava",
          "minecraft:bubble_column");
  private static final State AIR = new State("minecraft:air", Collections.emptySortedMap());

  /// A section's answer.
  sealed interface Answer permits Shown, Refused {}

  /// The rows of the result.
  record Shown(ArrayNode rows) implements Answer {}

  /// The error object of a refusal.
  record Refused(ObjectNode error) implements Answer {}

  /// A cell of the cross-section, by how far it is right of the path's cell and above it.
  private record At(int across, int up) {
    At step(String direction) {
      return switch (direction) {
        case "north" -> new At(across - 1, up);
        case "south" -> new At(across + 1, up);
        case "up" -> new At(across, up + 1);
        case "down" -> new At(across, up - 1);
        default -> this;
      };
    }
  }

  /// A block and its properties.
  private record State(String id, SortedMap<String, String> properties) {
    State with(String property, String value) {
      var changed = new TreeMap<>(properties);
      changed.put(property, value);
      return new State(id, changed);
    }

    boolean holds(String property, String value) {
      return value.equals(properties.get(property));
    }
  }

  private final JsonNode registry;
  private final JsonNode families;
  // The cells of the grid that hold a block. One whose content is unknown holds none here.
  private final Map<At, Optional<State>> cells = new HashMap<>();

  private KitSectionReference(JsonNode registry, JsonNode families) {
    this.registry = registry;
    this.families = families;
  }

  /// Answers a request for the text read and the params without the text.
  ///
  /// @param dump the registry dump and families of the retained snapshot, when there is one
  static Answer answer(Language.Reading reading, JsonNode params, Optional<List<JsonNode>> dump) {
    if (!params.isObject() || params.size() != 1 || !params.path("section").isString()) {
      return refused(-32602, "Invalid params");
    }
    if (!KitPaintReference.readable(reading)) return refused(-32803, "Unreadable kit");

    String name = params.path("section").asString();
    ObjectNode kit = KitModel.of(reading.source());
    for (JsonNode section : kit.path("sections")) {
      if (!section.path("name").asString().equals(name)) continue;
      return new Shown(shown(kit, section, dump));
    }

    Refused unknown = refused(-32602, "Unknown section");
    unknown.error().putObject("data").put("section", name);
    return unknown;
  }

  private static Refused refused(int code, String message) {
    ObjectNode error = JSON.createObjectNode();
    error.put("code", code);
    error.put("message", message);
    return new Refused(error);
  }

  private static ArrayNode shown(JsonNode kit, JsonNode section, Optional<List<JsonNode>> dump) {
    int column = section.path("at").path(0).asInt();
    int row = section.path("at").path(1).asInt();
    var written = new LinkedHashMap<At, JsonNode>();
    for (int down = 0; down < section.path("cells").size(); down++) {
      JsonNode line = section.path("cells").path(down);
      for (int right = 0; right < line.size(); right++) {
        if (line.path(right).isNull()) continue;
        written.put(new At(right - column, row - down), block(kit, line.path(right).asString()));
      }
    }

    Optional<KitSectionReference> world =
        dump.map(held -> new KitSectionReference(held.get(0), held.get(1)));
    world.ifPresent(
        model -> written.forEach((at, block) -> model.cells.put(at, model.stated(block))));

    ArrayNode rows = JSON.createArrayNode();
    for (int down = 0; down < section.path("cells").size(); down++) {
      ArrayNode line = rows.addArray();
      for (int right = 0; right < section.path("cells").path(down).size(); right++) {
        At at = new At(right - column, row - down);
        JsonNode block = written.get(at);
        if (block == null) {
          line.addNull();
          continue;
        }

        Optional<State> planned =
            world.flatMap(model -> model.cells.get(at).map(state -> model.planned(at, state)));
        ObjectNode cell = line.addObject();
        cell.put("block", block.path("id").asString());
        ObjectNode properties = cell.putObject("properties");
        if (planned.isPresent()) {
          planned.orElseThrow().properties().forEach(properties::put);
        } else {
          block
              .path("properties")
              .properties()
              .forEach(p -> properties.set(p.getKey(), p.getValue()));
        }
      }
    }

    return rows;
  }

  /// The block of a role, or a brace's `flat` block.
  private static JsonNode block(JsonNode kit, String paint) {
    for (JsonNode role : kit.path("roles")) {
      if (role.path("name").asString().equals(paint)) return role.path("block");
    }
    for (JsonNode brace : kit.path("braces")) {
      if (brace.path("name").asString().equals(paint)) return brace.path("flat");
    }

    throw new AssertionError("no role or brace " + paint);
  }

  /// The default state with the written properties over it, or none when the dump does not list the
  /// block or does not give it a written property or value.
  private Optional<State> stated(JsonNode block) {
    String id = block.path("id").asString();
    JsonNode states = registry.path("blocks").path(id).path("states");
    if (states.isMissingNode()) return Optional.empty();

    var properties = new TreeMap<String, String>();
    states
        .path("default")
        .properties()
        .forEach(p -> properties.put(p.getKey(), p.getValue().asString()));
    for (var property : block.path("properties").properties()) {
      String value = property.getValue().asString();
      if (!values(id, property.getKey()).contains(value)) return Optional.empty();
      properties.put(property.getKey(), value);
    }

    return Optional.of(new State(id, properties));
  }

  private List<String> values(String id, String property) {
    return registry
        .path("blocks")
        .path(id)
        .path("states")
        .path("properties")
        .path(property)
        .valueStream()
        .map(JsonNode::asString)
        .toList();
  }

  /// What the design sets a cell to, with air everywhere outside the grid's blocks.
  private Optional<State> set(At at) {
    return cells.getOrDefault(at, Optional.of(AIR));
  }

  /// What a rule sees in a cell: what the design sets it to, with its corner.
  private Optional<State> seen(At at) {
    return set(at).map(state -> cornered(at, state));
  }

  private State planned(At at, State set) {
    State cornered = cornered(at, set);
    Optional<State> cover =
        set(at.step("up")).map(over -> sides(at.step("up"), cornered(at.step("up"), over), null));
    State state = sides(at, cornered, cover.orElse(null));
    return leaf(at, posted(at, state));
  }

  private State cornered(At at, State set) {
    JsonNode corner = families.path(set.id()).path("corner");
    if (corner.isMissingNode()) return set;

    String front = set.properties().get(corner.path("facing").asString());
    if (front == null || !SIDES.contains(front)) return set;

    return shape(at, set, corner, front)
        .map(shape -> set.with(corner.path("property").asString(), corner.path(shape).asString()))
        .orElse(set);
  }

  /// The member of `corner` for a block that faces `front`, or none when a cell that decides it is
  /// unknown.
  private Optional<String> shape(At at, State set, JsonNode corner, String front) {
    String left = left(front);
    Optional<State> ahead = set(at.step(front));
    if (ahead.isEmpty()) return Optional.empty();

    Optional<String> outer = turn(ahead.orElseThrow(), set, corner, front);
    if (outer.isPresent()) {
      Optional<State> beside = set(at.step(opposite(outer.orElseThrow())));
      if (beside.isEmpty()) return Optional.empty();
      if (!partner(beside.orElseThrow(), set, corner).equals(Optional.of(front))) {
        return Optional.of(outer.orElseThrow().equals(left) ? "outer_left" : "outer_right");
      }
    }

    Optional<State> behind = set(at.step(opposite(front)));
    if (behind.isEmpty()) return Optional.empty();

    Optional<String> inner = turn(behind.orElseThrow(), set, corner, front);
    if (inner.isPresent()) {
      Optional<State> beside = set(at.step(inner.orElseThrow()));
      if (beside.isEmpty()) return Optional.empty();
      if (!partner(beside.orElseThrow(), set, corner).equals(Optional.of(front))) {
        return Optional.of(inner.orElseThrow().equals(left) ? "inner_left" : "inner_right");
      }
    }

    return Optional.of("straight");
  }

  private Optional<String> turn(State neighbor, State set, JsonNode corner, String front) {
    return partner(neighbor, set, corner)
        .filter(facing -> !facing.equals(front) && !facing.equals(opposite(front)));
  }

  /// The side a neighbor faces when it has a corner and is in the same half.
  private Optional<String> partner(State neighbor, State set, JsonNode corner) {
    JsonNode other = families.path(neighbor.id()).path("corner");
    String half = set.properties().get(corner.path("half").asString());
    if (other.isMissingNode()
        || half == null
        || !neighbor.holds(other.path("half").asString(), half)) {
      return Optional.empty();
    }

    return Optional.ofNullable(neighbor.properties().get(other.path("facing").asString()))
        .filter(SIDES::contains);
  }

  private static String left(String front) {
    return switch (front) {
      case "north" -> "west";
      case "west" -> "south";
      case "south" -> "east";
      default -> "north";
    };
  }

  private static String opposite(String side) {
    return switch (side) {
      case "north" -> "south";
      case "south" -> "north";
      case "west" -> "east";
      default -> "west";
    };
  }

  /// The state with each property its connection rules predict. With no content above, no side is
  /// covered.
  private State sides(At at, State set, @Nullable State over) {
    State state = set;
    for (var rule : families.path(set.id()).path("connections").properties()) {
      JsonNode connection = rule.getValue();
      List<String> values = values(set.id(), rule.getKey());
      String connected = connection.path("connected").asString();
      String unconnected = connection.path("unconnected").asString();
      String direction = connection.path("direction").asString();
      Optional<State> neighbor = seen(at.step(direction));
      if (!values.contains(connected) || !values.contains(unconnected) || neighbor.isEmpty()) {
        continue;
      }

      String value = unconnected;
      if (connects(connection, neighbor.orElseThrow())) {
        String covered = connection.path("covered").asString("");
        value =
            over != null && covers(over, direction) && values.contains(covered)
                ? covered
                : connected;
      }
      state = state.with(rule.getKey(), value);
    }

    return state;
  }

  private boolean connects(JsonNode connection, State neighbor) {
    for (JsonNode entry : connection.path("neighbors")) {
      if (entry.has("block")) {
        if (entry.path("block").asString().equals(neighbor.id())
            && entry.path("when").properties().stream()
                .allMatch(p -> neighbor.holds(p.getKey(), p.getValue().asString()))) {
          return true;
        }
      } else if (!registry
              .path("blocks")
              .path(neighbor.id())
              .path("traits")
              .path("connection_exception")
              .asBoolean(false)
          && sturdy(neighbor, entry.path("sturdy").asString())) {
        return true;
      }
    }

    return false;
  }

  /// Whether the first sturdy rule that the state matches gives it the face.
  private boolean sturdy(State state, String face) {
    for (JsonNode rule : registry.path("blocks").path(state.id()).path("traits").path("sturdy")) {
      if (rule.path("when").properties().stream()
          .allMatch(p -> state.holds(p.getKey(), p.getValue().asString()))) {
        return rule.path("faces").valueStream().anyMatch(held -> held.asString().equals(face));
      }
    }

    return false;
  }

  private boolean covers(State over, String side) {
    boolean overhangs = families.path(over.id()).has("post") || raisesPost(over);
    return sturdy(over, "down") || (overhangs && arm(over, side));
  }

  private boolean raisesPost(State state) {
    return families.path(state.id()).path("raises_post").asBoolean(false);
  }

  /// Whether a block connects at a side, read from its own family's property. A family with no rule
  /// for the side has no arm there.
  private boolean arm(State state, String side) {
    for (var rule : families.path(state.id()).path("connections").properties()) {
      if (rule.getValue().path("direction").asString().equals(side)) {
        String held = state.properties().get(rule.getKey());
        return held != null && !held.equals(rule.getValue().path("unconnected").asString());
      }
    }

    return false;
  }

  /// The state with its post as the post rule gives it, or as it is where the rule tells none.
  private State posted(At at, State state) {
    JsonNode post = families.path(state.id()).path("post");
    if (post.isMissingNode()) return state;

    String property = post.path("property").asString();
    String raised = post.path("raised").asString();
    String lowered = post.path("lowered").asString();
    List<String> values = values(state.id(), property);
    if (!values.contains(raised) || !values.contains(lowered)) return state;

    Optional<State> above = set(at.step("up")).map(over -> planned(at.step("up"), over));
    if (above.filter(over -> posted(over, "raised")).isPresent()) {
      return state.with(property, raised);
    }

    Optional<Set<String>> connected = arms(at, state);
    if (connected.isEmpty()) return state;

    Set<String> arms = connected.orElseThrow();
    boolean lined =
        !arms.isEmpty()
            && arms.contains("north") == arms.contains("south")
            && arms.contains("west") == arms.contains("east");
    if (!lined) return state.with(property, raised);

    return above.map(over -> under(state, arms, over)).orElse(state);
  }

  /// The sides a block's rules connect at, or none when a side's content is unknown.
  private Optional<Set<String>> arms(At at, State state) {
    var arms = new HashSet<String>();
    for (String side : SIDES) {
      Optional<State> neighbor = seen(at.step(side));
      if (neighbor.isEmpty()) return Optional.empty();
      for (var rule : families.path(state.id()).path("connections").properties()) {
        if (rule.getValue().path("direction").asString().equals(side)
            && connects(rule.getValue(), neighbor.orElseThrow())) {
          arms.add(side);
        }
      }
    }

    return Optional.of(arms);
  }

  /// The post of a block whose sides are in a line, by what is above it.
  private State under(State state, Set<String> arms, State over) {
    JsonNode post = families.path(state.id()).path("post");
    String property = post.path("property").asString();
    String raised = post.path("raised").asString();
    String lowered = post.path("lowered").asString();
    if (posted(over, "lowered")) {
      boolean held = SIDES.stream().anyMatch(side -> arm(over, side));
      boolean covered = covers(over, arms, "north", "south") || covers(over, arms, "west", "east");
      return state.with(property, held && !covered ? raised : lowered);
    }
    if (raisesPost(over)) {
      boolean covered = covers(over, arms, "north", "south") || covers(over, arms, "west", "east");
      return state.with(property, covered ? lowered : raised);
    }
    boolean free =
        FREE.contains(over.id())
            || registry
                .path("blocks")
                .path(over.id())
                .path("traits")
                .path("replaceable")
                .asBoolean(false);
    return free || sturdy(over, "down") ? state.with(property, lowered) : state;
  }

  /// Whether a pair of opposite arms is both the wall's above and the wall's below.
  private boolean covers(State over, Set<String> below, String one, String other) {
    return arm(over, one) && arm(over, other) && below.contains(one) && below.contains(other);
  }

  /// Whether a state is of a family with a post and holds it at the family's value of the name.
  private boolean posted(State state, String height) {
    JsonNode post = families.path(state.id()).path("post");
    return !post.isMissingNode()
        && state.holds(post.path("property").asString(), post.path(height).asString());
  }

  /// The state with the distance the leaf rule counts, when it is a leaf that is not kept.
  private State leaf(At at, State state) {
    JsonNode physics = families.path(state.id()).path("physics");
    var kept = physics.path("kept").properties();
    if (!physics.path("role").asString("").equals("leaf")
        || (!kept.isEmpty()
            && kept.stream().allMatch(p -> state.holds(p.getKey(), p.getValue().asString())))) {
      return state;
    }

    String distance = Integer.toString(distance(at));
    return values(state.id(), "distance").contains(distance)
        ? state.with("distance", distance)
        : state;
  }

  /// The steps of the shortest path through leaves to a log, or 7 when none has fewer.
  private int distance(At leaf) {
    var steps = new HashMap<At, Integer>();
    var queue = new ArrayDeque<At>();
    steps.put(leaf, 0);
    queue.add(leaf);
    while (!queue.isEmpty()) {
      At at = queue.remove();
      int walked = steps.get(at);
      for (String direction : NEIGHBORS) {
        At next = at.step(direction);
        if (steps.containsKey(next)) continue;
        String role =
            seen(next)
                .map(state -> families.path(state.id()).path("physics").path("role").asString(""))
                .orElse("");
        if (role.equals("log")) return walked + 1;
        if (role.equals("leaf") && walked + 1 < 6) {
          steps.put(next, walked + 1);
          queue.add(next);
        }
      }
    }

    return 7;
  }
}

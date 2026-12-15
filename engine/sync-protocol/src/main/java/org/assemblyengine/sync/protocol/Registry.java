package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonValue;

/// The answer to `GET /v1/registry`: the block registry of the server.
///
/// The maps are held in code point order of their keys, whichever order they were built in, so the
/// canonical bytes of two equal registries are equal.
///
/// @param game the game version, not empty
/// @param mods every loaded mod, by id, with its version; at least one
/// @param blocks every block the game registers, by block id; at least one
/// @param biomes every biome the game registers, by biome id; empty for a dump stored before biomes
///   existed, which has no `biomes` member
public record Registry(
    String game, Map<String, String> mods, Map<String, Family> blocks, Map<String, Biome> biomes) {
  private static final List<String> MEMBERS = List.of("blocks", "game", "mods");
  private static final List<String> OPTIONAL_MEMBERS = List.of("biomes");

  /// Refuses an empty game version, no mods or no blocks, a mod with no version or a block or biome
  /// id that is not a resource location.
  public Registry {
    Rules.nonEmpty(game, "/game");
    Rules.sizeBetween(mods.entrySet(), 1, Integer.MAX_VALUE, "/mods");

    for (Map.Entry<String, String> mod : mods.entrySet()) {
      Rules.nonEmpty(mod.getValue(), "/mods/" + Violation.token(mod.getKey()));
    }

    Rules.sizeBetween(blocks.entrySet(), 1, Integer.MAX_VALUE, "/blocks");

    for (String block : blocks.keySet()) {
      Rules.resourceId(block, "/blocks/" + Violation.token(block));
    }

    for (String biome : biomes.keySet()) {
      Rules.resourceId(biome, "/biomes/" + Violation.token(biome));
    }

    mods = Collections.unmodifiableMap(new TreeMap<>(Rules.sortedCopy(mods)));
    blocks = Collections.unmodifiableMap(new TreeMap<>(Rules.sortedCopy(blocks)));
    biomes = Collections.unmodifiableMap(new TreeMap<>(Rules.sortedCopy(biomes)));
  }

  /// A registry with no biomes, such as a dump stored before biomes existed.
  public Registry(String game, Map<String, String> mods, Map<String, Family> blocks) {
    this(game, mods, blocks, Map.of());
  }

  /// The registry as the object the wire holds.
  JsonValue toJson() {
    var members =
        Out.members()
            .put("game", Out.string(game))
            .put("mods", Out.object(mods, Out::string))
            .put("blocks", Out.object(blocks, Family::toJson));
    if (!biomes.isEmpty()) {
      members.put("biomes", Out.object(biomes, Biome::toJson));
    }
    return members.build();
  }

  /// The registry as canonical JSON.
  public byte[] toBytes() {
    return Out.bytes(toJson());
  }

  /// Reads the bytes of a registry answer, which are canonical JSON.
  public static Parsed<Registry> read(byte[] body) {
    return Node.parse(body, Registry::read);
  }

  /// Reads the value of a registry answer.
  static Parsed<Registry> fromJson(JsonValue body) {
    return Node.parse(body, Registry::read);
  }

  /// Reads a registry from its object.
  private static Registry read(Node node) {
    node.object(MEMBERS, OPTIONAL_MEMBERS);

    String game = node.member("game").string();
    var mods = new LinkedHashMap<String, String>();
    for (Map.Entry<String, Node> mod : node.member("mods").entries().entrySet()) {
      mods.put(mod.getKey(), mod.getValue().string());
    }

    var blocks = new LinkedHashMap<String, Family>();
    for (Map.Entry<String, Node> block : node.member("blocks").entries().entrySet()) {
      blocks.put(block.getKey(), Family.read(block.getValue()));
    }

    Map<String, Biome> biomes = node.has("biomes") ? readBiomes(node.member("biomes")) : Map.of();

    return node.build(() -> new Registry(game, mods, blocks, biomes));
  }

  /// Reads the `biomes` member, which holds at least one biome when it is there.
  private static Map<String, Biome> readBiomes(Node node) {
    var biomes = new LinkedHashMap<String, Biome>();
    for (Map.Entry<String, Node> biome : node.entries().entrySet()) {
      biomes.put(biome.getKey(), Biome.read(biome.getValue()));
    }
    if (biomes.isEmpty()) {
      throw node.violation("must hold at least one biome");
    }
    return biomes;
  }

  /// One biome of the registry, with the colors the game draws it in.
  ///
  /// @param waterColor the water's color, from 0 to 16,777,215
  /// @param grassColor the grass color the biome sets itself, or none when it reads the colormap
  /// @param foliageColor the foliage color the biome sets itself, or none when it reads the
  ///   colormap
  /// @param grassModifier the name of the biome's grass color modifier, such as `none` or `swamp`
  /// @param colormap where the game reads both the grass and the foliage colormap for the biome
  public record Biome(
      int waterColor,
      OptionalInt grassColor,
      OptionalInt foliageColor,
      String grassModifier,
      Colormap colormap) {
    private static final List<String> BIOME_MEMBERS =
        List.of("colormap", "grass_modifier", "water_color");
    private static final List<String> BIOME_OPTIONAL = List.of("foliage_color", "grass_color");

    /// Refuses a color outside 0 to 16,777,215 and a modifier that is not a name.
    public Biome {
      Rules.color(waterColor, "/water_color");
      grassColor.ifPresent(color -> Rules.color(color, "/grass_color"));
      foliageColor.ifPresent(color -> Rules.color(color, "/foliage_color"));
      Rules.name(grassModifier, "/grass_modifier");
    }

    /// The biome as the object the wire holds.
    JsonValue toJson() {
      var members =
          Out.members()
              .put("water_color", Out.integer(waterColor))
              .put("grass_modifier", Out.string(grassModifier))
              .put("colormap", colormap.toJson());
      grassColor.ifPresent(color -> members.put("grass_color", Out.integer(color)));
      foliageColor.ifPresent(color -> members.put("foliage_color", Out.integer(color)));
      return members.build();
    }

    /// Reads a biome from its object.
    private static Biome read(Node node) {
      node.object(BIOME_MEMBERS, BIOME_OPTIONAL);

      int waterColor = node.member("water_color").intValue();
      OptionalInt grassColor = optionalColor(node, "grass_color");
      OptionalInt foliageColor = optionalColor(node, "foliage_color");
      String grassModifier = node.member("grass_modifier").string();
      Colormap colormap = Colormap.read(node.member("colormap"));

      return node.build(
          () -> new Biome(waterColor, grassColor, foliageColor, grassModifier, colormap));
    }

    /// A color a biome may leave out.
    private static OptionalInt optionalColor(Node node, String name) {
      return node.has(name) ? OptionalInt.of(node.member(name).intValue()) : OptionalInt.empty();
    }
  }

  /// A position in the game's grass and foliage colormaps.
  ///
  /// @param x the position along the temperature axis, from 0 to 255
  /// @param y the position along the downfall axis, from 0 to 255
  public record Colormap(int x, int y) {
    private static final List<String> COLORMAP_MEMBERS = List.of("x", "y");

    /// Refuses a position outside 0 to 255.
    public Colormap {
      Rules.colormapAxis(x, "/x");
      Rules.colormapAxis(y, "/y");
    }

    /// The position as the object the wire holds.
    JsonValue toJson() {
      return Out.members().put("x", Out.integer(x)).put("y", Out.integer(y)).build();
    }

    /// Reads a position from its object.
    private static Colormap read(Node node) {
      node.object(COLORMAP_MEMBERS, List.of());
      int x = node.member("x").intValue();
      int y = node.member("y").intValue();

      return node.build(() -> new Colormap(x, y));
    }
  }

  /// One block of the registry.
  ///
  /// @param mod the id of the mod that registers the block, not empty
  /// @param states the block's properties and default state
  /// @param traits what else the block is
  public record Family(String mod, States states, Traits traits) {
    private static final List<String> FAMILY_MEMBERS = List.of("mod", "states", "traits");

    /// Refuses an empty mod id, and support, partner or sturdy rules that do not name the same
    /// properties of the block each with one of its values, in product order.
    public Family {
      Rules.nonEmpty(mod, "/mod");
      inOrder(states, traits.support().stream().map(Rule::when).toList(), "/traits/support/");
      inOrder(states, traits.partner().stream().map(Rule::when).toList(), "/traits/partner/");
      inOrder(states, traits.sturdy().stream().map(FaceRule::when).toList(), "/traits/sturdy/");
    }

    /// Holds each rule's `when` to the block's properties, and the rules to product order: by the
    /// position of each value in its property's values, the properties in code point order of name.
    /// A rule after one it does not follow, an equal one included, is the one refused.
    private static void inOrder(States states, List<Map<String, String>> whens, String member) {
      List<Integer> previous = null;
      for (int i = 0; i < whens.size(); i++) {
        String at = member + i + "/when";
        Map<String, String> when = whens.get(i);
        if (i > 0 && !when.keySet().equals(whens.get(0).keySet())) {
          throw Violation.at(at, "must name the properties the first rule names");
        }
        var positions = new ArrayList<Integer>();
        for (Map.Entry<String, String> property : when.entrySet()) {
          List<String> values = states.properties().get(property.getKey());
          if (values == null || !values.contains(property.getValue())) {
            throw Violation.at(
                at + "/" + Violation.token(property.getKey()),
                "must be a value of a property of the block");
          }
          positions.add(values.indexOf(property.getValue()));
        }
        if (previous != null && !ascending(previous, positions)) {
          throw Violation.at(at, "must come after the rule before it in product order");
        }
        previous = positions;
      }
    }

    /// Whether one list of value positions comes strictly after another of the same length.
    private static boolean ascending(List<Integer> before, List<Integer> after) {
      for (int i = 0; i < before.size(); i++) {
        int compared = Integer.compare(before.get(i), after.get(i));
        if (compared != 0) {
          return compared < 0;
        }
      }
      return false;
    }

    /// The family as the object the wire holds.
    JsonValue toJson() {
      return Out.members()
          .put("mod", Out.string(mod))
          .put("states", states.toJson())
          .put("traits", traits.toJson())
          .build();
    }

    /// Reads a family from its object.
    private static Family read(Node node) {
      node.object(FAMILY_MEMBERS, List.of());

      String mod = node.member("mod").string();
      States states = States.read(node.member("states"));
      Traits traits = Traits.read(node.member("traits"));

      return node.build(() -> new Family(mod, states, traits));
    }
  }

  /// The properties of a block and the default state's value of each. Its fingerprint is the
  /// family's states fingerprint.
  ///
  /// @param properties each property, by name, with its values in the order the game declares them,
  ///   at least two and none repeated
  /// @param defaults the default state's value of each property, one of its values
  public record States(Map<String, List<String>> properties, Map<String, String> defaults) {
    private static final List<String> STATES_MEMBERS = List.of("default", "properties");

    /// Refuses a property with fewer than two values or a repeated one, and defaults that do not
    /// name exactly the properties with one of their values each.
    public States {
      var values = new LinkedHashMap<String, List<String>>();
      for (Map.Entry<String, List<String>> property : properties.entrySet()) {
        String at = "/properties/" + Violation.token(property.getKey());
        Rules.name(property.getKey(), at);
        Rules.sizeBetween(property.getValue(), 2, Integer.MAX_VALUE, at);
        Rules.names(property.getValue(), at);
        Rules.distinct(property.getValue(), at);
        values.put(property.getKey(), List.copyOf(property.getValue()));
      }
      properties = Collections.unmodifiableMap(new TreeMap<>(Rules.sortedCopy(values)));
      defaults = Collections.unmodifiableMap(new TreeMap<>(Rules.sortedCopy(defaults)));

      for (Map.Entry<String, String> state : defaults.entrySet()) {
        String at = "/default/" + Violation.token(state.getKey());
        Rules.name(state.getKey(), at);
        Rules.name(state.getValue(), at);
        if (!properties.containsKey(state.getKey())
            || !properties.get(state.getKey()).contains(state.getValue())) {
          throw Violation.at(at, "must be a value of a property of the block");
        }
      }

      if (defaults.size() != properties.size()) {
        throw Violation.at("/default", "must name every property of the block");
      }
    }

    /// Tests whether a state names exactly the declared properties, each with a listed value. A
    /// complete state includes the properties that trait rules leave unspecified.
    public boolean contains(Map<String, String> state) {
      if (!properties.keySet().equals(state.keySet())) return false;
      for (Map.Entry<String, List<String>> property : properties.entrySet()) {
        String value = state.get(property.getKey());
        if (value == null || !property.getValue().contains(value)) return false;
      }
      return true;
    }

    /// The states as the object the wire holds.
    JsonValue toJson() {
      return Out.members()
          .put("properties", Out.object(properties, values -> Out.array(values, Out::string)))
          .put("default", Out.object(defaults, Out::string))
          .build();
    }

    /// Reads the states from their object.
    private static States read(Node node) {
      node.object(STATES_MEMBERS, List.of());

      var properties = new LinkedHashMap<String, List<String>>();
      for (Map.Entry<String, Node> property : node.member("properties").entries().entrySet()) {
        var values = new ArrayList<String>();
        for (Node value : property.getValue().array()) {
          values.add(value.string());
        }
        properties.put(property.getKey(), values);
      }

      var defaults = new LinkedHashMap<String, String>();
      for (Map.Entry<String, Node> state : node.member("default").entries().entrySet()) {
        defaults.put(state.getKey(), state.getValue().string());
      }

      return node.build(() -> new States(properties, defaults));
    }
  }

  /// What else a block is. Its fingerprint is the family's traits fingerprint.
  ///
  /// @param blockEntity whether the block has a block entity
  /// @param support the rules that give each state the game holds in place by one neighboring cell
  ///   other than its partner the direction to that cell, empty when no state has one, which the
  ///   wire writes by leaving `support` out
  /// @param partner the rules that give each state that is one half of a block two cells tall the
  ///   direction to the cell of its other half, up or down, empty when no state has one, which the
  ///   wire writes by leaving `partner` out
  /// @param sturdy the rules that give each state with a sturdy face those faces, empty when no
  ///   state has one, which the wire writes by leaving `sturdy` out
  /// @param replaceable whether the game marks the block's states replaceable and does not count
  ///   them as air, which the wire writes by leaving `replaceable` out when false
  /// @param connectionException whether the game excepts the block from connection, so that a
  ///   fence, pane, bars or wall does not connect to it though its face is sturdy, which the wire
  ///   writes by leaving `connection_exception` out when false
  public record Traits(
      boolean blockEntity,
      List<Rule> support,
      List<Rule> partner,
      List<FaceRule> sturdy,
      boolean replaceable,
      boolean connectionException) {
    private static final List<String> TRAITS_MEMBERS = List.of("block_entity");
    private static final String SUPPORT = "support";
    private static final String PARTNER = "partner";
    private static final String STURDY = "sturdy";
    private static final String REPLACEABLE = "replaceable";
    private static final String CONNECTION_EXCEPTION = "connection_exception";
    // The directions a partner can lie in: the other half of a block is above or below it.
    private static final List<Direction> VERTICAL = List.of(Direction.DOWN, Direction.UP);

    /// Copies the rules, and refuses a partner rule whose direction is neither up nor down.
    public Traits {
      support = List.copyOf(support);
      partner = List.copyOf(partner);
      sturdy = List.copyOf(sturdy);
      for (int i = 0; i < partner.size(); i++) {
        if (!VERTICAL.contains(partner.get(i).direction())) {
          throw Violation.at(
              "/" + PARTNER + "/" + i + "/direction", "must be one of the values the schema lists");
        }
      }
    }

    /// The direction from a state of the block to the cell that holds it in place, or empty when no
    /// rule matches the state's properties.
    public Optional<Direction> supportOf(Map<String, String> properties) {
      return first(support, properties);
    }

    /// The direction from a state of the block to the cell of its other half, or empty when no rule
    /// matches the state's properties.
    public Optional<Direction> partnerOf(Map<String, String> properties) {
      return first(partner, properties);
    }

    /// The sturdy faces of a state of the block in the order of `Direction`, or none when no rule
    /// matches the state's properties.
    public List<Direction> sturdyFacesOf(Map<String, String> properties) {
      for (FaceRule rule : sturdy) {
        if (properties.entrySet().containsAll(rule.when().entrySet())) {
          return rule.faces();
        }
      }
      return List.of();
    }

    /// The direction of the first rule whose `when` a state's properties match.
    private static Optional<Direction> first(List<Rule> rules, Map<String, String> properties) {
      for (Rule rule : rules) {
        if (properties.entrySet().containsAll(rule.when().entrySet())) {
          return Optional.of(rule.direction());
        }
      }
      return Optional.empty();
    }

    /// The traits as the object the wire holds.
    JsonValue toJson() {
      Out.Members members =
          Out.members().put("block_entity", blockEntity ? JsonBoolean.TRUE : JsonBoolean.FALSE);
      if (!support.isEmpty()) {
        members.put(SUPPORT, Out.array(support, Rule::toJson));
      }
      if (!partner.isEmpty()) {
        members.put(PARTNER, Out.array(partner, Rule::toJson));
      }
      if (!sturdy.isEmpty()) {
        members.put(STURDY, Out.array(sturdy, FaceRule::toJson));
      }
      if (replaceable) {
        members.put(REPLACEABLE, JsonBoolean.TRUE);
      }
      if (connectionException) {
        members.put(CONNECTION_EXCEPTION, JsonBoolean.TRUE);
      }
      return members.build();
    }

    /// Reads the traits from their object, in which `support`, `partner` and `sturdy` each hold at
    /// least one rule when present, and `replaceable` and `connection_exception` are true when
    /// present.
    private static Traits read(Node node) {
      node.object(
          TRAITS_MEMBERS, List.of(CONNECTION_EXCEPTION, PARTNER, REPLACEABLE, STURDY, SUPPORT));

      boolean blockEntity = node.member("block_entity").bool();
      List<Rule> support = rules(node, SUPPORT, Rule::read);
      List<Rule> partner = rules(node, PARTNER, Rule::read);
      List<FaceRule> sturdy = rules(node, STURDY, FaceRule::read);
      boolean replaceable = node.has(REPLACEABLE) && trueWhenPresent(node.member(REPLACEABLE));
      boolean exception =
          node.has(CONNECTION_EXCEPTION) && trueWhenPresent(node.member(CONNECTION_EXCEPTION));

      return node.build(
          () -> new Traits(blockEntity, support, partner, sturdy, replaceable, exception));
    }

    /// The flag of a trait that the wire leaves out when false, which refuses a false one.
    private static boolean trueWhenPresent(Node flag) {
      if (!flag.bool()) {
        throw flag.violation("must be true when present");
      }
      return true;
    }

    /// The rules of one member, or none when it is left out.
    private static <R> List<R> rules(Node node, String name, Function<Node, R> rule) {
      var read = new ArrayList<R>();
      if (node.has(name)) {
        Node rules = node.member(name);
        List<Node> elements = rules.array();
        if (elements.isEmpty()) {
          throw rules.violation("must hold at least one rule");
        }
        for (Node element : elements) {
          read.add(rule.apply(element));
        }
      }
      return read;
    }
  }

  /// One rule of a block's `support` or `partner` trait: the states whose properties hold every
  /// value of `when` have the cell next to them in `direction` as their support or their partner.
  ///
  /// @param direction the direction to the cell the rule names
  /// @param when the value of each property the rule names, by name
  public record Rule(Direction direction, Map<String, String> when) {
    private static final List<String> RULE_MEMBERS = List.of("direction", "when");

    /// Refuses a property that is not well formed.
    public Rule {
      when = Collections.unmodifiableMap(new TreeMap<>(Rules.properties(when, "/when")));
    }

    /// The rule as the object the wire holds.
    JsonValue toJson() {
      return Out.members()
          .put("direction", Out.wire(direction))
          .put("when", Out.object(when, Out::string))
          .build();
    }

    /// Reads a rule from its object.
    private static Rule read(Node node) {
      node.object(RULE_MEMBERS, List.of());

      Direction direction = node.member("direction").choice(Direction.values());
      var when = new LinkedHashMap<String, String>();
      for (Map.Entry<String, Node> property : node.member("when").entries().entrySet()) {
        when.put(property.getKey(), property.getValue().string());
      }

      return node.build(() -> new Rule(direction, when));
    }
  }

  /// One rule of a block's `sturdy` trait: the states whose properties hold every value of `when`
  /// have the faces of `faces` sturdy.
  ///
  /// @param faces the sturdy faces of the state's cell, by the direction from the cell to each, at
  ///   least one and each once, in the order of `Direction`
  /// @param when the value of each property the rule names, by name
  public record FaceRule(List<Direction> faces, Map<String, String> when) {
    private static final List<String> RULE_MEMBERS = List.of("faces", "when");

    /// Refuses no face, a face repeated or out of order, and a property that is not well formed.
    public FaceRule {
      faces = List.copyOf(faces);
      Rules.sizeBetween(faces, 1, Direction.values().length, "/faces");
      Rules.distinct(faces, "/faces");
      for (int i = 1; i < faces.size(); i++) {
        if (faces.get(i).compareTo(faces.get(i - 1)) < 0) {
          throw Violation.at(
              "/faces/" + i, "must come after the face before it in the order of the directions");
        }
      }
      when = Collections.unmodifiableMap(new TreeMap<>(Rules.properties(when, "/when")));
    }

    /// The rule as the object the wire holds.
    JsonValue toJson() {
      return Out.members()
          .put("faces", Out.array(faces, Out::wire))
          .put("when", Out.object(when, Out::string))
          .build();
    }

    /// Reads a rule from its object.
    private static FaceRule read(Node node) {
      node.object(RULE_MEMBERS, List.of());

      var faces = new ArrayList<Direction>();
      for (Node face : node.member("faces").array()) {
        faces.add(face.choice(Direction.values()));
      }
      var when = new LinkedHashMap<String, String>();
      for (Map.Entry<String, Node> property : node.member("when").entries().entrySet()) {
        when.put(property.getKey(), property.getValue().string());
      }

      return node.build(() -> new FaceRule(faces, when));
    }
  }

  /// A direction from a cell to one of the six next to it. A direction's name on the wire is its
  /// name in lowercase.
  public enum Direction {
    /// Toward lower y.
    DOWN(0, -1, 0),
    /// Toward higher y.
    UP(0, 1, 0),
    /// Toward lower z.
    NORTH(0, 0, -1),
    /// Toward higher z.
    SOUTH(0, 0, 1),
    /// Toward lower x.
    WEST(-1, 0, 0),
    /// Toward higher x.
    EAST(1, 0, 0);

    private final int dx;
    private final int dy;
    private final int dz;

    Direction(int dx, int dy, int dz) {
      this.dx = dx;
      this.dy = dy;
      this.dz = dz;
    }

    /// The step in x to the cell in this direction.
    public int dx() {
      return dx;
    }

    /// The step in y to the cell in this direction.
    public int dy() {
      return dy;
    }

    /// The step in z to the cell in this direction.
    public int dz() {
      return dz;
    }
  }
}

package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonValue;

/// The answer to `GET /v1/info`: the server's versions, dimensions and settings.
///
/// A client sends each version only the members it reads.
///
/// @param mod the sync mod's version, not empty
/// @param game the game version, not empty
/// @param tick the game time when the mod answered
/// @param dimensions every dimension of the server, ascending by id, at least one
/// @param protectionVersion the version of the protection list the server holds, 0 before any is
///   published
/// @param scratchBox the box fidelity runs write, or none
/// @param settings the six settings the game owns
/// @param protocol the version of the protocol the mod serves
public record Info(
    String mod,
    String game,
    long tick,
    List<Dimension> dimensions,
    long protectionVersion,
    ScratchBox scratchBox,
    Settings settings,
    String protocol) {
  /// The request header selecting the protocol for one exchange.
  public static final String PROTOCOL_HEADER = "Assembly-Protocol";

  /// The version of the sync protocol this module implements.
  public static final String PROTOCOL = "0.4.0";

  /// The earlier version that understands predicted properties but not running water.
  public static final String PROTOCOL_WITHOUT_RUNNING_WATER = "0.3.0";

  /// The earlier version a client takes too, whose mod refuses a mask with `predicted`.
  public static final String PROTOCOL_WITHOUT_PREDICTED = "0.2.0";

  /// The two profiles a mod of this version serves. Only CURRENT enables inverse requests.
  public enum Profile {
    LEGACY,
    CURRENT
  }

  private static final List<String> TAKEN =
      List.of(PROTOCOL_WITHOUT_PREDICTED, PROTOCOL_WITHOUT_RUNNING_WATER, PROTOCOL);
  private static final String NOT_TAKEN = "must be one of " + TAKEN;

  /// Whether a client takes this version.
  public static boolean takes(String version) {
    return TAKEN.contains(version);
  }

  private static final List<String> MEMBERS =
      List.of(
          "dimensions",
          "game",
          "mod",
          "protection_version",
          "protocol",
          "scratch_box",
          "settings",
          "tick");

  /// Refuses an empty version, a negative tick or protection version, no dimensions or dimensions
  /// out of order, and a protocol no client takes.
  public Info {
    if (!TAKEN.contains(protocol)) {
      throw Violation.at("/protocol", NOT_TAKEN);
    }
    Rules.nonEmpty(mod, "/mod");
    Rules.nonEmpty(game, "/game");
    Rules.tick(tick, "/tick");
    Rules.atLeast(protectionVersion, 0, "/protection_version");
    dimensions = List.copyOf(dimensions);
    Rules.sizeBetween(dimensions, 1, Integer.MAX_VALUE, "/dimensions");

    for (int i = 1; i < dimensions.size(); i++) {
      if (CodePointOrder.INSTANCE.compare(dimensions.get(i - 1).id(), dimensions.get(i).id())
          >= 0) {
        throw Violation.at("/dimensions/" + i, "must come after the dimension before it, by id");
      }
    }
  }

  /// The info of a mod of [#PROTOCOL], as this module's mod answers it.
  public Info(
      String mod,
      String game,
      long tick,
      List<Dimension> dimensions,
      long protectionVersion,
      ScratchBox scratchBox,
      Settings settings) {
    this(mod, game, tick, dimensions, protectionVersion, scratchBox, settings, PROTOCOL);
  }

  /// Whether the mod takes a mask that names `predicted` properties.
  public boolean takesPredicted() {
    return !protocol.equals(PROTOCOL_WITHOUT_PREDICTED);
  }

  /// Whether the mod checks a rollback's running water against its completed transaction.
  public boolean takesRunningWater() {
    return protocol.equals(PROTOCOL);
  }

  /// The info as the object the wire holds.
  JsonValue toJson() {
    return Out.members()
        .put("protocol", Out.string(protocol))
        .put("mod", Out.string(mod))
        .put("game", Out.string(game))
        .put("tick", Out.integer(tick))
        .put("dimensions", Out.array(dimensions, Dimension::toJson))
        .put("protection_version", Out.integer(protectionVersion))
        .put("scratch_box", Writers.scratchBox(scratchBox))
        .put("settings", settings.toJson())
        .build();
  }

  /// The info as canonical JSON.
  public byte[] toBytes() {
    return Out.bytes(toJson());
  }

  /// Reads the bytes of an info answer, which are canonical JSON.
  public static Parsed<Info> read(byte[] body) {
    return Node.parse(body, Info::read);
  }

  /// Reads the value of an info answer.
  static Parsed<Info> fromJson(JsonValue body) {
    return Node.parse(body, Info::read);
  }

  /// Reads an info from its object, which holds the protocol's version as `protocol`.
  private static Info read(Node node) {
    node.object(MEMBERS, List.of());

    Node served = node.member("protocol");
    String protocol = served.string();
    if (!TAKEN.contains(protocol)) {
      throw served.violation(NOT_TAKEN);
    }

    String mod = node.member("mod").string();
    String game = node.member("game").string();
    long tick = node.member("tick").integer();

    var dimensions = new ArrayList<Dimension>();
    for (Node dimension : node.member("dimensions").array()) {
      dimensions.add(Dimension.read(dimension));
    }

    long protectionVersion = node.member("protection_version").integer();
    Node box = node.member("scratch_box");
    ScratchBox scratchBox = box.isNull() ? ScratchBox.Absent.NONE : Box.read(box);
    Settings settings = Settings.read(node.member("settings"));

    return node.build(() ->
        new Info(mod, game, tick, dimensions, protectionVersion, scratchBox, settings, protocol));
  }

  /// A dimension of the server.
  ///
  /// @param id the dimension's resource location
  /// @param minY the lowest y a cell can have
  /// @param height the count of y layers, a multiple of 16
  public record Dimension(String id, long minY, long height) {
    private static final List<String> DIMENSION_MEMBERS = List.of("height", "id", "min_y");

    /// Refuses an id that is not a resource location or a height that is not a multiple of 16.
    public Dimension {
      Rules.resourceId(id, "/id");
      Rules.height(height, "/height");
    }

    /// The dimension as the object the wire holds.
    JsonValue toJson() {
      return Out.members()
          .put("id", Out.string(id))
          .put("min_y", Out.integer(minY))
          .put("height", Out.integer(height))
          .build();
    }

    /// Reads a dimension from its object.
    private static Dimension read(Node node) {
      node.object(DIMENSION_MEMBERS, List.of());

      String id = node.member("id").string();
      long minY = node.member("min_y").integer();
      long height = node.member("height").integer();

      return node.build(() -> new Dimension(id, minY, height));
    }
  }

  /// The settings the game owns.
  ///
  /// @param randomTickSpeed the `randomTickSpeed` game rule, not negative
  /// @param backupSchedule the backup schedule declared in the mod's configuration, not empty
  /// @param forceloaded each dimension with a forceloaded chunk, by id, with those chunks ascending
  ///   by cz and then by cx
  /// @param tileDrops the `doTileDrops` game rule
  /// @param transactionItemDrops whether a block a transaction removes drops its items
  /// @param saving whether the server writes chunks to disk, false after `save-off`
  public record Settings(
      long randomTickSpeed,
      String backupSchedule,
      Map<String, List<ChunkPos>> forceloaded,
      boolean tileDrops,
      boolean transactionItemDrops,
      boolean saving) {
    private static final List<String> SETTINGS_MEMBERS =
        List.of(
            "backup_schedule",
            "forceloaded",
            "random_tick_speed",
            "saving",
            "tile_drops",
            "transaction_item_drops");

    /// Refuses a negative speed, an empty schedule, or forceloaded chunks that are not a non-empty
    /// ascending list per dimension.
    public Settings {
      Rules.atLeast(randomTickSpeed, 0, "/random_tick_speed");
      Rules.nonEmpty(backupSchedule, "/backup_schedule");

      var chunks = new LinkedHashMap<String, List<ChunkPos>>();
      for (Map.Entry<String, List<ChunkPos>> dimension : forceloaded.entrySet()) {
        String at = "/forceloaded/" + Violation.token(dimension.getKey());
        Rules.resourceId(dimension.getKey(), at);
        chunks.put(dimension.getKey(), forceloadedChunks(dimension.getValue(), at));
      }
      forceloaded = Collections.unmodifiableMap(new TreeMap<>(Rules.sortedCopy(chunks)));
    }

    /// The chunks of one dimension, at least one and ascending by cz and then cx.
    private static List<ChunkPos> forceloadedChunks(List<ChunkPos> chunks, String at) {
      Rules.sizeBetween(chunks, 1, Integer.MAX_VALUE, at);
      for (int i = 1; i < chunks.size(); i++) {
        if (ChunkPos.compareZx(chunks.get(i - 1), chunks.get(i)) >= 0) {
          throw Violation.at(
              at + "/" + i, "must come after the chunk before it, by cz and then cx");
        }
      }
      return List.copyOf(chunks);
    }

    /// The settings as the object the wire holds.
    JsonValue toJson() {
      return Out.members()
          .put("random_tick_speed", Out.integer(randomTickSpeed))
          .put("backup_schedule", Out.string(backupSchedule))
          .put(
              "forceloaded", Out.object(forceloaded, chunks -> Out.array(chunks, ChunkPos::toJson)))
          .put("tile_drops", tileDrops ? JsonBoolean.TRUE : JsonBoolean.FALSE)
          .put(
              "transaction_item_drops", transactionItemDrops ? JsonBoolean.TRUE : JsonBoolean.FALSE)
          .put("saving", saving ? JsonBoolean.TRUE : JsonBoolean.FALSE)
          .build();
    }

    /// Reads the settings from their object.
    private static Settings read(Node node) {
      node.object(SETTINGS_MEMBERS, List.of());

      long randomTickSpeed = node.member("random_tick_speed").integer();
      String backupSchedule = node.member("backup_schedule").string();
      var forceloaded = new LinkedHashMap<String, List<ChunkPos>>();
      for (Map.Entry<String, Node> dimension : node.member("forceloaded").entries().entrySet()) {
        var chunks = new ArrayList<ChunkPos>();
        for (Node chunk : dimension.getValue().array()) {
          chunks.add(ChunkPos.read(chunk));
        }
        forceloaded.put(dimension.getKey(), chunks);
      }

      boolean tileDrops = node.member("tile_drops").bool();
      boolean transactionItemDrops = node.member("transaction_item_drops").bool();
      boolean saving = node.member("saving").bool();

      return node.build(() ->
          new Settings(
              randomTickSpeed,
              backupSchedule,
              forceloaded,
              tileDrops,
              transactionItemDrops,
              saving));
    }
  }
}

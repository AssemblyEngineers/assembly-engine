package org.assemblyengine.sync.core;

import java.io.IOException;
import java.io.Reader;
import java.util.LinkedHashMap;
import java.util.Properties;
import java.util.regex.Pattern;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.ScratchBox;

/// What the mod's configuration declares: the Bearer key, the port, the two settings the mod owns
/// instead of the game, and the scratch box. The mod MUST refuse to start without a declared backup
/// schedule, so there is no value of this record without one.
///
/// @param key the key a request must carry as `Authorization: Bearer <key>`, with no whitespace
/// @param port the loopback port to listen on, from 0 to 65535; 0 picks a free port
/// @param backupSchedule the declared backup schedule, not blank
/// @param transactionItemDrops whether a block a transaction removes drops its items
/// @param scratchBox the box only fidelity runs write, or none
public record SyncConfig(
    String key,
    int port,
    String backupSchedule,
    boolean transactionItemDrops,
    ScratchBox scratchBox) {
  /// The port of the protocol's default address, `http://127.0.0.1:28741`.
  public static final int DEFAULT_PORT = 28741;

  private static final int MAX_PORT = 65535;
  private static final int SCRATCH_BOX_WORDS = 7;
  private static final Pattern SPACES = Pattern.compile(" +");
  private static final String KEY = "key";
  private static final String PORT = "port";
  private static final String BACKUP_SCHEDULE = "backup_schedule";
  private static final String TRANSACTION_ITEM_DROPS = "transaction_item_drops";
  private static final String SCRATCH_BOX = "scratch_box";
  private static final String SCRATCH_BOX_FORM =
      "the setting `scratch_box` must be a dimension and six integers, "
          + "`<dimension> <min x> <min y> <min z> <max x> <max y> <max z>`, with min at most max";

  /// Refuses a blank key or one with whitespace, a port outside 0 to 65535, a blank schedule and a
  /// scratch box whose `min` exceeds its `max` on an axis.
  public SyncConfig {
    if (key.isBlank() || key.chars().anyMatch(Character::isWhitespace)) {
      throw new IllegalArgumentException("the key must not be blank or hold whitespace");
    }
    if (port < 0 || port > MAX_PORT) {
      throw new IllegalArgumentException("the port must be from 0 to " + MAX_PORT);
    }
    if (backupSchedule.isBlank()) {
      throw new IllegalArgumentException("the backup schedule must be declared");
    }
    if (scratchBox instanceof Box box && box.inverted()) {
      throw new IllegalArgumentException(SCRATCH_BOX_FORM);
    }
  }

  /// The outcome of reading a configuration: the configuration, or why the mod must not start.
  public sealed interface Result permits Loaded, Refused {}

  /// A configuration that declares everything the mod needs.
  ///
  /// @param config the configuration
  public record Loaded(SyncConfig config) implements Result {}

  /// A configuration the mod must not start with.
  ///
  /// @param reason what is wrong with it, for the person who edits the file
  public record Refused(String reason) implements Result {}

  /// Reads a configuration in `java.util.Properties` format. `key` and `backup_schedule` are
  /// required, `port` defaults to [#DEFAULT_PORT], `transaction_item_drops` to false and
  /// `scratch_box` to none. A setting the mod does not know is refused, so that a misspelled
  /// `backup_schedule` cannot pass for a default.
  public static Result read(Reader source) throws IOException {
    var file = new Properties();
    file.load(source);
    var settings = new LinkedHashMap<String, String>();
    for (String name : file.stringPropertyNames()) {
      settings.put(name, file.getProperty(name));
    }

    String key = settings.remove(KEY);
    String schedule = settings.remove(BACKUP_SCHEDULE);
    String port = settings.remove(PORT);
    String drops = settings.remove(TRANSACTION_ITEM_DROPS);
    String scratch = settings.remove(SCRATCH_BOX);
    if (key == null || key.isBlank()) {
      return new Refused("The setting `key` is missing, so no request could be authorized.");
    }
    if (schedule == null || schedule.isBlank()) {
      return new Refused(
          "The setting `backup_schedule` is missing: the mod refuses to start without one.");
    }
    if (!settings.isEmpty()) {
      return new Refused("The mod has no setting `" + settings.keySet().iterator().next() + "`.");
    }

    try {
      int listen = port == null ? DEFAULT_PORT : parsePort(port);
      boolean itemDrops = drops != null && parseFlag(drops);
      ScratchBox box = scratch == null ? ScratchBox.Absent.NONE : parseBox(scratch);
      return new Loaded(new SyncConfig(key.strip(), listen, schedule.strip(), itemDrops, box));
    } catch (IllegalArgumentException e) {
      return new Refused("The configuration is not valid: " + e.getMessage());
    }
  }

  /// The box a `scratch_box` setting names: a dimension and the six coordinates of its corners,
  /// separated by spaces. The constructor checks that `min` is at most `max`.
  private static Box parseBox(String text) {
    // A limit of -1 keeps trailing empty words, so the count is of every word the text holds.
    String[] words = SPACES.split(text.strip(), -1);
    if (words.length != SCRATCH_BOX_WORDS) {
      throw new IllegalArgumentException(SCRATCH_BOX_FORM);
    }

    try {
      var min =
          new Position(
              Long.parseLong(words[1]), Long.parseLong(words[2]), Long.parseLong(words[3]));
      var max =
          new Position(
              Long.parseLong(words[4]), Long.parseLong(words[5]), Long.parseLong(words[6]));
      return new Box(words[0], min, max);
    } catch (IllegalArgumentException e) {
      // A number that does not parse, or a dimension that is not a resource location.
      throw new IllegalArgumentException(SCRATCH_BOX_FORM, e);
    }
  }

  /// The port a setting names, with the constructor's range still to check.
  private static int parsePort(String text) {
    try {
      return Integer.parseInt(text.strip());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("the setting `port` must be a number", e);
    }
  }

  /// The flag a setting names: exactly `true` or `false`.
  private static boolean parseFlag(String text) {
    return switch (text.strip()) {
      case "true" -> true;
      case "false" -> false;
      default ->
          throw new IllegalArgumentException(
              "the setting `transaction_item_drops` must be true or false");
    };
  }
}

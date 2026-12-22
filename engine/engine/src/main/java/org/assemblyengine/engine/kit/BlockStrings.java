package org.assemblyengine.engine.kit;

import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.extension.api.space.BlockState;

/// Parses a block string: a block id, and after it an optional list of properties in brackets, as
/// in `minecraft:lantern[hanging=true]`.
final class BlockStrings {
  private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
  private static final Pattern WORD = Pattern.compile("[a-z0-9_]+");
  private static final int MAX_ID = 256;
  private static final int MAX_WORD = 64;

  private BlockStrings() {}

  /// The block a string gives, with only the properties it writes, or nothing for a string of
  /// another form.
  static Optional<BlockState> parse(String written) {
    int bracket = written.indexOf('[');
    String id = bracket < 0 ? written : written.substring(0, bracket);
    if (id.length() > MAX_ID || !ID.matcher(id).matches()) return Optional.empty();

    var properties = new LinkedHashMap<String, String>();
    if (bracket < 0) return Optional.of(new BlockState(id, properties));
    if (!written.endsWith("]")) return Optional.empty();

    // Splitting the list, not matching it with a repeated group, keeps a long string off the stack.
    String listed = written.substring(bracket + 1, written.length() - 1);
    for (String property : listed.split(",", -1)) {
      String[] parts = property.split("=", -1);
      if (parts.length != 2
          || !word(parts[0])
          || !word(parts[1])
          || properties.put(parts[0], parts[1]) != null) {
        return Optional.empty();
      }
    }

    return Optional.of(new BlockState(id, properties));
  }

  private static boolean word(String text) {
    return text.length() <= MAX_WORD && WORD.matcher(text).matches();
  }
}

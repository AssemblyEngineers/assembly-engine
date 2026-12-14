package org.assemblyengine.sync.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;

/// The value rules of the sync protocol's wire format that more than one wire model holds: the
/// patterns, the ranges and the lists with no repeated element. Each takes the pointer, relative to
/// the model being built, of the member it checks.
final class Rules {
  /// The most chunks a snapshot box can name, and the limit of a chunk count.
  static final int MAX_CHUNKS = 2112;

  private static final int MAX_PLACES = 64;
  private static final Pattern RESOURCE_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
  private static final Pattern NAME = Pattern.compile("[a-z0-9_]+");
  private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
  private static final int RESOURCE_ID_LENGTH = 256;
  private static final int NAME_LENGTH = 64;
  private static final int SITE_ID_LENGTH = 4096;
  private static final int BASE64_GROUP = 4;
  private static final int MAX_CHUNK_COORDINATE = 1_875_000;
  private static final int HEIGHT_STEP = 16;
  private static final int MAX_COLOR = 0xFFFFFF;
  private static final int MAX_COLORMAP_AXIS = 255;
  private static final String SHA_256 = "sha256:";

  private Rules() {}

  static void resourceId(String value, String at) {
    if (value.length() > RESOURCE_ID_LENGTH || !RESOURCE_ID.matcher(value).matches()) {
      throw Violation.at(at, "must be a resource location of at most 256 characters");
    }
  }

  /// A block state property name or value.
  static void name(String value, String at) {
    if (value.length() > NAME_LENGTH || !NAME.matcher(value).matches()) {
      throw Violation.at(at, "must be lowercase letters, digits and underscores, at most 64");
    }
  }

  static void names(List<String> values, String at) {
    for (int i = 0; i < values.size(); i++) {
      name(values.get(i), at + "/" + i);
    }
  }

  static void transactionKey(String value, String at) {
    if (!KEY.matcher(value).matches()) {
      throw Violation.at(at, "must be 1 to 128 letters, digits and . _ : -");
    }
  }

  /// A site's id: any text of 1 to 4096 characters, counted as code points as JSON Schema counts.
  static void siteId(String value, String at) {
    int length = value.codePointCount(0, value.length());
    if (length < 1 || length > SITE_ID_LENGTH) {
      throw Violation.at(at, "must be 1 to 4096 characters");
    }
  }

  /// `tx-` and the SHA-256 digest of the key's UTF-8 bytes.
  static String transactionIdOf(String key) {
    String fingerprint = Fingerprint.of(key.getBytes(StandardCharsets.UTF_8)).text();
    return "tx-" + fingerprint.substring(SHA_256.length());
  }

  static void nonEmpty(String value, String at) {
    if (value.isEmpty()) {
      throw Violation.at(at, "must not be empty");
    }
  }

  /// Base64 with padding (RFC 4648 section 4) of at least one group. It is checked by hand because
  /// a repeated group in a regular expression overflows the stack on a payload of some thousands of
  /// groups.
  static void payload(String value, String at) {
    int length = value.length();
    int padding = 0;
    if (length > 0 && value.charAt(length - 1) == '=') {
      padding = length > 1 && value.charAt(length - 2) == '=' ? 2 : 1;
    }
    boolean valid = length >= BASE64_GROUP && length % BASE64_GROUP == 0;
    for (int i = 0; valid && i < length - padding; i++) {
      valid = isBase64Digit(value.charAt(i));
    }
    if (!valid) {
      throw Violation.at(at, "must be base64 with padding");
    }
  }

  /// Whether a char is one of the 64 digits of the base64 alphabet (RFC 4648 table 1).
  private static boolean isBase64Digit(char c) {
    return (c >= 'A' && c <= 'Z')
        || (c >= 'a' && c <= 'z')
        || (c >= '0' && c <= '9')
        || c == '+'
        || c == '/';
  }

  static void atLeast(long value, long minimum, String at) {
    if (value < minimum) {
      throw Violation.at(at, "must be at least " + minimum);
    }
  }

  static void between(long value, long minimum, long maximum, String at) {
    if (value < minimum || value > maximum) {
      throw Violation.at(at, "must be from " + minimum + " to " + maximum);
    }
  }

  static void tick(long value, String at) {
    atLeast(value, 0, at);
  }

  static void chunkCoordinate(long value, String at) {
    between(value, -MAX_CHUNK_COORDINATE, MAX_CHUNK_COORDINATE, at);
  }

  static void chunkCount(long value, String at) {
    between(value, 1, MAX_CHUNKS, at);
  }

  /// A count of y layers, a multiple of 16.
  static void height(long value, String at) {
    if (value < HEIGHT_STEP || value % HEIGHT_STEP != 0) {
      throw Violation.at(at, "must be a multiple of 16, at least 16");
    }
  }

  /// A color as its red, green and blue bytes in that order, one whole number.
  static void color(long value, String at) {
    between(value, 0, MAX_COLOR, at);
  }

  /// A position along an axis of a colormap.
  static void colormapAxis(long value, String at) {
    between(value, 0, MAX_COLORMAP_AXIS, at);
  }

  /// The runs of a palette: pairs of an index and a count that use the palette's entries in the
  /// order it lists them, never the same index twice in a row. Whether they cover the cells of a
  /// chunk depends on the height, so the snapshot checks that. The runs are the member `/runs` and
  /// the palette the member `/palette` of the value being built.
  ///
  /// @param unused what the palette violates when it lists an entry no run uses, as a predicate
  ///   that follows "it"
  static void runs(int paletteSize, SnapshotRuns runs, String unused) {
    sizeBetween(runs.size(), 1, Integer.MAX_VALUE, "/runs");

    int firstUnused = 0;
    int previous = -1;
    for (int i = 0; i < runs.size(); i++) {
      int index = runs.paletteIndex(i);
      if (index < 0 || index >= paletteSize) {
        throw Violation.at("/runs/" + 2 * i, "must be an index of the palette");
      }
      if (index > firstUnused) {
        throw Violation.at(
            "/runs/" + 2 * i, "must not use a palette entry before the entries listed first");
      }
      if (index == previous) {
        throw Violation.at("/runs/" + 2 * i, "must differ from the index of the run before it");
      }
      if (runs.count(i) < 1) throw Violation.at("/runs/" + (2 * i + 1), "must be at least 1");
      firstUnused = Math.max(firstUnused, index + 1);
      previous = index;
    }

    if (firstUnused != paletteSize) {
      throw Violation.at("/palette", unused);
    }
  }

  static void sizeBetween(Collection<?> values, int minimum, int maximum, String at) {
    sizeBetween(values.size(), minimum, maximum, at);
  }

  /// The same check for a count of elements that are not held, such as those of a unit read from a
  /// stream.
  static void sizeBetween(int size, int minimum, int maximum, String at) {
    if (size < minimum || size > maximum) {
      throw Violation.at(at, "must hold from " + minimum + " to " + maximum + " elements");
    }
  }

  /// A list in which no element repeats (`uniqueItems`), reporting the first one that does.
  static void distinct(List<?> values, String at) {
    var seen = new LinkedHashSet<Object>();
    for (int i = 0; i < values.size(); i++) {
      if (!seen.add(values.get(i))) {
        throw Violation.at(at + "/" + i, "must not repeat an element");
      }
    }
  }

  /// The message, places and count of unlisted places of a refusal or a failure: `places` holds the
  /// first 64 places and `unlisted` counts the rest, so it is 0 until 64 are listed.
  static void report(String message, List<Place> places, long unlisted) {
    shape(message, places, unlisted);
    if (unlisted > 0 && places.size() < MAX_PLACES) {
      throw Violation.at("/unlisted", "must be 0 until 64 places are listed");
    }
  }

  /// What the schema of a failure after the 200 holds a report to: a message, at most 64 places and
  /// a count of unlisted places that is not negative. The rule that the count is 0 until 64 places
  /// are listed is left to the one who writes the frame, so a reader takes every frame the schema
  /// does.
  static void shape(String message, List<Place> places, long unlisted) {
    nonEmpty(message, "/message");
    sizeBetween(places, 0, MAX_PLACES, "/places");
    atLeast(unlisted, 0, "/unlisted");
  }

  /// The properties of a block state: names with names for values. Returns them in key order.
  static SortedMap<String, String> properties(Map<String, String> values, String at) {
    for (Map.Entry<String, String> property : values.entrySet()) {
      String where = at + "/" + Violation.token(property.getKey());
      name(property.getKey(), where);
      name(property.getValue(), where);
    }
    return sortedCopy(values);
  }

  /// A new map holding the entries in code point order of their keys, the order the canonical bytes
  /// write them in, so a model holds its members in the same order whichever map it was built from.
  /// The caller copies it into an unmodifiable map.
  static <V> SortedMap<String, V> sortedCopy(Map<String, V> values) {
    var sorted = new TreeMap<String, V>(CodePointOrder.INSTANCE);
    sorted.putAll(values);
    return sorted;
  }
}

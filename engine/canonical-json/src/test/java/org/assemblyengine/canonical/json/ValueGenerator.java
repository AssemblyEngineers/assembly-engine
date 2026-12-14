package org.assemblyengine.canonical.json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.SplittableRandom;

/// Builds random values for the property tests from a seed, so a failing case is reproducible.
///
/// The code points are weighted toward the ones the contract names: the escape table, DEL, the line
/// and paragraph separators, a combining mark, a code point from U+E000 to U+FFFF beside one above
/// U+FFFF, and the noncharacters.
final class ValueGenerator {
  private static final int[] NAMED_CODE_POINTS = {
    0x00, 0x08, 0x09, 0x0A, 0x0C, 0x0D, 0x1F, ' ', '"', '\\', '/', 'A', 'a', 0x7F, 0xE9, 0x301,
    0x7FF, 0x800, 0xD7FF, 0xE000, 0x2028, 0x2029, 0xFDD0, 0xFFFE, 0xFFFF, 0xFF61, 0x10000, 0x1F600,
    0x10FFFF
  };
  private static final long[] NAMED_INTEGERS = {
    0, 1, -1, 9007199254740991L, 9007199254740993L, Long.MIN_VALUE, Long.MAX_VALUE
  };
  private static final int MAX_LENGTH = 6;
  private static final int SURROGATE_COUNT = 0x800;
  private static final int FIRST_SURROGATE = 0xD800;
  private static final int CODE_POINT_COUNT = 0x110000;

  private final SplittableRandom random;

  ValueGenerator(long seed) {
    this.random = new SplittableRandom(seed);
  }

  /// A value nested at most `levels` containers deep.
  JsonValue value(int levels) {
    int kinds = levels == 0 ? 4 : 6;
    return switch (random.nextInt(kinds)) {
      case 0 -> JsonNull.NULL;
      case 1 -> random.nextBoolean() ? JsonBoolean.TRUE : JsonBoolean.FALSE;
      case 2 -> integer();
      case 3 -> new JsonString(text());
      case 4 -> array(levels);
      default -> object(levels);
    };
  }

  /// An array or an object nested at most `levels` containers deep, at least one.
  JsonValue container(int levels) {
    return random.nextBoolean() ? array(levels) : object(levels);
  }

  /// An integer, often at an edge of the range.
  JsonInteger integer() {
    boolean named = random.nextBoolean();
    return new JsonInteger(
        named ? NAMED_INTEGERS[random.nextInt(NAMED_INTEGERS.length)] : random.nextLong());
  }

  /// Text of up to six code points, none a surrogate.
  String text() {
    var text = new StringBuilder();
    int length = random.nextInt(MAX_LENGTH + 1);
    for (int i = 0; i < length; i++) {
      text.appendCodePoint(codePoint());
    }
    return text.toString();
  }

  /// Text that the canonical bytes write as it is: no control character, quotation mark or reverse
  /// solidus.
  String plainText() {
    var text = new StringBuilder();
    int length = random.nextInt(MAX_LENGTH + 1);
    for (int i = 0; i < length; i++) {
      int codePoint = codePoint();
      while (codePoint < ' ' || codePoint == '"' || codePoint == '\\') {
        codePoint = codePoint();
      }
      text.appendCodePoint(codePoint);
    }
    return text.toString();
  }

  /// A random choice from `bound` values, for tests that mutate bytes.
  int nextInt(int bound) {
    return random.nextInt(bound);
  }

  /// An array nested at most `levels` containers deep, at least one.
  JsonArray array(int levels) {
    var elements = new ArrayList<JsonValue>();
    int length = random.nextInt(MAX_LENGTH);
    for (int i = 0; i < length; i++) {
      elements.add(value(levels - 1));
    }
    return new JsonArray(elements);
  }

  /// An object nested at most `levels` containers deep, at least one.
  JsonObject object(int levels) {
    var members = new LinkedHashMap<String, JsonValue>();
    int length = random.nextInt(MAX_LENGTH);
    for (int i = 0; i < length; i++) {
      members.put(text(), value(levels - 1));
    }
    return new JsonObject(members);
  }

  // Either a code point the contract names or any other that is not a surrogate.
  private int codePoint() {
    if (random.nextBoolean()) {
      return NAMED_CODE_POINTS[random.nextInt(NAMED_CODE_POINTS.length)];
    }
    int codePoint = random.nextInt(CODE_POINT_COUNT - SURROGATE_COUNT);
    return codePoint >= FIRST_SURROGATE ? codePoint + SURROGATE_COUNT : codePoint;
  }
}

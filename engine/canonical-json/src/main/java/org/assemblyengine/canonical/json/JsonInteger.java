package org.assemblyengine.canonical.json;

/// A whole number in the range of a signed 64-bit integer, which a `long` holds exactly, so no
/// check is needed.
///
/// @param value the number
public record JsonInteger(long value) implements JsonValue {
  // Terrain is written as palette indexes and run lengths, so a captured world repeats the same few
  // thousand numbers hundreds of millions of times.
  private static final int SHARED = 4097;
  private static final JsonInteger[] SMALL = new JsonInteger[SHARED];

  static {
    for (int value = 0; value < SHARED; value++) SMALL[value] = new JsonInteger(value);
  }

  /// The number, as an object shared by every reader and writer of the same small number.
  public static JsonInteger of(long value) {
    return value >= 0 && value < SHARED ? SMALL[(int) value] : new JsonInteger(value);
  }
}

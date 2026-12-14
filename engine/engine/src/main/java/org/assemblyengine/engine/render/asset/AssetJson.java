package org.assemblyengine.engine.render.asset;

import java.math.BigDecimal;
import java.nio.charset.CharacterCodingException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SequencedMap;
import org.assemblyengine.canonical.json.Utf8;
import org.assemblyengine.engine.reader.Reading;

/// A JSON value read from a file of an asset archive, with the object members in file order and the
/// numbers exact. Canonical JSON cannot read these files: it sorts the members, and a variant is
/// chosen by its place in the file, and it refuses a fraction, which models use for angles and
/// coordinates.
///
/// A file is accepted when it is JSON (RFC 8259) of an object with no member name twice in one
/// object, so [#parse] gives every other file no value.
sealed interface AssetJson
    permits AssetJson.Obj,
        AssetJson.Arr,
        AssetJson.Str,
        AssetJson.Num,
        AssetJson.Bool,
        AssetJson.Null {
  /// The deepest a value may be nested, the limit canonical JSON sets, so a hostile archive cannot
  /// overflow the stack.
  int MAX_DEPTH = 512;

  /// An object, its members in the order of the file.
  ///
  /// @param members the members by name, in file order
  record Obj(SequencedMap<String, AssetJson> members) implements AssetJson {

    /// The member of this name, when the object has one.
    Optional<AssetJson> member(String name) {
      return Optional.ofNullable(members.get(name));
    }

    /// The whole number of the member of this name, `whenAbsent` when there is no such member, and
    /// nothing when the member is not a whole number that an `int` holds.
    OptionalInt integer(String name, int whenAbsent) {
      AssetJson value = members.get(name);
      if (value == null) {
        return OptionalInt.of(whenAbsent);
      }
      return value instanceof Num number ? number.integer() : OptionalInt.empty();
    }
  }

  /// An array.
  ///
  /// @param items the items in order
  record Arr(List<AssetJson> items) implements AssetJson {}

  /// A string.
  ///
  /// @param value the string
  record Str(String value) implements AssetJson {}

  /// A number, kept exact because a number crosses into the rasterizer's input.
  ///
  /// @param text the number exactly as the file writes it, which is what the game reads where it
  ///   wants a string, so `1e2` is not `100` there
  record Num(String text) implements AssetJson {

    /// The number as an `int`, when it is a whole number (`2`, `2.0` and `2e0` are) that an `int`
    /// holds. Zero is the integer 0 whatever its exponent. For any other number the count of digits
    /// before the point is checked first, in a `long` because an exponent near the limit of an
    /// `int` scale overflows an `int` difference, so a huge exponent of either sign gives nothing
    /// and cannot make the conversion allocate or throw.
    OptionalInt integer() {
      return ModelNumbers.integer(text);
    }

    int compareTo(BigDecimal other) {
      return ModelNumbers.compare(text, other.toString());
    }

    int signum() {
      return ModelNumbers.parts(text).sign();
    }

    BigDecimal decimal() {
      return ModelNumbers.decimal(text);
    }

    double doubleValue() {
      // A zero coefficient has no sign, while a negative nonzero underflow keeps its sign.
      return signum() == 0 ? 0 : Double.parseDouble(text);
    }

    float floatValue() {
      return signum() == 0 ? 0 : Float.parseFloat(text);
    }
  }

  /// `true` or `false`.
  ///
  /// @param value the boolean
  record Bool(boolean value) implements AssetJson {}

  /// `null`.
  record Null() implements AssetJson {}

  /// Reads the bytes of a file as an accepted file, or nothing when they are not one: not
  /// well-formed UTF-8, not a JSON text, not an object, or an object with a name twice.
  static Optional<Obj> parse(byte[] bytes) {
    String text;
    try {
      text = Utf8.decode(bytes);
    } catch (CharacterCodingException e) {
      // A file that is not JSON gives its cell no assets, so this is an answer and not a fault.
      return Optional.empty();
    }

    return switch (new AssetJsonReader(text).document()) {
      case Reading.Accepted<AssetJson> accepted when accepted.value() instanceof Obj object ->
          Optional.of(object);
      case Reading.Accepted<AssetJson> _, Reading.Refused<AssetJson> _ -> Optional.empty();
    };
  }
}

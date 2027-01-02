package org.assemblyengine.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A member's value as JSON of its declared type, read back as the type a lowerer's read gives. An
/// integer is a JSON integer, a number the string of its canonical spelling, a resource id, an
/// element name, a data file path and a choice a string of its characters, a box an object of `min`
/// and `max` corners of three integers each, positions an array of such corners, integers an array
/// of JSON integers, element names an array of strings, and records an array of objects of one
/// member for each field.
final class Values {
  private static final Pattern NUMBER = Pattern.compile("(-?)([0-9]+)(?:\\.([0-9]+)|/([0-9]+))?");

  private Values() {}

  /// Refuses a fallback read of a different declaration or a different scalar type.
  static void checkDeclaration(List<Member> members, Member member, Member.Type type) {
    if (member.type() != type || !members.contains(member)) {
      throw new IllegalArgumentException(member.name().text() + " is not a declared " + type);
    }
  }

  /// Reads the registered default from the scalar's captured presentation.
  static JsonValue defaultValue(Member member, JsonObject facts) {
    JsonValue fallback = facts.members().get("default");
    if (fallback == null) {
      throw new IllegalArgumentException(member.name().text() + " has no registered default");
    }
    return fallback;
  }

  /// Resolves the captured name of the setting an absent member inherits.
  static Name inheritedName(Member member, JsonObject facts) {
    if (facts.members().get("inherits") instanceof JsonString(String name)) {
      return new Name(name);
    }
    throw new IllegalArgumentException(member.name().text() + " inherits no setting");
  }

  /// Refuses a value that is not JSON of its member's type, naming what was given.
  private static IllegalArgumentException mismatch(Member member, JsonValue value) {
    return new IllegalArgumentException(
        "the value of " + member.name().text() + " is not of type " + member.type() + ": " + value);
  }

  /// An integer.
  static long integer(Member member, JsonValue value) {
    if (value instanceof JsonInteger(long integer)) {
      return integer;
    }
    throw mismatch(member, value);
  }

  /// The characters of a resource id, an element name, a data file path or a choice's word.
  static String string(Member member, JsonValue value) {
    if (value instanceof JsonString(String text)) {
      return text;
    }
    throw mismatch(member, value);
  }

  /// The index of a choice's word among the words the member declares.
  static int choice(Member member, JsonValue value) {
    requireFixed(member);
    int index = member.choices().indexOf(string(member, value));
    if (index < 0) {
      throw mismatch(member, value);
    }
    return index;
  }

  /// A socket's word order can change with the lock.
  static void requireFixed(Member member) {
    if (member.choiceSocket().isPresent()) {
      throw new IllegalArgumentException("A socket choice has no index. Use a choiceWord read instead.");
    }
  }

  /// The binding checked socket membership against the current offers.
  static Name choiceWord(Member member, JsonValue value) {
    if (member.choiceSocket().isEmpty()) choice(member, value);
    return new Name(string(member, value));
  }

  /// A box from its two corners.
  static Box box(Member member, JsonValue value) {
    if (value instanceof JsonObject(var members) && members.size() == 2) {
      JsonValue min = members.get("min");
      JsonValue max = members.get("max");
      if (min != null && max != null) {
        return new Box(position(member, min), position(member, max));
      }
    }
    throw mismatch(member, value);
  }

  /// Positions, in the order given.
  static List<Position> positions(Member member, JsonValue value) {
    var positions = new ArrayList<Position>();
    for (JsonValue item : array(member, value)) {
      positions.add(position(member, item));
    }
    return List.copyOf(positions);
  }

  /// Integers, in the order given.
  static List<Long> integers(Member member, JsonValue value) {
    var integers = new ArrayList<Long>();
    for (JsonValue item : array(member, value)) {
      integers.add(integer(member, item));
    }
    return List.copyOf(integers);
  }

  /// The items of a list of element names or of records.
  static List<JsonValue> array(Member member, JsonValue value) {
    if (value instanceof JsonArray(List<JsonValue> items)) {
      return items;
    }
    throw mismatch(member, value);
  }

  /// A number as the reduced fraction its canonical spelling stands for: an integer over 1, a
  /// decimal as its digits over a power of ten, a fraction as written, each reduced.
  static Rational number(Member member, JsonValue value) {
    Matcher number = NUMBER.matcher(string(member, value));
    if (!number.matches()) {
      throw mismatch(member, value);
    }
    BigInteger numerator = new BigInteger(number.group(2));
    BigInteger denominator = BigInteger.ONE;
    if (number.group(3) != null) {
      numerator = new BigInteger(number.group(2) + number.group(3));
      denominator = BigInteger.TEN.pow(number.group(3).length());
    } else if (number.group(4) != null) {
      denominator = new BigInteger(number.group(4));
    }
    if (denominator.signum() == 0) {
      throw mismatch(member, value);
    }
    if (!number.group(1).isEmpty()) {
      numerator = numerator.negate();
    }
    BigInteger divisor = numerator.gcd(denominator);
    return new Rational(
        numerator.divide(divisor).longValueExact(), denominator.divide(divisor).longValueExact());
  }

  /// An index of a list of `size` items, refused when it is negative or not below the size.
  static int index(int index, int size) {
    if (index < 0 || index >= size) {
      throw new IllegalArgumentException(
          "the index " + index + " is not one of the " + size + " items");
    }
    return index;
  }

  /// The name of an element.
  static Name name(Member member, JsonValue value) {
    return new Name(string(member, value));
  }

  /// A position from an array of its three coordinates.
  private static Position position(Member member, JsonValue value) {
    if (value instanceof JsonArray(List<JsonValue> items)
        && items.size() == 3
        && items.get(0) instanceof JsonInteger(long x)
        && items.get(1) instanceof JsonInteger(long y)
        && items.get(2) instanceof JsonInteger(long z)) {
      return new Position(x, y, z);
    }
    throw mismatch(member, value);
  }
}

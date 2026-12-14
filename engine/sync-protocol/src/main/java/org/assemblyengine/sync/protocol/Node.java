package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// A value of a body being read, with its place in the body. Every wire model reads itself through
/// one, so a type error is reported at the member that has it.
///
/// A node checks the shape of JSON: that a value is an object, an array, a string, an integer or a
/// boolean, which members an object has, and the count of a fixed-size array. The wire model checks
/// every other rule of the protocol in its constructor.
final class Node {
  private final JsonValue value;
  private final String pointer;

  Node(JsonValue value) {
    this(value, "");
  }

  /// A value of a body being read, at the place the pointer names.
  Node(JsonValue value, String pointer) {
    this.value = value;
    this.pointer = pointer;
  }

  /// Reads the value of a body with a model's reader, answering a violation as an invalid body.
  static <T> Parsed<T> parse(JsonValue body, Function<Node, T> reader) {
    try {
      return new Parsed.Accepted<>(reader.apply(new Node(body)));
    } catch (Violation e) {
      return invalidMembers(e);
    }
  }

  /// Reads the bytes of a body as canonical JSON and then with a model's reader. The message does
  /// not repeat the reader's reason, which can quote the body.
  static <T> Parsed<T> parse(byte[] body, Function<Node, T> reader) {
    ReadResult read = CanonicalJson.read(body);

    if (read instanceof ReadResult.Accepted accepted) {
      return parse(accepted.value(), reader);
    }
    return notCanonical();
  }

  /// The answer to a body that breaks a rule of the protocol: 400 `invalid_members` at the member
  /// that does.
  static <T> Parsed<T> invalidMembers(Violation violation) {
    var place = new Place.Member(violation.pointer());
    String message = "A member does not match the schema: it " + violation.rule() + ".";
    return new Parsed.Invalid<>(
        new Refusal(RefusalCode.INVALID_MEMBERS, message, List.of(place), 0));
  }

  /// The answer to a body that is not canonical JSON: 400 `invalid_json`.
  static <T> Parsed<T> notCanonical() {
    String message = "The body is not canonical JSON.";
    return new Parsed.Invalid<>(new Refusal(RefusalCode.INVALID_JSON, message, List.of(), 0));
  }

  /// Builds a model from values already read, placing a violation of its constructor at this node.
  <T> T build(Supplier<T> constructor) {
    try {
      return constructor.get();
    } catch (Violation e) {
      throw e.under(pointer);
    }
  }

  /// This node as an object with exactly the required members and any of the optional ones.
  Node object(List<String> required, List<String> optional) {
    JsonObject object = asObject();
    for (String name : object.members().keySet()) {
      if (!required.contains(name) && !optional.contains(name)) {
        throw Violation.placed(
            pointer + "/" + Violation.token(name), "is not a member the schema has");
      }
    }
    for (String name : required) {
      if (!object.members().containsKey(name)) {
        throw Violation.placed(pointer, "lacks a member the schema requires");
      }
    }
    return this;
  }

  /// A violation of a rule by this node, for a check that needs the model it is in.
  Violation violation(String rule) {
    return Violation.placed(pointer, rule);
  }

  boolean isNull() {
    return value instanceof JsonNull;
  }

  boolean has(String name) {
    return asObject().members().containsKey(name);
  }

  /// The member of an object this node has already been checked to hold.
  Node member(String name) {
    JsonValue member = asObject().members().get(name);
    Objects.requireNonNull(member, "a member the caller checked for is missing");
    return new Node(member, pointer + "/" + Violation.token(name));
  }

  /// The members of an object whose keys the protocol leaves free, in key order.
  Map<String, Node> entries() {
    var entries = new LinkedHashMap<String, Node>();
    for (Map.Entry<String, JsonValue> member : asObject().members().entrySet()) {
      String key = member.getKey();
      entries.put(key, new Node(member.getValue(), pointer + "/" + Violation.token(key)));
    }
    return entries;
  }

  /// The elements of this node as an array, in order.
  List<Node> array() {
    if (!(value instanceof JsonArray array)) {
      throw Violation.placed(pointer, "must be an array");
    }
    var elements = new ArrayList<Node>();
    for (int i = 0; i < array.elements().size(); i++) {
      elements.add(new Node(array.elements().get(i), pointer + "/" + i));
    }
    return elements;
  }

  /// This node as an array of exactly a count of elements.
  List<Node> array(int count) {
    List<Node> elements = array();
    if (elements.size() != count) {
      throw Violation.placed(pointer, "must be an array of exactly " + count + " elements");
    }
    return elements;
  }

  /// The text of this node as a string.
  String string() {
    if (!(value instanceof JsonString string)) {
      throw Violation.placed(pointer, "must be a string");
    }
    return string.value();
  }

  /// The number of this node as an integer.
  long integer() {
    if (!(value instanceof JsonInteger integer)) {
      throw Violation.placed(pointer, "must be an integer");
    }
    return integer.value();
  }

  /// An integer that fits a Java `int`; the model's constructor holds the protocol's narrower
  /// range.
  int intValue() {
    long integer = integer();
    if (integer < Integer.MIN_VALUE || integer > Integer.MAX_VALUE) {
      throw Violation.placed(pointer, "must be an integer in the range of the member");
    }
    return (int) integer;
  }

  /// The truth value of this node as a boolean.
  boolean bool() {
    if (!(value instanceof JsonBoolean bool)) {
      throw Violation.placed(pointer, "must be a boolean");
    }
    return bool == JsonBoolean.TRUE;
  }

  /// The constant of an enum whose wire name, its name in lowercase, this node holds.
  <E extends Enum<E>> E choice(E[] constants) {
    String text = string();
    for (E constant : constants) {
      if (wireName(constant).equals(text)) {
        return constant;
      }
    }
    throw Violation.placed(pointer, "must be one of the values the schema lists");
  }

  /// The name an enum constant has on the wire.
  static String wireName(Enum<?> constant) {
    return constant.name().toLowerCase(Locale.ROOT);
  }

  /// This node as an object, refusing any other kind of value.
  private JsonObject asObject() {
    if (!(value instanceof JsonObject object)) {
      throw Violation.placed(pointer, "must be an object");
    }
    return object;
  }
}

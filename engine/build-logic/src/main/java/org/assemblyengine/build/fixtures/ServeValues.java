package org.assemblyengine.build.fixtures;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.build.fixtures.ServeKinds.Field;
import org.assemblyengine.build.fixtures.ServeKinds.Member;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// The values of members as the `ae serve` contract moves them across the protocol: the JSON a
/// value of a declared type is read as from a design file, whether a JSON value is one of a type,
/// the text the engine's printer writes for it, and the block an edit rewrites in canonical form.
/// Canonical form is written from the tokens, by the list wrapping check's writer with each number
/// spelled as canonical form spells it.
final class ServeValues {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
  private static final Pattern RESOURCE_ID = Pattern.compile("[a-z0-9_.\\-]+:[a-z0-9_.\\-/]+");
  private static final Pattern DATA_FILE =
      Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?(/[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?)*");
  private static final Pattern NUMBER =
      Pattern.compile("(0|-?[1-9][0-9]*)(\\.[0-9]+|/(0|[1-9][0-9]*))?|-0\\.[0-9]*[1-9][0-9]*");
  // The tokens a number member can be written as.
  private static final Set<String> NUMBER_TOKENS = Set.of("Integer", "Decimal", "Fraction");

  private ServeValues() {}

  /// The JSON of a member's value as written, or empty when the value is not of the member's type.
  static Optional<JsonNode> read(Member member, Ebnf.Symbol value, int[] text) {
    return read(member.type(), member.words(), member.fields(), value, text);
  }

  private static Optional<JsonNode> read(
      String type, List<String> words, List<Field> fields, Ebnf.Symbol value, int[] text) {
    String spelling = Language.spelling(text, value);
    return switch (type) {
      case "INTEGER" ->
          value.name().equals("Integer")
              ? Optional.of(JSON.getNodeFactory().numberNode(Long.parseLong(spelling)))
              : Optional.empty();
      case "NUMBER" ->
          NUMBER_TOKENS.contains(value.name())
              ? Optional.of(
                  JSON.getNodeFactory()
                      .stringNode(NumberSyntax.canonicalNumber(value.name(), spelling)))
              : Optional.empty();
      case "RESOURCE_ID", "DATA_FILE" ->
          value.name().equals("String")
              ? Optional.of(JSON.getNodeFactory().stringNode(unquoted(spelling)))
              : Optional.empty();
      case "ELEMENT", "SLOT", "CHOICE" ->
          value.name().equals("Word")
              ? Optional.of(JSON.getNodeFactory().stringNode(spelling))
              : Optional.empty();
      case "BOX" -> value.name().equals("record") ? box(value, text) : Optional.empty();
      case "POSITIONS" -> value.name().equals("list") ? positions(value, text) : Optional.empty();
      case "PROPERTIES" ->
          value.name().equals("record") ? properties(value, text) : Optional.empty();
      case "ELEMENTS" ->
          value.name().equals("list") ? strings(value, text, "Word") : Optional.empty();
      // A list of strings, such as `uses` and `roles`, which are strings and not names.
      case "STRINGS" ->
          value.name().equals("list") ? strings(value, text, "String") : Optional.empty();
      case "RECORDS" ->
          value.name().equals("list") ? records(fields, value, text) : Optional.empty();
      default -> Optional.empty();
    };
  }

  // The characters between the quotes, with the two escapes the grammar has read back.
  private static String unquoted(String spelling) {
    var out = new StringBuilder();
    String inner = spelling.substring(1, spelling.length() - 1);
    for (int i = 0; i < inner.length(); i++) {
      char c = inner.charAt(i);
      if (c == '\\' && i + 1 < inner.length()) {
        i++;
        c = inner.charAt(i);
      }
      out.append(c);
    }
    return out.toString();
  }

  private static Optional<JsonNode> box(Ebnf.Symbol record, int[] text) {
    Map<String, Ebnf.Symbol> members = new TreeMap<>();
    for (Ebnf.Symbol member : ShapeSyntax.members(record)) {
      members.put(Language.spelling(text, member.first("Name")), ShapeSyntax.value(member));
    }
    if (!members.keySet().equals(Set.of("min", "max")) || ShapeSyntax.members(record).size() != 2) {
      return Optional.empty();
    }

    ObjectNode box = JSON.createObjectNode();
    for (String corner : List.of("max", "min")) {
      Optional<ArrayNode> point = point(members.get(corner), text);
      if (point.isEmpty()) {
        return Optional.empty();
      }
      box.set(corner, point.get());
    }
    return Optional.of(box);
  }

  // Block properties: each name once, with a word or a whole number of at most 64 characters as its
  // value, which the JSON holds as a string.
  private static Optional<JsonNode> properties(Ebnf.Symbol record, int[] text) {
    ObjectNode properties = JSON.createObjectNode();
    Set<String> seen = new java.util.TreeSet<>();
    Map<String, String> sorted = new TreeMap<>();
    for (Ebnf.Symbol member : ShapeSyntax.members(record)) {
      String name = Language.spelling(text, member.first("Name"));
      Ebnf.Symbol value = ShapeSyntax.value(member);
      String spelling = Language.spelling(text, value);
      boolean accepted =
          (value.name().equals("Word") || value.name().equals("Integer"))
              && !spelling.startsWith("-")
              && spelling.length() <= 64
              && name.length() <= 64;
      if (!accepted || !seen.add(name)) {
        return Optional.empty();
      }
      sorted.put(name, spelling);
    }
    sorted.forEach(properties::put);
    return Optional.of(properties);
  }

  // A list of exactly three integers, at a member's level.
  private static Optional<ArrayNode> point(Ebnf.Symbol list, int[] text) {
    if (!list.name().equals("list")) {
      return Optional.empty();
    }
    List<Ebnf.Symbol> items = ShapeSyntax.items(list);
    ArrayNode point = JSON.createArrayNode();
    for (Ebnf.Symbol item : items) {
      if (item.all("scalar").isEmpty() || !scalarKind(item.first("scalar")).equals("Integer")) {
        return Optional.empty();
      }
      point.add(Long.parseLong(Language.spelling(text, item.first("scalar"))));
    }
    return items.size() == 3 ? Optional.of(point) : Optional.empty();
  }

  private static Optional<JsonNode> positions(Ebnf.Symbol list, int[] text) {
    ArrayNode positions = JSON.createArrayNode();
    for (Ebnf.Symbol item : ShapeSyntax.items(list)) {
      if (item.name().equals("record") || item.all("scalarList").isEmpty()) {
        return Optional.empty();
      }
      List<Ebnf.Symbol> scalars = item.first("scalarList").all("scalar");
      if (scalars.size() != 3 || scalars.stream().anyMatch(s -> !scalarKind(s).equals("Integer"))) {
        return Optional.empty();
      }
      ArrayNode point = positions.addArray();
      scalars.forEach(s -> point.add(Long.parseLong(Language.spelling(text, s))));
    }
    return Optional.of(positions);
  }

  private static Optional<JsonNode> strings(Ebnf.Symbol list, int[] text, String token) {
    ArrayNode strings = JSON.createArrayNode();
    for (Ebnf.Symbol item : ShapeSyntax.items(list)) {
      if (item.name().equals("record")
          || item.all("scalar").isEmpty()
          || !scalarKind(item.first("scalar")).equals(token)) {
        return Optional.empty();
      }
      String spelling = Language.spelling(text, item.first("scalar"));
      strings.add(token.equals("String") ? unquoted(spelling) : spelling);
    }
    return Optional.of(strings);
  }

  private static Optional<JsonNode> records(List<Field> fields, Ebnf.Symbol list, int[] text) {
    ArrayNode records = JSON.createArrayNode();
    for (Ebnf.Symbol item : ShapeSyntax.items(list)) {
      if (!item.name().equals("record")) {
        return Optional.empty();
      }
      Optional<ObjectNode> record = record(fields, item, text);
      if (record.isEmpty()) {
        return Optional.empty();
      }
      records.add(record.get());
    }
    return Optional.of(records);
  }

  private static Optional<ObjectNode> record(List<Field> fields, Ebnf.Symbol record, int[] text) {
    ObjectNode object = JSON.createObjectNode();
    for (Ebnf.Symbol member : ShapeSyntax.members(record)) {
      String name = Language.spelling(text, member.first("Name"));
      Optional<Field> field = fields.stream().filter(f -> f.name().equals(name)).findFirst();
      Optional<JsonNode> value =
          field.flatMap(f -> read(f.type(), f.words(), List.of(), ShapeSyntax.value(member), text));
      if (value.isEmpty() || object.has(name)) {
        return Optional.empty();
      }
      object.set(name, value.get());
    }
    return fields.stream().noneMatch(field -> field.required() && !object.has(field.name()))
        ? Optional.of(object)
        : Optional.empty();
  }

  private static String scalarKind(Ebnf.Symbol scalar) {
    return ((Ebnf.Symbol) scalar.children().getFirst()).name();
  }

  /// The text the printer writes for a JSON value of a member's type on one line, or empty when the
  /// value is not one of the type.
  static Optional<String> print(Member member, JsonNode value) {
    return print(member.type(), member.words(), member.fields(), value);
  }

  private static Optional<String> print(
      String type, List<String> words, List<Field> fields, JsonNode value) {
    return switch (type) {
      case "INTEGER" ->
          value.isIntegralNumber() && value.canConvertToLong()
              ? Optional.of(Long.toString(value.asLong()))
              : Optional.empty();
      // The canonical form of the block respells the number, as it respells every number in it.
      case "NUMBER" ->
          value.isString() && number(value.asString())
              ? Optional.of(value.asString())
              : Optional.empty();
      case "RESOURCE_ID" -> matching(value, RESOURCE_ID);
      case "ELEMENT", "SLOT" ->
          value.isString() && NAME.matcher(value.asString()).matches()
              ? Optional.of(value.asString())
              : Optional.empty();
      case "DATA_FILE" -> matching(value, DATA_FILE);
      case "CHOICE" ->
          value.isString() && words.contains(value.asString())
              ? Optional.of(value.asString())
              : Optional.empty();
      case "BOX" -> printBox(value);
      case "POSITIONS" -> printPositions(value);
      case "ELEMENTS" -> printNames(value);
      case "RECORDS" -> printRecords(fields, value);
      default -> Optional.empty();
    };
  }

  private static Optional<String> matching(JsonNode value, Pattern pattern) {
    return value.isString() && pattern.matcher(value.asString()).matches()
        ? Optional.of(quoted(value.asString()))
        : Optional.empty();
  }

  // A number the syntax stage accepts as a member's value: a token of the grammar, an integer in
  // the
  // signed 64-bit range, and a decimal or a fraction with no part past the limit of digits, no zero
  // denominator and a reduced value in the range, which the number checks of the language give.
  private static boolean number(String spelling) {
    if (!NUMBER.matcher(spelling).matches()) {
      return false;
    }
    if (spelling.indexOf('/') < 0 && spelling.indexOf('.') < 0) {
      BigInteger integer = new BigInteger(spelling);
      return integer.compareTo(NumberSyntax.LONG_MIN) >= 0
          && integer.compareTo(NumberSyntax.LONG_MAX) <= 0;
    }
    return NumberSyntax.value(spelling).filter(NumberSyntax.Value::fits).isPresent();
  }

  private static String quoted(String characters) {
    return "\"" + characters.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  private static Optional<String> printBox(JsonNode value) {
    if (!value.isObject() || value.size() != 2) {
      return Optional.empty();
    }
    Optional<String> min = printPoint(value.path("min"));
    Optional<String> max = printPoint(value.path("max"));
    if (min.isEmpty() || max.isEmpty() || inverted(value.path("min"), value.path("max"))) {
      return Optional.empty();
    }
    return Optional.of("{min = " + min.get() + " max = " + max.get() + "}");
  }

  // A box whose minimum is above its maximum on an axis, which binding refuses as inverted.
  private static boolean inverted(JsonNode min, JsonNode max) {
    for (int axis = 0; axis < 3; axis++) {
      if (min.get(axis).asLong() > max.get(axis).asLong()) {
        return true;
      }
    }
    return false;
  }

  private static Optional<String> printPoint(JsonNode value) {
    if (!value.isArray() || value.size() != 3) {
      return Optional.empty();
    }
    var coordinates = new ArrayList<String>();
    for (JsonNode coordinate : value) {
      if (!coordinate.isIntegralNumber() || !coordinate.canConvertToLong()) {
        return Optional.empty();
      }
      coordinates.add(Long.toString(coordinate.asLong()));
    }
    return Optional.of("[" + String.join(", ", coordinates) + "]");
  }

  private static Optional<String> printPositions(JsonNode value) {
    if (!value.isArray()) {
      return Optional.empty();
    }
    var points = new ArrayList<String>();
    for (JsonNode point : value) {
      Optional<String> printed = printPoint(point);
      if (printed.isEmpty()) {
        return Optional.empty();
      }
      points.add(printed.get());
    }
    return Optional.of("[" + String.join(", ", points) + "]");
  }

  private static Optional<String> printNames(JsonNode value) {
    if (!value.isArray()) {
      return Optional.empty();
    }
    var names = new ArrayList<String>();
    for (JsonNode name : value) {
      if (!name.isString() || !NAME.matcher(name.asString()).matches()) {
        return Optional.empty();
      }
      names.add(name.asString());
    }
    return Optional.of("[" + String.join(", ", names) + "]");
  }

  private static Optional<String> printRecords(List<Field> fields, JsonNode value) {
    if (!value.isArray()) {
      return Optional.empty();
    }
    var records = new ArrayList<String>();
    for (JsonNode record : value) {
      if (!record.isObject()) {
        return Optional.empty();
      }
      var members = new ArrayList<String>();
      int written = 0;
      for (Field field : fields) {
        if (!field.required() && !record.has(field.name())) {
          continue;
        }
        Optional<String> printed =
            print(field.type(), field.words(), List.of(), record.path(field.name()));
        if (printed.isEmpty()) {
          return Optional.empty();
        }
        members.add(field.name() + " = " + printed.get());
        written++;
      }
      if (written != record.size()) {
        return Optional.empty();
      }
      records.add("{" + String.join(" ", members) + "}");
    }
    return Optional.of("[" + String.join(", ", records) + "]");
  }

  /// The canonical form of one block, with no line feed after its closing brace, or empty when the
  /// text does not match the grammar.
  static Optional<String> canonicalBlock(Language language, String block) {
    Language.Reading reading =
        language.read("block.ae", (block + "\n").getBytes(StandardCharsets.UTF_8));
    return canonicalSource(language, reading.source())
        .map(written -> written.substring(0, written.length() - 1));
  }

  /// Canonicalizes source with the exact number spellings and list layout of the language.
  static Optional<String> canonicalSource(Language language, Language.Source source) {
    if (source.tree().isEmpty()) {
      return Optional.empty();
    }

    int[] text = source.text();
    var respelled = new StringBuilder();
    int at = 0;
    for (Ebnf.Symbol number : NumberSyntax.numbers(source.tree().orElseThrow())) {
      respelled.append(new String(text, at, number.start() - at));
      respelled.append(
          NumberSyntax.canonicalNumber(number.name(), Language.spelling(text, number)));
      at = number.end();
    }
    respelled.append(new String(text, at, text.length - at));

    Language.Reading canonical =
        language.read("block.ae", respelled.toString().getBytes(StandardCharsets.UTF_8));
    return Optional.of(WrapSyntax.canonical(canonical.source()).text());
  }

  /// The canonical JSON text of a value, as a server line holds it.
  static String canonical(JsonNode node) {
    try {
      return new String(
          ReferenceJson.write(ReferenceJson.parse(JSON.writeValueAsBytes(node))),
          StandardCharsets.UTF_8);
    } catch (ReferenceJson.Refused refused) {
      throw new IllegalStateException("the model built a value that is not JSON", refused);
    }
  }
}

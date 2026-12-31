package org.assemblyengine.engine.language;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Kinds.Declared;
import org.assemblyengine.engine.language.Kinds.Field;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;

/// Validates a protocol value using the language's syntax and binding checks.
final class PrintValues {
  // The grammar's `Name`, which a word holds.
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

  // A whole number as a property value: no sign and no leading zero.
  private static final Pattern WHOLE = Pattern.compile("0|[1-9][0-9]*");

  private PrintValues() {}

  /// Checks a value against captured data paths in the target file's context.
  static Optional<String> spelling(
      Declared declaration,
      JsonValue value,
      String path,
      Kinds kinds,
      java.util.function.Predicate<String> isDataFile) {
    return spelling(
        declaration.type(),
        declaration.choices(),
        declaration.fields(),
        value,
        path,
        kinds,
        isDataFile);
  }

  /// Checks one declared type after constructing its source spelling.
  private static Optional<String> spelling(
      Kinds.Type type,
      List<String> choices,
      List<Field> fields,
      JsonValue value,
      String path,
      Kinds kinds,
      java.util.function.Predicate<String> isDataFile) {
    Optional<String> text = text(type, fields, value, path, kinds, isDataFile);
    if (text.isEmpty()) {
      return Optional.empty();
    }

    String source = "block name { member = " + text.orElseThrow() + " }";
    var parsed = SourceReader.read(path, source.getBytes(StandardCharsets.UTF_8));
    if (!(parsed instanceof Outcome.Done<Parsed> done)) {
      return Optional.empty();
    }
    Parsed file = done.value();
    Member member = Shapes.members(file.blocks().getFirst().body()).getFirst();
    if (!accepts(type, choices, file, member, kinds, isDataFile)) {
      return Optional.empty();
    }
    return Optional.of(
        type == Kinds.Type.NUMBER ? Numbers.canonical(text.orElseThrow()) : text.orElseThrow());
  }

  /// Builds source for the JSON shape of a declared type.
  private static Optional<String> text(
      Kinds.Type type,
      List<Field> fields,
      JsonValue value,
      String path,
      Kinds kinds,
      java.util.function.Predicate<String> isDataFile) {
    return switch (type) {
      case INTEGER ->
          value instanceof JsonInteger integer
              ? Optional.of(Long.toString(integer.value()))
              : Optional.empty();
      case NUMBER ->
          value instanceof JsonString number
                  && number.value().matches("-?[0-9]+(?:\\.[0-9]+|/[0-9]+)?")
              ? Optional.of(number.value())
              : Optional.empty();
      case RESOURCE_ID, DATA_FILE ->
          value instanceof JsonString string
              ? Optional.of(quote(string.value()))
              : Optional.empty();
      case ELEMENT, SLOT, CHOICE, NAME -> word(value);
      case ELEMENTS -> array(value, PrintValues::word);
      case POSITIONS -> array(value, PrintValues::position);
      case INTEGERS -> array(value, PrintValues::integer);
      case PROPERTIES -> properties(value);
      case BOX -> box(value);
      case RECORDS -> array(value, item -> record(item, fields, path, kinds, isDataFile));
    };
  }

  /// Builds a word from a string, which is a word only when its characters are a `Name`.
  private static Optional<String> word(JsonValue value) {
    return value instanceof JsonString string && NAME.matcher(string.value()).matches()
        ? Optional.of(string.value())
        : Optional.empty();
  }

  /// Builds a position only when it has three integer coordinates.
  private static Optional<String> position(JsonValue value) {
    if (!(value instanceof JsonArray array) || array.elements().size() != 3) {
      return Optional.empty();
    }
    return array(value, PrintValues::integer);
  }

  /// Builds an integer from a JSON integer, and nothing from any other value.
  private static Optional<String> integer(JsonValue value) {
    return value instanceof JsonInteger integer
        ? Optional.of(Long.toString(integer.value()))
        : Optional.empty();
  }

  /// Builds block properties from a JSON object of strings, in the object's key order. An empty
  /// object is refused: a `properties` member with nothing in it is written by removing the member.
  /// A value is written bare, so it must be a word or a whole number without a sign or leading
  /// zero.
  private static Optional<String> properties(JsonValue value) {
    if (!(value instanceof JsonObject object) || object.members().isEmpty()) {
      return Optional.empty();
    }
    var parts = new java.util.ArrayList<String>();
    for (var property : object.members().entrySet()) {
      String name = property.getKey();
      if (!NAME.matcher(name).matches() || name.length() > MemberChecks.MAX_PROPERTY_TEXT) {
        return Optional.empty();
      }
      if (!(property.getValue() instanceof JsonString text)
          || text.value().length() > MemberChecks.MAX_PROPERTY_TEXT
          || !(NAME.matcher(text.value()).matches() || WHOLE.matcher(text.value()).matches())) {
        return Optional.empty();
      }
      parts.add(name + " = " + text.value());
    }
    return Optional.of("{ " + String.join(" ", parts) + " }");
  }

  /// Checks that a parsed properties value holds each name once with a word or whole number.
  private static boolean propertiesAccepted(Parsed file, Member member) {
    if (!(member.value() instanceof RecordValue record)
        || record.entries().stream().anyMatch(Syntax.Block.class::isInstance)) {
      return false;
    }
    var names = new java.util.TreeSet<String>();
    var findings = new java.util.ArrayList<org.assemblyengine.engine.core.Finding>();
    for (Member property : Shapes.members(record)) {
      if (!names.add(property.name().text())) {
        return false;
      }
      MemberChecks.propertyValue(file.source(), property, findings);
    }
    return findings.isEmpty();
  }

  /// Builds the two corners of a box.
  private static Optional<String> box(JsonValue value) {
    if (!(value instanceof JsonObject object)
        || !object.members().keySet().equals(java.util.Set.of("min", "max"))) {
      return Optional.empty();
    }
    Optional<String> min = position(java.util.Objects.requireNonNull(object.members().get("min")));
    Optional<String> max = position(java.util.Objects.requireNonNull(object.members().get("max")));
    return min.flatMap(low -> max.map(high -> "{ min = " + low + " max = " + high + " }"));
  }

  /// Builds the fields a record holds in declaration order after validating each. A field that is
  /// optional may be left out, and a value given for no field, or null, is refused.
  private static Optional<String> record(
      JsonValue value,
      List<Field> fields,
      String path,
      Kinds kinds,
      java.util.function.Predicate<String> isDataFile) {
    if (!(value instanceof JsonObject object)) {
      return Optional.empty();
    }
    var parts = new java.util.ArrayList<String>();
    for (Field field : fields) {
      JsonValue item = object.members().get(field.name());
      if (item == null && field.optional()) {
        continue;
      }
      if (item == null) {
        return Optional.empty();
      }
      Optional<String> text =
          spelling(field.type(), field.choices(), List.of(), item, path, kinds, isDataFile);
      if (text.isEmpty()) {
        return Optional.empty();
      }
      parts.add(field.name() + " = " + text.orElseThrow());
    }
    if (parts.size() != object.members().size()) {
      return Optional.empty();
    }
    return Optional.of("{ " + String.join(" ", parts) + " }");
  }

  /// Builds an array when every item has an accepted spelling.
  private static Optional<String> array(
      JsonValue value, java.util.function.Function<JsonValue, Optional<String>> itemText) {
    if (!(value instanceof JsonArray array)) {
      return Optional.empty();
    }
    var parts = new java.util.ArrayList<String>();
    for (JsonValue item : array.elements()) {
      Optional<String> text = itemText.apply(item);
      if (text.isEmpty()) {
        return Optional.empty();
      }
      parts.add(text.orElseThrow());
    }
    return Optional.of(parts.stream().collect(Collectors.joining(", ", "[", "]")));
  }

  private static String quote(String value) {
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  /// Reuses binding checks after syntax has accepted the constructed source.
  private static boolean accepts(
      Kinds.Type type,
      List<String> choices,
      Parsed file,
      Member member,
      Kinds kinds,
      java.util.function.Predicate<String> isDataFile) {
    var source = file.source();
    return switch (type) {
      case INTEGER -> MemberChecks.integer(source, member) instanceof Outcome.Done<?>;
      case NUMBER -> MemberChecks.number(source, member) instanceof Outcome.Done<?>;
      case RESOURCE_ID -> MemberChecks.resourceId(source, member) instanceof Outcome.Done<?>;
      case ELEMENT, SLOT ->
          MemberChecks.name(source, member, Site.MemberValue.ElementValue::new)
              instanceof Outcome.Done<?>;
      case NAME ->
          MemberChecks.name(source, member, Site.MemberValue.NameValue::new)
              instanceof Outcome.Done<?>;
      case DATA_FILE ->
          MemberChecks.dataFile(source, member, kinds, isDataFile) instanceof Outcome.Done<?>;
      case POSITIONS -> MemberChecks.positions(source, member) instanceof Outcome.Done<?>;
      case CHOICE -> MemberChecks.choice(source, member, choices) instanceof Outcome.Done<?>;
      case ELEMENTS -> MemberChecks.elements(source, member) instanceof Outcome.Done<?>;
      case INTEGERS -> MemberChecks.integers(source, member) instanceof Outcome.Done<?>;
      case PROPERTIES -> propertiesAccepted(file, member);
      case BOX ->
          member.value() instanceof RecordValue box
              && box.entries().stream().noneMatch(Syntax.Block.class::isInstance)
              && Shapes.members(box).size() == 2
              && Shapes.box(box).isPresent();
      case RECORDS -> Shapes.records(member.value()).isPresent();
    };
  }

  /// Checks a parsed value against a captured declaration, including every record field.
  static boolean accepts(
      Declared declaration,
      Parsed file,
      Member member,
      Kinds kinds,
      java.util.function.Predicate<String> isDataFile) {
    if (declaration.type() != Kinds.Type.RECORDS) {
      return accepts(declaration.type(), declaration.choices(), file, member, kinds, isDataFile);
    }
    var records = Shapes.records(member.value());
    if (records.isEmpty()) return false;
    for (RecordValue record : records.orElseThrow()) {
      if (record.entries().stream().anyMatch(Syntax.Block.class::isInstance)) return false;
      List<Member> members = Shapes.members(record);
      int present = 0;
      for (Field field : declaration.fields()) {
        List<Member> matching =
            members.stream()
                .filter(candidate -> candidate.name().text().equals(field.name()))
                .toList();
        if (matching.isEmpty() && field.optional()) continue;
        if (matching.size() != 1
            || !accepts(
                field.type(), field.choices(), file, matching.getFirst(), kinds, isDataFile))
          return false;
        present++;
      }
      if (members.size() != present) return false;
    }
    return true;
  }
}

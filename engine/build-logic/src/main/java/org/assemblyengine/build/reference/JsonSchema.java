package org.assemblyengine.build.reference;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.IntStream;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.reference.ReferenceJson.Json;
import org.assemblyengine.build.reference.ReferenceJson.JsonArray;
import org.assemblyengine.build.reference.ReferenceJson.JsonObject;
import org.assemblyengine.build.reference.ReferenceJson.Literal;
import org.assemblyengine.build.reference.ReferenceJson.Member;
import org.assemblyengine.build.reference.ReferenceJson.Numeral;
import org.assemblyengine.build.reference.ReferenceJson.Text;

/// Validates JSON, as `ReferenceJson.parse` reads it, against a JSON Schema 2020-12 document that
/// keeps to the keywords listed in `KEYWORDS`. A schema that uses any other keyword is refused as a
/// whole, because a validator that skipped a keyword it does not know would pass instances the
/// schema rejects.
final class JsonSchema {
  private static final Set<String> KEYWORDS =
      Set.of(
          "$schema",
          "$defs",
          "title",
          "description",
          "$ref",
          "type",
          "enum",
          "const",
          "properties",
          "required",
          "additionalProperties",
          "propertyNames",
          "items",
          "minItems",
          "uniqueItems",
          "minLength",
          "pattern");
  private static final Set<String> TYPES =
      Set.of("object", "array", "string", "number", "integer", "boolean", "null");
  private static final String DEFS = "#/$defs/";
  private static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";

  private final Json root;

  private JsonSchema(Json root) {
    this.root = root;
  }

  /// A schema whose keywords are all supported and well formed, or the problems that stop it being
  /// one.
  static JsonSchema of(Json schema) {
    var problems = new ArrayList<String>();
    checkSchema(schema, schema, "#", problems);

    if (!problems.isEmpty()) {
      throw new IllegalArgumentException(String.join("; ", problems));
    }
    return new JsonSchema(schema);
  }

  /// Every way an instance breaks the schema, each as a line and a message.
  List<Finding> validate(String path, Json instance) {
    var findings = new ArrayList<Finding>();
    validate(root, instance, "", path, findings);
    return List.copyOf(findings);
  }

  private static void checkSchema(Json schema, Json root, String where, List<String> problems) {
    if (isBoolean(schema)) {
      return;
    }
    if (!(schema instanceof JsonObject object)) {
      problems.add(where + " is not a schema");
      return;
    }

    for (var keyword : members(object).entrySet()) {
      String name = keyword.getKey();
      Json value = keyword.getValue();
      String at = where + "/" + name;
      if (!KEYWORDS.contains(name)) {
        problems.add(at + ": the keyword " + name + " is not supported");
        continue;
      }

      switch (name) {
        case "$defs", "properties" -> {
          if (value instanceof JsonObject children) {
            members(children)
                .forEach((child, sub) -> checkSchema(sub, root, at + "/" + child, problems));
          } else {
            problems.add(at + " must be an object");
          }
        }
        case "additionalProperties", "propertyNames", "items" ->
            checkSchema(value, root, at, problems);
        case "$ref" -> {
          if (!(value instanceof Text(String ref, int _)) || resolve(root, ref) == null) {
            problems.add(at + " must name a schema under " + DEFS);
          }
        }
        case "type" -> {
          if (!(value instanceof Text(String type, int _) && TYPES.contains(type))) {
            problems.add(at + " must be one JSON Schema type");
          }
        }
        case "enum", "required" -> {
          if (!(value instanceof JsonArray(List<Json> items, int _)) || items.isEmpty()) {
            problems.add(at + " must be a non-empty array");
          } else if (name.equals("required") && !items.stream().allMatch(Text.class::isInstance)) {
            problems.add(at + " must list strings");
          }
        }
        case "minItems", "minLength" -> {
          if (!(value instanceof Numeral number && integer(number).signum() >= 0)) {
            problems.add(at + " must be a non-negative integer");
          }
        }
        case "$schema" -> {
          if (!(value instanceof Text(String dialect, int _) && dialect.equals(DIALECT))) {
            problems.add(at + " must be " + DIALECT);
          }
        }
        case "uniqueItems" -> {
          if (!isBoolean(value)) {
            problems.add(at + " must be a boolean");
          }
        }
        case "pattern" -> {
          try {
            if (value instanceof Text(String pattern, int _)) {
              Pattern.compile(pattern);
            } else {
              problems.add(at + " must be a string");
            }
          } catch (PatternSyntaxException e) {
            problems.add(at + " is not a regular expression: " + e.getDescription());
          }
        }
        default -> {}
      }
    }
  }

  private void validate(
      Json schema, Json instance, String pointer, String path, List<Finding> findings) {
    String at = pointer.isEmpty() ? "the document" : pointer;
    if (schema instanceof Literal(String allowed, int _)) {
      if (allowed.equals("false")) {
        findings.add(new Finding(path, instance.line(), at + " is not allowed"));
      }
      return;
    }

    var members = members((JsonObject) schema);
    if (members.get("$ref") instanceof Text(String ref, int _)) {
      validate(resolve(root, ref), instance, pointer, path, findings);
    }

    if (members.get("type") instanceof Text(String type, int _) && !hasType(instance, type)) {
      findings.add(
          new Finding(
              path, instance.line(), at + " must be of type " + type + ", not " + type(instance)));
      return;
    }

    if (members.get("enum") instanceof JsonArray(List<Json> options, int _)
        && options.stream().noneMatch(o -> same(o, instance))) {
      findings.add(
          new Finding(
              path,
              instance.line(),
              at + " must be one of " + options.stream().map(JsonSchema::show).toList()));
    }
    if (members.containsKey("const") && !same(members.get("const"), instance)) {
      findings.add(
          new Finding(path, instance.line(), at + " must be " + show(members.get("const"))));
    }

    switch (instance) {
      case JsonObject object -> validateObject(members, object, pointer, path, findings);
      case JsonArray array -> validateArray(members, array, pointer, path, findings);
      case Text(String value, int line) -> {
        if (members.get("minLength") instanceof Numeral min
            && value.codePointCount(0, value.length()) < integer(min).intValue()) {
          findings.add(
              new Finding(
                  path, line, at + " must be at least " + integer(min) + " characters long"));
        }
        if (members.get("pattern") instanceof Text(String pattern, int _)
            && !Pattern.compile(pattern).matcher(value).find()) {
          findings.add(new Finding(path, line, at + " must match " + pattern));
        }
      }
      case Numeral _, Literal _ -> {}
    }
  }

  private void validateObject(
      Map<String, Json> schema,
      JsonObject object,
      String pointer,
      String path,
      List<Finding> findings) {
    String at = pointer.isEmpty() ? "the document" : pointer;
    Map<String, Json> members = members(object);
    if (schema.get("required") instanceof JsonArray(List<Json> required, int _)) {
      for (Json name : required) {
        String key = ((Text) name).chars();
        if (!members.containsKey(key)) {
          findings.add(new Finding(path, object.line(), at + " is missing " + key));
        }
      }
    }

    Map<String, Json> properties =
        schema.get("properties") instanceof JsonObject p ? members(p) : Map.of();
    for (var member : members.entrySet()) {
      String child = pointer + "/" + member.getKey();
      if (schema.containsKey("propertyNames")) {
        validate(
            schema.get("propertyNames"),
            new Text(member.getKey(), member.getValue().line()),
            "the key " + child,
            path,
            findings);
      }
      if (properties.containsKey(member.getKey())) {
        validate(properties.get(member.getKey()), member.getValue(), child, path, findings);
      } else if (schema.containsKey("additionalProperties")) {
        validate(schema.get("additionalProperties"), member.getValue(), child, path, findings);
      }
    }
  }

  private void validateArray(
      Map<String, Json> schema,
      JsonArray array,
      String pointer,
      String path,
      List<Finding> findings) {
    String at = pointer.isEmpty() ? "the document" : pointer;
    List<Json> items = array.elements();
    if (schema.get("minItems") instanceof Numeral min && items.size() < integer(min).intValue()) {
      findings.add(
          new Finding(path, array.line(), at + " must have at least " + integer(min) + " items"));
    }

    if (schema.get("uniqueItems") instanceof Literal(String unique, int _)
        && unique.equals("true")) {
      for (int i = 0; i < items.size(); i++) {
        for (int j = 0; j < i; j++) {
          if (same(items.get(i), items.get(j))) {
            findings.add(
                new Finding(path, items.get(i).line(), at + "/" + i + " repeats item " + j));
          }
        }
      }
    }

    if (schema.containsKey("items")) {
      for (int i = 0; i < items.size(); i++) {
        validate(schema.get("items"), items.get(i), pointer + "/" + i, path, findings);
      }
    }
  }

  // An object's members by key, in the order written. The reader refuses a key given twice.
  private static Map<String, Json> members(JsonObject object) {
    var members = new LinkedHashMap<String, Json>();
    for (Member member : object.members()) {
      members.put(member.key(), member.value());
    }
    return members;
  }

  // The JSON Schema type of a value. The reader refuses every number that is not an integer.
  private static String type(Json value) {
    return switch (value) {
      case JsonObject _ -> "object";
      case JsonArray _ -> "array";
      case Text _ -> "string";
      case Numeral _ -> "integer";
      case Literal(String word, int _) -> word.equals("null") ? "null" : "boolean";
    };
  }

  private static boolean isBoolean(Json value) {
    return type(value).equals("boolean");
  }

  private static BigInteger integer(Numeral number) {
    return new BigInteger(number.lexeme());
  }

  private static boolean hasType(Json instance, String type) {
    return type(instance).equals(type)
        || (type.equals("number") && type(instance).equals("integer"));
  }

  private static Json resolve(Json root, String ref) {
    if (!ref.startsWith(DEFS) || !(root instanceof JsonObject object)) {
      return null;
    }

    if (!(members(object).get("$defs") instanceof JsonObject defs)) {
      return null;
    }

    return members(defs).get(ref.substring(DEFS.length()));
  }

  // JSON equality: numbers by value, objects regardless of member order, ignoring where each
  // value was written.
  private static boolean same(Json a, Json b) {
    return switch (a) {
      case JsonObject object ->
          b instanceof JsonObject other && same(members(object), members(other));
      case JsonArray(List<Json> items, int _) ->
          b instanceof JsonArray(List<Json> other, int _)
              && items.size() == other.size()
              && IntStream.range(0, items.size()).allMatch(i -> same(items.get(i), other.get(i)));
      case Text(String value, int _) ->
          b instanceof Text(String other, int _) && value.equals(other);
      case Numeral number -> b instanceof Numeral other && integer(number).equals(integer(other));
      case Literal(String word, int _) ->
          b instanceof Literal(String other, int _) && word.equals(other);
    };
  }

  private static boolean same(Map<String, Json> members, Map<String, Json> other) {
    return members.keySet().equals(other.keySet())
        && members.keySet().stream().allMatch(k -> same(members.get(k), other.get(k)));
  }

  private static String show(Json value) {
    return switch (value) {
      case Text(String s, int _) -> "\"" + s + "\"";
      case Numeral number -> integer(number).toString();
      case Literal(String word, int _) -> word;
      case JsonObject _ -> "an object";
      case JsonArray _ -> "an array";
    };
  }
}

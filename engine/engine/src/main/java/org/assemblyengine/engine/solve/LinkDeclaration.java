package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.extension.api.Name;

/// The declaration needed to read one written value independently of the component that gave it.
/// Only a reference uses a fallback. The other requested members are observed as written.
record LinkDeclaration(
    String name,
    String type,
    boolean optional,
    List<String> choices,
    Optional<JsonObject> socket,
    List<LinkDeclaration> fields,
    JsonValue localNames,
    JsonValue fallback) {
  private static final Set<String> SCALARS =
      Set.of("INTEGER", "NUMBER", "RESOURCE_ID", "BOX", "ELEMENT", "CHOICE", "NAME");
  private static final Set<String> MEMBERS =
      Set.of("POSITIONS", "INTEGERS", "ELEMENTS", "RECORDS", "SLOT");

  LinkDeclaration {
    choices = socket.isPresent() ? List.of() : List.copyOf(choices);
    fields = List.copyOf(fields);
  }

  /// Include the reference's default even if the solver requests no other members.
  static LinkDeclaration member(EditorResult.Kind kind, String name, String referenceName) {
    boolean reference = name.equals(referenceName);
    String type = kind.members().get(name);
    if (type == null || !(SCALARS.contains(type) || MEMBERS.contains(type))) {
      throw new IllegalArgumentException(
          kind.component() + " " + kind.name() + " has no readable design member " + name);
    }
    if (reference && !type.equals("ELEMENT") && !type.equals("ELEMENTS")) {
      throw new IllegalArgumentException(name + " does not name elements");
    }
    var fallback = reference ? kind.namedDefault(name) : Optional.<String>empty();
    return new LinkDeclaration(
        name,
        type,
        kind.optional().contains(name),
        kind.choices().getOrDefault(name, List.of()),
        SocketFacts.from(kind.presentation().member(name).facts()).map(SavedChoice::identity),
        kind.fields().getOrDefault(name, List.of()).stream().map(LinkDeclaration::field).toList(),
        Optional.ofNullable(kind.names().get(name))
            .<JsonValue>map(LinkDeclaration::local)
            .orElse(JsonNull.NULL),
        fallback.<JsonValue>map(JsonString::new).orElse(JsonNull.NULL));
  }

  /// Fields are read only as written, including absent optional fields.
  private static LinkDeclaration field(EditorResult.Field field) {
    return new LinkDeclaration(
        field.name(),
        field.type(),
        field.optional(),
        field.choices(),
        field.socket().map(SavedChoice::identity),
        List.of(),
        field.names().<JsonValue>map(LinkDeclaration::local).orElse(JsonNull.NULL),
        JsonNull.NULL);
  }

  private static JsonArray local(EditorResult.LocalNames names) {
    return new JsonArray(
        List.of(new JsonString(names.scope()), new JsonString(names.use().name())));
  }

  /// The order of choices and record fields belongs to the declaration.
  JsonArray wire() {
    return new JsonArray(
        List.of(
            new JsonString(name),
            new JsonString(type),
            optional ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            socket.<JsonValue>map(identity -> identity).orElseGet(() -> SolveInputs.encodeKinds(choices)),
            new JsonArray(fields.stream().<JsonValue>map(LinkDeclaration::wire).toList()),
            localNames,
            fallback));
  }

  /// A record field is scalar, so reading its declaration never descends into more fields.
  enum Location {
    MEMBER,
    FIELD
  }

  /// A field cannot introduce another list or a fallback.
  static LinkDeclaration read(JsonValue value, Location location) {
    boolean field = location == Location.FIELD;
    var items = exact(value, 7);
    String name = word(items.get(0));
    String type = text(items.get(1));
    if (!SCALARS.contains(type) && (field || !MEMBERS.contains(type))) throw SolveInputs.invalid();
    boolean optional = (JsonBoolean) items.get(2) == JsonBoolean.TRUE;
    var socket = SavedChoice.source(type, items.get(3));
    var choices = socket.isPresent() ? List.<String>of() : words(items.get(3));
    if (socket.isEmpty() && (type.equals("CHOICE") == choices.isEmpty()
        || Set.copyOf(choices).size() != choices.size()))
      throw SolveInputs.invalid();
    var fields = fields(type, items.get(4));
    var local = items.get(5);
    validateLocal(type, local);
    var fallback = items.get(6);
    if (fallback != JsonNull.NULL) {
      if (!type.equals("ELEMENT") || field || !optional) throw SolveInputs.invalid();
      word(fallback);
    }
    return new LinkDeclaration(name, type, optional, choices, socket, fields, local, fallback);
  }

  /// Only a local NAME carries a scope and use.
  private static void validateLocal(String type, JsonValue local) {
    if (type.equals("NAME")) {
      var pair = exact(local, 2);
      word(pair.getFirst());
      EditorResult.NameUse.valueOf(text(pair.getLast()));
    } else if (local != JsonNull.NULL) {
      throw SolveInputs.invalid();
    }
  }

  /// A record has one or more distinct fields in declaration order.
  private static List<LinkDeclaration> fields(String type, JsonValue value) {
    var entries = array(value);
    if (type.equals("RECORDS") == entries.isEmpty()) throw SolveInputs.invalid();
    var fields = new ArrayList<LinkDeclaration>();
    var names = new LinkedHashSet<String>();
    for (var entry : entries) {
      var field = read(entry, Location.FIELD);
      if (!names.add(field.name())) throw SolveInputs.invalid();
      fields.add(field);
    }
    return List.copyOf(fields);
  }

  /// Checks an observed value against the recorded declaration, including omissions.
  void validate(JsonValue value) {
    if (value == JsonNull.NULL) {
      if (!optional) throw SolveInputs.invalid();
      return;
    }
    switch (type) {
      case "INTEGER" -> integer(value);
      case "INTEGERS" -> array(value).forEach(LinkDeclaration::integer);
      case "ELEMENT", "NAME", "SLOT" -> word(value);
      case "ELEMENTS" -> words(value);
      case "CHOICE" -> {
        String selected = word(value);
        if (socket.isEmpty() && !choices.contains(selected)) throw SolveInputs.invalid();
      }
      case "RESOURCE_ID" -> {
        if (!ResourceLocation.isValid(text(value))) throw SolveInputs.invalid();
      }
      case "NUMBER" -> validateNumber(text(value));
      case "POSITIONS" -> array(value).forEach(LinkDeclaration::position);
      case "BOX" -> box(value);
      case "RECORDS" -> array(value).forEach(this::validateRecord);
      default -> throw SolveInputs.invalid();
    }
  }

  /// Reject malformed or out-of-range numbers before comparing them with the design.
  private static void validateNumber(String spelling) {
    if (!Parser.numberSpelling(spelling)
        || !Numbers.canonical(spelling).equals(spelling)
        || Numbers.reduced(spelling).filter(Numbers.Reduced::fits).isEmpty()) {
      throw SolveInputs.invalid();
    }
  }

  /// The count excludes absent optional fields and catches extra keys and explicit nulls.
  private void validateRecord(JsonValue value) {
    Map<String, JsonValue> record = ((JsonObject) value).members();
    int present = 0;
    for (var field : fields) {
      var written = record.getOrDefault(field.name(), JsonNull.NULL);
      field.validate(written);
      if (written != JsonNull.NULL) present++;
    }
    if (record.size() != present) throw SolveInputs.invalid();
  }

  /// A box has just its two ordered corners.
  private static void box(JsonValue value) {
    var corners = ((JsonObject) value).members();
    if (!corners.keySet().equals(Set.of("min", "max"))) throw SolveInputs.invalid();
    var min = position(Objects.requireNonNull(corners.get("min")));
    var max = position(Objects.requireNonNull(corners.get("max")));
    for (int axis = 0; axis < min.size(); axis++) {
      if (integer(min.get(axis)) > integer(max.get(axis))) throw SolveInputs.invalid();
    }
  }

  private static List<JsonValue> position(JsonValue value) {
    var axes = exact(value, 3);
    axes.forEach(LinkDeclaration::integer);
    return axes;
  }

  static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  static String word(JsonValue value) {
    return new Name(text(value)).text();
  }

  static String text(JsonValue value) {
    return ((JsonString) value).value();
  }

  static List<String> words(JsonValue value) {
    return array(value).stream().map(LinkDeclaration::word).toList();
  }

  static List<JsonValue> exact(JsonValue value, int size) {
    var items = array(value);
    if (items.size() != size) throw SolveInputs.invalid();
    return items;
  }

  static List<JsonValue> array(JsonValue value) {
    return ((JsonArray) value).elements();
  }
}

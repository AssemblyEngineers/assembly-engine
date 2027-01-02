package org.assemblyengine.engine.plan;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Rational;

/// Captures a kind's presentation independently of the declarations used by binding and lowering.
public final class EditorPresentation {
  private EditorPresentation() {}

  /// A socket is part of the declaration even when its author supplies no display facts.
  static EditorResult.Presentation withSockets(
      Map<String, Kinds.Declared> declared, EditorResult.Presentation presentation) {
    var members = new LinkedHashMap<>(presentation.members());
    declared.forEach((name, member) -> {
      var original = presentation.member(name);
      var fields = new LinkedHashMap<>(original.fields());
      for (var field : member.fields()) {
        field.socket().ifPresent(socket -> fields.put(field.name(),
            socketFacts(original.field(field.name()).facts(), socket)));
      }
      var facts = member.socket().map(socket -> socketFacts(original.facts(), socket))
          .orElse(original.facts());
      if (!facts.members().isEmpty() || !fields.isEmpty()) {
        members.put(name, new EditorResult.MemberPresentation(facts, fields));
      }
    });
    return new EditorResult.Presentation(members, presentation.groups());
  }

  private static JsonObject socketFacts(JsonObject facts, SocketFacts socket) {
    var result = new LinkedHashMap<>(facts.members());
    result.put("socket", socket.wire());
    if (result.get("choices") instanceof JsonArray(var rows)) {
      var byWord = new LinkedHashMap<String, JsonValue>();
      rows.forEach(row -> byWord.put(((JsonString) ((JsonObject) row).members().get("word")).value(), row));
      result.put("choices", new JsonArray(socket.words().stream()
          .filter(byWord::containsKey).map(byWord::get).toList()));
    }
    return new JsonObject(result);
  }

  /// Projects the registered member and field facts in wire value form.
  static EditorResult.Presentation of(Registration registration) {
    return of(registration.presentation(), registration.isPartKind() ? Kind.PART : Kind.OTHER);
  }

  /// Projects a settings declaration using the same fact encodings as a kind.
  public static EditorResult.Presentation settings(MemberPresentation.Kind presentation) {
    return of(presentation, Kind.OTHER);
  }

  /// Whether to supply the kernel's facts for part members.
  private enum Kind {
    PART,
    OTHER
  }

  /// Captures immutable wire-form facts independently of component code.
  private static EditorResult.Presentation of(MemberPresentation.Kind presentation, Kind kind) {
    var members = new LinkedHashMap<String, EditorResult.MemberPresentation>();
    for (var declaration : presentation.members()) {
      JsonObject facts = facts(declaration);
      var fields = new LinkedHashMap<String, JsonObject>();
      for (var field : declaration.fields()) {
        JsonObject fieldFacts = facts(field);
        if (!fieldFacts.members().isEmpty()) fields.put(field.member().name().text(), fieldFacts);
      }
      if (!facts.members().isEmpty() || !fields.isEmpty()) {
        members.put(
            declaration.member().name().text(), new EditorResult.MemberPresentation(facts, fields));
      }
    }
    if (kind == Kind.PART) {
      members.put(
          "on",
          EditorResult.MemberPresentation.plain(
              "Host element", "Element whose sweep carries this part."));
      members.put(
          "slot",
          EditorResult.MemberPresentation.plain(
              "Slot", "Slot on the host sweep where this part is placed."));
    }

    List<JsonValue> groups =
        presentation.groups().stream()
            .<JsonValue>map(group ->
                new JsonObject(
                    Map.of(
                        "id",
                        new JsonString(group.id().text()),
                        "label",
                        new JsonString(group.label()))))
            .toList();
    return members.isEmpty() && groups.isEmpty()
        ? EditorResult.Presentation.EMPTY
        : new EditorResult.Presentation(members, groups);
  }

  /// Emits only declared facts, ordering choice rows by the underlying choice words.
  private static JsonObject facts(MemberPresentation.Declaration declaration) {
    MemberPresentation facts = declaration.facts();
    var result = new LinkedHashMap<String, JsonValue>();
    facts.label().ifPresent(text -> result.put("label", new JsonString(text)));
    facts.singular().ifPresent(text -> result.put("singular", new JsonString(text)));
    facts.description().ifPresent(text -> result.put("description", new JsonString(text)));
    facts.unit().ifPresent(text -> result.put("unit", new JsonString(text)));
    facts
        .coordinate()
        .ifPresent(axis ->
            result.put(
                "coordinate",
                new JsonString(
                    switch (axis) {
                      case Y -> "y";
                    })));
    facts.inherits().ifPresent(name -> result.put("inherits", new JsonString(name.text())));

    facts.defaultValue().ifPresent(value -> result.put("default", scalar(value)));
    facts.group().ifPresent(id -> result.put("group", new JsonString(id.text())));
    facts.minimum().ifPresent(value -> result.put("minimum", scalar(value)));
    facts.maximum().ifPresent(value -> result.put("maximum", scalar(value)));
    if (!facts.choices().isEmpty())
      result.put("choices", choices(declaration.member(), facts.choices()));

    facts.appliesWhen().ifPresent(value -> result.put("appliesWhen", condition(value)));
    facts.closedWhen().ifPresent(value -> result.put("closedWhen", condition(value)));
    if (facts.footprint()) result.put("footprint", JsonBoolean.TRUE);

    return new JsonObject(result);
  }

  /// Emits a controller name with its matching design words in author order.
  private static JsonObject condition(MemberPresentation.Condition condition) {
    var member = new JsonString(condition.member().text());
    var words = new JsonArray(condition.words().stream().<JsonValue>map(JsonString::new).toList());
    return new JsonObject(Map.of("member", member, "words", words));
  }

  /// Looks up descriptions in order without changing the words or their indices.
  private static JsonArray choices(Member member, List<MemberPresentation.Choice> facts) {
    if (member.choiceSocket().isPresent()) {
      return new JsonArray(facts.stream().map(EditorPresentation::choice).toList());
    }
    var byWord = new LinkedHashMap<String, MemberPresentation.Choice>();
    facts.forEach(choice -> byWord.put(choice.word(), choice));
    return new JsonArray(
        member.choices().stream()
            .filter(byWord::containsKey)
            .map(word -> choice(Objects.requireNonNull(byWord.get(word))))
            .toList());
  }

  /// Writes a choice's design word and only the display text its author supplied.
  private static JsonValue choice(MemberPresentation.Choice choice) {
    var row = new LinkedHashMap<String, JsonValue>();
    row.put("word", new JsonString(choice.word()));
    choice.label().ifPresent(text -> row.put("label", new JsonString(text)));
    choice.description().ifPresent(text -> row.put("description", new JsonString(text)));
    return new JsonObject(row);
  }

  /// Writes an integer, a choice word, an element name, a library file or an exact rational
  /// spelling.
  private static JsonValue scalar(MemberPresentation.Scalar scalar) {
    return switch (scalar) {
      case MemberPresentation.IntegerValue(long value) -> new JsonInteger(value);
      case MemberPresentation.ChoiceValue(String word) -> new JsonString(word);
      case MemberPresentation.ElementValue(var name) -> new JsonString(name.text());
      case MemberPresentation.DataFileValue(String file) -> new JsonString(file);
      case MemberPresentation.NumberValue(Rational value) ->
          new JsonString(
              value.denominator() == 1
                  ? Long.toString(value.numerator())
                  : value.numerator() + "/" + value.denominator());
    };
  }
}

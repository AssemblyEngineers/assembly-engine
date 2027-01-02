package org.assemblyengine.engine.solve;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.solve.InheritanceObservations.Answer;
import org.assemblyengine.engine.solve.InheritanceObservations.Field;
import org.assemblyengine.engine.solve.InheritanceObservations.Slot;
import org.assemblyengine.engine.solve.InheritanceObservations.Source;
import org.assemblyengine.extension.api.Member;

/// Replays a member's choice of setting from the current design, without running an extension.
final class InheritedSettings {
  private static final Set<String> SCALARS = Set.of("INTEGER", "NUMBER", "CHOICE");
  private final EditorResult.SolvedBinding binding;
  private final Map<String, EditorResult.Element> elements = new LinkedHashMap<>();

  /// Index only views that the worker could have used. An element can be named more than once.
  InheritedSettings(EditorResult.SolvedBinding binding, List<EditorResult.Element> scope) {
    this.binding = binding;
    scope.forEach(element -> elements.put(element.name(), element));
  }

  /// A legacy file cannot prove the source of an omitted member with a current binding. An
  /// unobserved omission needs an empty list in the new format to avoid repeated migration.
  static boolean eligible(EditorResult.Metadata metadata, List<EditorResult.Element> scope) {
    return scope.stream()
        .anyMatch(
            element -> kind(metadata, element).filter(kind -> eligible(kind, element)).isPresent());
  }

  /// A missing or empty records list has no field occurrence to inherit a setting.
  private static boolean eligible(EditorResult.Kind kind, EditorResult.Element element) {
    for (var entry : kind.presentation().members().entrySet()) {
      String name = entry.getKey();
      var facts = entry.getValue();
      var written = element.members().get(name);
      if (written == null
          && kind.optional().contains(name)
          && SCALARS.contains(kind.members().get(name))
          && facts.facts().members().containsKey("inherits")) return true;
      if (written != null
          && written.value() instanceof JsonArray(var records)
          && "RECORDS".equals(kind.members().get(name))
          && eligibleField(kind, name, facts, records)) return true;
    }
    return false;
  }

  /// One omitted instance is enough, even if other records write the field.
  private static boolean eligibleField(
      EditorResult.Kind kind,
      String member,
      EditorResult.MemberPresentation facts,
      List<JsonValue> records) {
    for (var field : kind.fields().getOrDefault(member, List.of())) {
      var declaration = facts.fields().get(field.name());
      if (field.optional()
          && SCALARS.contains(field.type())
          && declaration != null
          && declaration.members().containsKey("inherits")
          && records.stream()
              .anyMatch(value ->
                  value instanceof JsonObject(var written) && !written.containsKey(field.name()))) {
        return true;
      }
    }
    return false;
  }

  /// Revisit the exact address. A missing declaration, a written replacement and a lost view all
  /// differ from an omitted member that currently inherits nothing.
  boolean matches(Slot slot, Answer saved) {
    var element = elements.get(slot.element());
    if (element == null) return false;
    return kind(binding.metadata(), element)
        .flatMap(kind -> omitted(kind, element, slot))
        .filter(scalar -> scalar.type().equals(saved.type().name()))
        .flatMap(scalar -> answer(element.component(), scalar))
        .filter(saved::equals)
        .isPresent();
  }

  /// Kinds with the same local name can belong to different components.
  private static Optional<EditorResult.Kind> kind(
      EditorResult.Metadata metadata, EditorResult.Element element) {
    return metadata.kinds().stream()
        .filter(kind ->
            kind.component().equals(element.component()) && kind.name().equals(element.kind()))
        .findFirst();
  }

  /// The declaration exposed to the solver at one omitted scalar slot.
  private record Scalar(String type, List<String> choices, JsonObject facts) {}

  /// The current member, or the declared field of a record at the saved index.
  private static Optional<Scalar> omitted(
      EditorResult.Kind kind, EditorResult.Element element, Slot slot) {
    String name = slot.member();
    var facts = kind.presentation().member(name);
    var written = element.members().get(name);
    String type = kind.members().get(name);
    if (slot.field().isEmpty()) {
      if (written != null || type == null || !kind.optional().contains(name))
        return Optional.empty();
      return Optional.of(
          new Scalar(type, kind.choices().getOrDefault(name, List.of()), facts.facts()));
    }
    if (!"RECORDS".equals(type)
        || written == null
        || !(written.value() instanceof JsonArray(var records))) return Optional.empty();
    return omittedField(kind, name, facts, records, slot.field().orElseThrow());
  }

  /// An omission at a different index cannot supply a saved lookup.
  private static Optional<Scalar> omittedField(
      EditorResult.Kind kind,
      String name,
      EditorResult.MemberPresentation presentation,
      List<JsonValue> records,
      Field address) {
    if (address.index() >= records.size()
        || !(records.get(address.index()) instanceof JsonObject(var fields))
        || fields.containsKey(address.name())) return Optional.empty();
    var facts =
        presentation
            .fields()
            .getOrDefault(address.name(), EditorResult.MemberPresentation.EMPTY.facts());
    return kind.fields().getOrDefault(name, List.of()).stream()
        .filter(field -> field.optional() && field.name().equals(address.name()))
        .map(field -> new Scalar(field.type(), field.choices(), facts))
        .findFirst();
  }

  /// A missing binding has no source. A dangling or incompatible binding cannot prove a read.
  private Optional<Answer> answer(String component, Scalar scalar) {
    var type = Member.Type.valueOf(scalar.type());
    var inherited = scalar.facts().members().get("inherits");
    if (inherited == null) return Optional.of(new Answer(type, Optional.empty(), JsonNull.NULL));
    if (!(inherited instanceof JsonString(String name))) return Optional.empty();
    return binding.metadata().groups().stream()
        .filter(group ->
            group.component().equals(component) && scalar.type().equals(group.members().get(name)))
        .findFirst()
        .map(group ->
            new Answer(
                type,
                Optional.of(new Source(component, group.name(), name)),
                effective(scalar, value(group, name))));
  }

  /// A group that the site does not use sees no written setting, even if another component has a
  /// group of the same name. An omitted setting can still have a registered default.
  private JsonValue value(EditorResult.Group group, String name) {
    if (binding.uses().contains(group.component())) {
      for (var block : binding.settings()) {
        if (block.group().equals(group.name()) && block.component().equals(group.component())) {
          var written = block.members().get(name);
          if (written != null) return written.value();
        }
      }
    }
    return group
        .presentation()
        .member(name)
        .facts()
        .members()
        .getOrDefault("default", JsonNull.NULL);
  }

  /// A choice is read in the inheriting member's order. The captured setting holds its word.
  private static JsonValue effective(Scalar scalar, JsonValue value) {
    if (value == JsonNull.NULL) return value;
    return switch (scalar.type()) {
      case "INTEGER" -> value;
      case "CHOICE" -> SavedChoice.observed(scalar.choices(), scalar.facts(), ((JsonString) value).value());
      case "NUMBER" -> {
        var reduced = Numbers.reduced(((JsonString) value).value()).orElseThrow();
        yield new JsonArray(
            List.of(
                new JsonInteger(reduced.numerator().longValueExact()),
                new JsonInteger(reduced.denominator().longValueExact())));
      }
      default -> throw SolveInputs.invalid();
    };
  }
}

package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.LinkQuestion.Answer;

/// A forward projection has one reference on its subject and a separate declaration for each
/// requested member on the related kind. Even an empty answer retains the reference's source.
final class Outgoing {
  private Outgoing() {}

  /// Resolve the subject's reference once, then follow each name in its original position.
  static Answer answer(
      LinkQuestion question,
      EditorResult.SolvedBinding binding,
      EditorResult.Element subject,
      EditorResult.Kind related) {
    var own =
        binding.metadata().kinds().stream()
            .filter(
                k -> k.component().equals(subject.component()) && k.name().equals(subject.kind()))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("missing kind " + subject.kind()));
    var reference = question.reference();
    var fields = new ArrayList<LinkDeclaration>();
    fields.add(LinkDeclaration.member(own, reference, reference));
    for (var member : question.members()) {
      fields.add(LinkDeclaration.member(related, member, ""));
    }
    var effective = own.named(subject, reference).orElse(JsonNull.NULL);
    boolean defaulted = !subject.members().containsKey(reference);
    String origin = effective == JsonNull.NULL ? "absent" : defaulted ? "default" : "written";
    var source = new JsonArray(List.of(new JsonString(origin), effective));
    var names = names(effective);
    var matches = new LinkedHashMap<String, EditorResult.Element>();
    for (var element : binding.elements()) {
      if (element.component().equals(related.component())
          && element.kind().equals(related.name())) {
        matches.put(element.name(), element);
      }
    }
    var rows = new ArrayList<DesignLinks.Row>();
    for (var name : names) {
      var match = matches.get(name);
      if (match == null) {
        throw new IllegalArgumentException(
            name + " is not a " + related.component() + " " + related.name());
      }
      rows.add(new DesignLinks.Row(name, defaulted, effective, question.written(match)));
    }
    return new Answer(question, fields, rows, source);
  }

  private static List<String> names(JsonValue effective) {
    if (effective == JsonNull.NULL) return List.of();
    if (effective instanceof JsonArray) return LinkDeclaration.words(effective);
    return List.of(LinkDeclaration.word(effective));
  }

  /// The reference supplies the row names, so a saved projection cannot substitute another name or
  /// silently drop a duplicate. Repeated names must also carry the same written values.
  static Answer read(LinkQuestion question, JsonValue declarations, JsonValue answer) {
    var entries = LinkDeclaration.exact(declarations, question.members().size() + 1);
    var fields =
        entries.stream()
            .map(entry -> LinkDeclaration.read(entry, LinkDeclaration.Location.MEMBER))
            .toList();
    var reference = fields.getFirst();
    if (!reference.name().equals(question.reference())
        || !(reference.type().equals("ELEMENT") || reference.type().equals("ELEMENTS"))) {
      throw SolveInputs.invalid();
    }
    var projected = new LinkedHashMap<String, LinkDeclaration>();
    for (int i = 0; i < question.members().size(); i++) {
      var field = fields.get(i + 1);
      if (!field.name().equals(question.members().get(i)) || field.fallback() != JsonNull.NULL) {
        throw SolveInputs.invalid();
      }
      projected.put(field.name(), field);
    }
    var parts = LinkDeclaration.exact(answer, 2);
    var source = LinkDeclaration.exact(parts.getFirst(), 2);
    var effective = source.getLast();
    reference.validate(effective);
    boolean defaulted =
        switch (LinkDeclaration.text(source.getFirst())) {
          case "absent" -> {
            if (effective != JsonNull.NULL) throw SolveInputs.invalid();
            yield true;
          }
          case "default" -> {
            if (effective == JsonNull.NULL) throw SolveInputs.invalid();
            yield true;
          }
          case "written" -> {
            if (effective == JsonNull.NULL) throw SolveInputs.invalid();
            yield false;
          }
          default -> throw SolveInputs.invalid();
        };
    if (defaulted && !effective.equals(reference.fallback())) throw SolveInputs.invalid();
    var names = names(effective);
    var values = LinkDeclaration.exact(parts.getLast(), names.size());
    var rows = new ArrayList<DesignLinks.Row>();
    var seen = new LinkedHashMap<String, Map<String, JsonValue>>();
    for (int i = 0; i < names.size(); i++) {
      var written = question.readWritten(values.get(i), projected);
      var name = names.get(i);
      if (!seen.computeIfAbsent(name, _ -> written).equals(written)) throw SolveInputs.invalid();
      rows.add(new DesignLinks.Row(name, defaulted, effective, written));
    }
    return new Answer(question, fields, rows, parts.getFirst());
  }
}

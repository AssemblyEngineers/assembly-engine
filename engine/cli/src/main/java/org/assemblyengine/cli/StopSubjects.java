package org.assemblyengine.cli;

import org.assemblyengine.authoring.JobEnd;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.serve.ToolBinding;

/// Resolves each stop subject against the binding the worker used to start the solve.
final class StopSubjects {
  private StopSubjects() {}

  /// The first part of a subject that does not resolve, or acceptance of the whole subject.
  enum Resolution {
    ELEMENT,
    MEMBER,
    ROW,
    FIELD,
    ACCEPTED
  }

  /// Refuses the first invalid subject before the job can stage a solution or companions.
  static JobEnd checked(JobEnd end, ToolBinding binding) {
    for (var stop : JobReport.stops(end)) {
      if (stop.subject().isEmpty()) continue;
      StopSubject subject = stop.subject().orElseThrow();
      if (resolve(subject, binding) != Resolution.ACCEPTED) {
        return new JobEnd.Failed(
            IllegalArgumentException.class.getName() + ": invalid stop subject: " + path(subject));
      }
    }
    return end;
  }

  /// Resolves declarations before values, since optional members and fields may be unwritten.
  static Resolution resolve(StopSubject subject, ToolBinding binding) {
    String name = subject.element().text();
    for (var element : binding.facts().elements()) {
      if (WorkerBinding.local(element.name()).equals(name))
        return resolveMember(subject, binding, element);
    }
    return Resolution.ELEMENT;
  }

  /// Selects the declaration from the element's own component and kind.
  private static Resolution resolveMember(
      StopSubject subject, ToolBinding binding, EditorResult.Element element) {
    String member = subject.member().text();
    if (element.component().equals("kernel")) {
      var type = Engine.kernelMemberType(element.kind(), member);
      return type.isEmpty() ? Resolution.MEMBER : resolveRow(subject, element, type.orElseThrow());
    }

    for (var kind : binding.metadata().orElseThrow().kinds()) {
      if (kind.component().equals(element.component()) && kind.name().equals(element.kind())) {
        String type = kind.members().get(member);
        if (type == null) return Resolution.MEMBER;
        Resolution row = resolveRow(subject, element, type);
        if (row != Resolution.ACCEPTED || subject.field().isEmpty()) return row;
        return type.equals("RECORDS") ? resolveField(subject, kind) : Resolution.FIELD;
      }
    }
    return Resolution.MEMBER;
  }

  /// A row must index the captured value of a declared list, not another array-shaped value.
  private static Resolution resolveRow(
      StopSubject subject, EditorResult.Element element, String type) {
    if (subject.row().isEmpty()) return Resolution.ACCEPTED;
    boolean list =
        switch (type) {
          case "POSITIONS", "ELEMENTS", "RECORDS", "INTEGERS" -> true;
          default -> false;
        };
    EditorResult.Value value = element.members().get(subject.member().text());
    return list
            && value != null
            && value.value() instanceof JsonArray items
            && subject.row().getAsInt() < items.elements().size()
        ? Resolution.ACCEPTED
        : Resolution.ROW;
  }

  /// Only record members have declared fields, regardless of a row's written keys.
  private static Resolution resolveField(StopSubject subject, EditorResult.Kind kind) {
    var fields = kind.fields().get(subject.member().text());
    if (fields == null) return Resolution.FIELD;

    String field = subject.field().orElseThrow().text();
    for (var declared : fields) {
      if (declared.name().equals(field)) return Resolution.ACCEPTED;
    }
    return Resolution.FIELD;
  }

  /// Names the precise setting in a solver failure, even when the setting does not exist.
  private static String path(StopSubject subject) {
    String path = subject.element().text() + "." + subject.member().text();
    if (subject.row().isPresent()) path += "[" + subject.row().getAsInt() + "]";
    if (subject.field().isPresent()) path += "." + subject.field().orElseThrow().text();
    return path;
  }
}

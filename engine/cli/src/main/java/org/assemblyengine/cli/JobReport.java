package org.assemblyengine.cli;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.JobEnd;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Encodes the report shared by live jobs and both standalone result paths.
final class JobReport {
  private JobReport() {}

  /// The outcome a job's result names.
  static String outcome(JobEnd end) {
    return switch (end) {
      case JobEnd.Done _, JobEnd.Proposed _ -> "done";
      case JobEnd.Stopped _ -> "stopped";
      case JobEnd.Failed _ -> "failed";
      case JobEnd.Ended _ -> "cancelled";
    };
  }

  /// Carries the callback's stops in their original order only for publishable outcomes.
  static List<Stop> stops(JobEnd end) {
    return switch (end) {
      case JobEnd.Done done -> done.solution().stops();
      case JobEnd.Proposed proposed -> proposed.proposal().stops();
      case JobEnd.Stopped stopped -> stopped.outcome().stops();
      case JobEnd.Failed _, JobEnd.Ended _ -> List.of();
    };
  }

  /// Encodes the summary and accepted stops of the job.
  static JsonObject wire(JobEnd end) {
    return wire(end, List.of());
  }

  /// Append review facts only to a successful solve, in the order requested.
  static JsonObject wire(JobEnd end, List<String> reports) {
    return wire(end, reports, null);
  }

  /// Qualify only the structured element reference. The solver's own prose is opaque.
  static JsonObject wire(JobEnd end, List<String> reports, @Nullable JobPaths jobs) {
    String summary =
        switch (end) {
          case JobEnd.Done done -> done.solution().summary();
          case JobEnd.Proposed proposed -> proposed.proposal().summary();
          case JobEnd.Stopped stopped -> stopped.outcome().summary();
          case JobEnd.Failed failed -> failed.summary();
          case JobEnd.Ended _ -> "";
        };
    if (end instanceof JobEnd.Done && !reports.isEmpty()) {
      summary = (summary.isEmpty() ? "" : summary + "\n") + String.join("\n", reports);
    }
    return new JsonObject(
        Map.of(
            "summary",
            new JsonString(summary),
            "stops",
            new JsonArray(stops(end).stream().map(stop -> stop(stop, jobs)).toList())));
  }

  /// Encodes one stop, leaving the unaddressed stop's shape unchanged.
  static JsonValue stop(Stop stop) {
    return stop(stop, null);
  }

  /// A world report resolves a locally named subject in the job's selected assembly.
  static JsonValue stop(Stop stop, @Nullable JobPaths jobs) {
    var box =
        new JsonObject(Map.of("min", point(stop.box().min()), "max", point(stop.box().max())));
    var reason = new JsonString(stop.reason());
    return new JsonObject(
        stop.subject().isEmpty()
            ? Map.of("box", box, "reason", reason)
            : Map.of(
                "box",
                box,
                "reason",
                reason,
                "subject",
                subject(stop.subject().orElseThrow(), jobs)));
  }

  /// Omits each unspecified component of the setting path.
  private static JsonObject subject(StopSubject subject, @Nullable JobPaths jobs) {
    var fields = new LinkedHashMap<String, JsonValue>();
    String local = subject.element().text();
    var layout = jobs == null ? null : jobs.layout();
    fields.put("element", new JsonString(layout == null ? local : layout.scope().qualify(local)));
    fields.put("member", new JsonString(subject.member().text()));
    subject.row().ifPresent(row -> fields.put("row", new JsonInteger(row)));
    subject.field().ifPresent(field -> fields.put("field", new JsonString(field.text())));
    return new JsonObject(fields);
  }

  /// Encodes a whole-cell position without changing its coordinate order.
  private static JsonArray point(Position position) {
    return new JsonArray(
        List.of(
            new JsonInteger(position.x()),
            new JsonInteger(position.y()),
            new JsonInteger(position.z())));
  }
}

package org.assemblyengine.cli;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Finding;

/// What a job's result says, as lines for a person. `--json` carries the whole result, so these add
/// no fact of their own.
final class JobLines {
  private JobLines() {}

  /// Names the element and job that ended a solve and where the result is, then repeats the job's
  /// reason, which the finding's cause only classifies. A result without a report adds nothing.
  static String ended(List<Finding> findings, JsonObject result) {
    if (findings.getFirst() instanceof Finding.Named solve
        && result.members().get("outcome") instanceof JsonString outcome
        && result.members().containsKey("report")) {
      String id = text(result, "job");
      return outcome.value()
          + ": "
          + Lines.printable(solve.name())
          + ", job "
          + id
          + ", result in "
          + path(id)
          + "\n"
          + report(result);
    }
    return "";
  }

  /// The result file of a job, from the site's directory.
  static String path(String id) {
    return ".ae-world/jobs/" + id + "/result.json";
  }

  /// The solver's summary of a job, indented under the line that names it. The reports a member
  /// asked for are part of it.
  static String summary(JsonObject result) {
    var lines = new StringBuilder();
    text((JsonObject) member(result, "report"), "summary")
        .lines()
        .forEach(line -> lines.append("  ").append(Lines.printable(line)).append('\n'));
    return lines.toString();
  }

  /// The summary and then each place the solver stopped.
  private static String report(JsonObject result) {
    var report = (JsonObject) member(result, "report");
    var lines = new StringBuilder(summary(result));
    for (JsonValue stop : ((JsonArray) member(report, "stops")).elements()) {
      lines.append("  ").append(stop((JsonObject) stop)).append('\n');
    }
    return lines.toString();
  }

  /// One stop as its reason, the box of cells it is about and, when given, the setting.
  private static String stop(JsonObject stop) {
    var box = (JsonObject) member(stop, "box");
    String line =
        Lines.printable(text(stop, "reason"))
            + " at "
            + point(member(box, "min"))
            + " to "
            + point(member(box, "max"));
    return stop.members().get("subject") instanceof JsonObject subject
        ? line + ", in " + setting(subject)
        : line;
  }

  /// The setting a stop is about, as far down as the solver addressed it.
  private static String setting(JsonObject subject) {
    String setting = text(subject, "element") + "." + text(subject, "member");
    if (subject.members().get("row") instanceof JsonInteger row) setting += " row " + row.value();
    if (subject.members().get("field") instanceof JsonString field) {
      setting += " field " + field.value();
    }
    return Lines.printable(setting);
  }

  /// A position's coordinates, separated by spaces as other cell lines write them.
  private static String point(JsonValue position) {
    var line = new StringBuilder();
    for (JsonValue coordinate : ((JsonArray) position).elements()) {
      if (!line.isEmpty()) line.append(' ');
      line.append(((JsonInteger) coordinate).value());
    }
    return line.toString();
  }

  private static String text(JsonObject object, String member) {
    return ((JsonString) member(object, member)).value();
  }

  /// A member every result of a job has.
  private static JsonValue member(JsonObject object, String name) {
    return Objects.requireNonNull(object.members().get(name), name);
  }
}

package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;

/// What `ae validate` found, and which checks ran. A design without findings can still be wrong
/// where a check did not run, so the two are never shown apart.
///
/// @param findings every finding, in the order the compile reports them
/// @param checks every check, those that did not run included
record Validation(
    String assembly, List<EditorResult.Diagnostic> findings, List<EditorResult.Check> checks) {
  Validation {
    findings = List.copyOf(findings);
    checks = List.copyOf(checks);
  }

  static Validation of(String assembly, EditorResult result) {
    return new Validation(assembly, result.diagnostics(), result.status().checks());
  }

  /// Whether the design holds an error. An element that only waits for a solve is written
  /// correctly.
  boolean valid() {
    return count(Finding.Standing.ERROR) == 0;
  }

  List<Finding> plainFindings() {
    return findings.stream().map(EditorResult.Diagnostic::finding).toList();
  }

  private long count(Finding.Standing standing) {
    return findings.stream().filter(finding -> finding.standing() == standing).count();
  }

  /// The closing lines: the result, then what was checked and what was not.
  String summary() {
    var lines = new ArrayList<String>();
    lines.add(result());
    if (count(Finding.Standing.PENDING) > 0) {
      lines.add("Elements that wait for a solve need `ae solve --stale` before a plan.");
    }
    var ran = labels(EditorResult.CheckState.PASSED, EditorResult.CheckState.PROBLEMS);
    if (!ran.isEmpty()) lines.add("Checked: " + String.join(", ", ran) + ".");
    var skipped = checks.stream().flatMap(check -> skipped(check).stream()).toList();
    if (!skipped.isEmpty()) lines.add("Not checked:");
    skipped.forEach(line -> lines.add("- " + line));
    return String.join("\n", lines) + "\n";
  }

  /// What a check that did not run would have looked at, and what it waits for. Each has a line of
  /// its own, because the labels have commas themselves.
  private static Optional<String> skipped(EditorResult.Check check) {
    return switch (check.state()) {
      case PASSED, PROBLEMS -> Optional.empty();
      case UNAVAILABLE -> Optional.of(label(check.name()) + needs(check.missing()));
      case BLOCKED -> Optional.of(label(check.name()) + " (after the problems above are fixed)");
    };
  }

  /// The first line, which counts errors and warnings apart.
  private String result() {
    long errors = count(Finding.Standing.ERROR);
    long warnings = count(Finding.Standing.WARNING);
    var found = errors == 0 ? "No problems" : counted(errors, "problem");
    var also = warnings == 0 ? "" : ", " + counted(warnings, "warning");
    return found + " found in assembly `" + assembly + "`" + also + ".";
  }

  private static String counted(long count, String noun) {
    return count + " " + noun + (count == 1 ? "" : "s");
  }

  /// What the checks in any of these states look at.
  private List<String> labels(EditorResult.CheckState... states) {
    var wanted = List.of(states);
    return checks.stream()
        .filter(check -> wanted.contains(check.state()))
        .map(check -> label(check.name()))
        .toList();
  }

  /// What a check looks at, in words a person who has never seen a compile understands.
  private static String label(EditorResult.CheckName name) {
    return switch (name) {
      case COMPONENTS -> "the locked extensions";
      case SOURCE -> "the design files";
      case REFERENCES -> "the names that refer to other elements";
      case REGISTRY -> "the block packs against the server's blocks";
      case WORLD -> "block names, cells that two files both want and the blocks in the world";
    };
  }

  /// The options that would let the check run.
  private static String needs(List<EditorResult.StoredName> missing) {
    if (missing.isEmpty()) return "";
    return missing.stream()
        .map(name -> "--" + name.name().toLowerCase(Locale.ROOT))
        .collect(Collectors.joining(" and ", " (needs ", ")"));
  }

  /// The same facts for a program, in the order of the text.
  JsonObject json() {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("assembly", new JsonString(assembly));
    members.put("checks", new JsonArray(checks.stream().map(Validation::json).toList()));
    members.put("findings", new JsonArray(findings.stream().map(Validation::json).toList()));
    members.put("valid", valid() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    return new JsonObject(members);
  }

  /// A check, its state and the stored files it lacks.
  private static JsonValue json(EditorResult.Check check) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("name", word(check.name()));
    members.put("needs", new JsonArray(check.missing().stream().map(Validation::word).toList()));
    members.put("state", word(check.state()));
    return new JsonObject(members);
  }

  /// A finding as every command writes it, with whether it is an error, a warning or pending.
  private static JsonValue json(EditorResult.Diagnostic diagnostic) {
    var members =
        new LinkedHashMap<>(((JsonObject) EventJson.finding(diagnostic.finding())).members());
    members.put("standing", new JsonString(diagnostic.standing().text()));
    return new JsonObject(members);
  }

  private static JsonValue word(Enum<?> value) {
    return new JsonString(value.name().toLowerCase(Locale.ROOT));
  }
}

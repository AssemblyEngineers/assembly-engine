package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// The diagnostic review corpus: each case is a site, the stored files selected for it, and the
/// diagnostics the language server publishes, rendered for a person to judge in `expected.md`.
///
/// The rendering is compared exactly, so a change to any message, fact, step, related place or fix
/// shows up in review. Each preferred fix is then applied to the buffers and the site compiled
/// again, which must clear the finding it was offered for: an offered edit is checked to work, not
/// only to exist. Setting `AE_WRITE_DIAGNOSTIC_CORPUS` writes the renderings instead of comparing.
class DiagnosticCorpusTest {
  private static final Path CASES = Path.of("src", "test", "resources", "diagnostics");
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Map<String, Base> BASES =
      Map.of(
          "one-box",
          new Base(FIXTURES.resolve("plan-directory/one-box"), "bda5", "0fd2"),
          "shapes",
          new Base(FIXTURES.resolve("lowering/base/site"), "bda5", "9e13"));

  @TempDir Path temporary;

  /// A fixture site that provides stored files, the lock and jars, and their selectors.
  private record Base(Path directory, String snapshot, String registry) {}

  /// What one case asks for.
  private record Case(String name, String description, Base base, String inputs) {}

  @TestFactory
  Stream<DynamicTest> everyCaseRendersAsReviewedAndItsFixesClearTheirFindings() throws IOException {
    List<Path> directories;
    try (Stream<Path> list = Files.list(CASES)) {
      directories = list.filter(Files::isDirectory).sorted().toList();
    }
    assertFalse(directories.isEmpty(), "the corpus has cases");
    return directories.stream()
        .map(directory ->
            DynamicTest.dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws Exception {
    Case spec = read(directory);
    Path site = temporary.resolve(spec.name());
    copy(spec.base().directory(), site, true);
    copy(directory.resolve("site"), site, false);

    Compiled compiled = compile(site, spec, Map.of());
    // A design of the corpus writes each choice and element name as a word, so a quoted one is a
    // design that was not converted, and its rendering would otherwise be accepted as reviewed.
    assertEquals(
        List.of(),
        compiled.explanations().stream()
            .filter(explanation -> explanation.finding().cause().text().equals("quoted_word"))
            .map(explanation -> explanation.finding().code().text())
            .toList());
    String rendered = render(spec, directory.resolve("site"), compiled);
    Path expected = directory.resolve("expected.md");
    if (System.getenv("AE_WRITE_DIAGNOSTIC_CORPUS") != null) {
      Files.writeString(expected, rendered, StandardCharsets.UTF_8);
    } else {
      assertTrue(Files.exists(expected), "the case has a reviewed rendering: " + expected);
      assertEquals(Files.readString(expected, StandardCharsets.UTF_8), rendered);
    }
    for (int i = 0; i < compiled.explanations().size(); i++) {
      Explanation explanation = compiled.explanations().get(i);
      for (Explanation.Fix fix : explanation.fixes()) {
        if (fix.preferred()) assertFixClears(site, spec, compiled, explanation, fix);
      }
    }
  }

  /// Applies a fix to the buffers it edits and checks that the finding is gone afterwards.
  private void assertFixClears(
      Path site, Case spec, Compiled before, Explanation explanation, Explanation.Fix fix)
      throws Exception {
    var buffers = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (Explanation.Edit edit : fix.edits()) {
      String path = edit.range().path();
      buffers.computeIfAbsent(path, p -> text(site.resolve(p)));
    }
    var ordered = new ArrayList<>(fix.edits());
    ordered.sort((a, b) -> Integer.compare(b.range().start(), a.range().start()));
    for (Explanation.Edit edit : ordered) {
      String text = buffers.get(edit.range().path());
      int start = text.offsetByCodePoints(0, edit.range().start());
      int end = text.offsetByCodePoints(0, edit.range().end());
      buffers.put(
          edit.range().path(), text.substring(0, start) + edit.text() + text.substring(end));
    }

    Compiled after = compile(site, spec, buffers);
    String code = explanation.finding().code().text();
    String cause = explanation.finding().cause().text();
    // A repair can expose another syntax error with the same cause in a later block.
    if (!code.equals("AE1001")) {
      assertTrue(count(after, code, cause) < count(before, code, cause), fix.title());
      return;
    }
    var place = explanation.finding().place();
    assertTrue(
        after.explanations().stream()
            .map(Explanation::finding)
            .noneMatch(finding ->
                finding.place().equals(place)
                    && finding.code().text().equals(code)
                    && finding.cause().text().equals(cause)),
        "\""
            + fix.title()
            + "\" left "
            + code
            + " "
            + cause
            + " in place: "
            + after.explanations());
  }

  private static long count(Compiled compiled, String code, String cause) {
    return compiled.explanations().stream()
        .filter(
            e -> e.finding().code().text().equals(code) && e.finding().cause().text().equals(cause))
        .count();
  }

  /// One compile's published diagnostics, explanations and status.
  private record Compiled(
      List<JsonObject> publications, List<Explanation> explanations, EditorResult.Status status) {}

  /// Compiles the site once through the workspace, with buffers laid over its files.
  private static Compiled compile(Path site, Case spec, Map<String, String> buffers)
      throws Exception {
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var notifications = new CopyOnWriteArrayList<JsonObject>();
    var config =
        new EditorWorkspace.Config(
            site,
            EditorContext.start(inputs(spec)),
            Encoding.UTF16,
            notifications::add,
            new Workspace.Threads(timer, workers),
            EditorWorkspace.StatusNotifications.OMIT,
            false);
    try (var workspace = new EditorWorkspace(config)) {
      int version = 1;
      for (Map.Entry<String, String> buffer : buffers.entrySet()) {
        workspace.open(buffer.getKey(), new OpenBuffers.Buffer(version++, buffer.getValue()));
      }
      workspace.start();
      workspace.current().get(30, TimeUnit.SECONDS);
      var ready = (Workspace.Ready) workspace.currentView().get(30, TimeUnit.SECONDS).stage();
      var publications =
          notifications.stream()
              .filter(n ->
                  n.members()
                      .get("method")
                      .equals(new JsonString("textDocument/publishDiagnostics")))
              .map(n -> (JsonObject) n.members().get("params"))
              .toList();
      return new Compiled(publications, ready.explanations(), ready.result().result().status());
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
    }
  }

  private static EditorInputs inputs(Case spec) {
    Optional<DigestPrefix> snapshot = Optional.of(new DigestPrefix(spec.base().snapshot()));
    Optional<DigestPrefix> registry = Optional.of(new DigestPrefix(spec.base().registry()));
    return switch (spec.inputs()) {
      case "none" -> EditorInputs.NONE;
      case "snapshot" -> new EditorInputs(snapshot, Optional.empty());
      case "registry" -> new EditorInputs(Optional.empty(), registry);
      case "both" -> new EditorInputs(snapshot, registry);
      case "unknown-snapshot" -> new EditorInputs(Optional.of(new DigestPrefix("ffff")), registry);
      default -> throw new IllegalArgumentException("unknown inputs: " + spec.inputs());
    };
  }

  /// Reads `case.txt`: a description, then `base:` and `inputs:` lines.
  private static Case read(Path directory) throws IOException {
    List<String> lines = Files.readAllLines(directory.resolve("case.txt"), StandardCharsets.UTF_8);
    var description = new StringBuilder();
    String base = "one-box";
    String inputs = "none";
    for (String line : lines) {
      if (line.startsWith("base: ")) base = line.substring(6).strip();
      else if (line.startsWith("inputs: ")) inputs = line.substring(8).strip();
      else description.append(line).append('\n');
    }
    return new Case(
        directory.getFileName().toString(),
        description.toString().strip(),
        BASES.get(base),
        inputs);
  }

  /// Copies a base's stored files and lock, or every file of a case's site.
  private static void copy(Path from, Path to, boolean storedOnly) throws IOException {
    if (!Files.isDirectory(from)) return;
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path source : walk.filter(Files::isRegularFile).sorted().toList()) {
        String relative = from.relativize(source).toString().replace('\\', '/');
        boolean stored =
            relative.startsWith(".ae/") || relative.equals("ae.lock") || relative.equals("site.ae");
        if (storedOnly && !stored) continue;
        Path target = to.resolve(relative);
        Files.createDirectories(target.getParent());
        Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  private static String text(Path file) {
    try {
      return Files.readString(file, StandardCharsets.UTF_8);
    } catch (IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  // The rendering a reviewer reads.

  private static String render(Case spec, Path caseSite, Compiled compiled) throws IOException {
    var out = new StringBuilder();
    out.append("# ").append(spec.name()).append("\n\n").append(spec.description()).append("\n\n");
    out.append("## Context\n\n");
    out.append("- Stored files selected: ").append(spec.inputs()).append('\n');
    out.append("- Snapshot: ").append(stored(compiled.status().snapshot())).append('\n');
    out.append("- Registry: ").append(stored(compiled.status().registry())).append('\n');
    out.append("- Checks: ").append(checks(compiled.status())).append("\n\n");

    out.append("## Source\n\n");
    try (Stream<Path> walk = Files.walk(caseSite)) {
      for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
        String relative = caseSite.relativize(file).toString().replace('\\', '/');
        out.append("`").append(relative).append("`\n\n```\n");
        out.append(Files.readString(file, StandardCharsets.UTF_8).stripTrailing())
            .append("\n```\n\n");
      }
    }

    out.append("## Diagnostics\n\n");
    int count = 0;
    for (JsonObject publication : compiled.publications()) {
      String uri = ((JsonString) publication.members().get("uri")).value();
      String path = uri.substring(uri.indexOf(spec.name() + "/") + spec.name().length() + 1);
      for (JsonValue value : ((JsonArray) publication.members().get("diagnostics")).elements()) {
        count++;
        diagnostic(out, path, (JsonObject) value);
      }
    }
    if (count == 0) out.append("None.\n");
    return out.toString().stripTrailing() + "\n";
  }

  private static void diagnostic(StringBuilder out, String path, JsonObject diagnostic) {
    var data = (JsonObject) diagnostic.members().get("data");
    out.append("### ")
        .append(text(diagnostic, "code"))
        .append(" ")
        .append(text(data, "cause"))
        .append(" at `")
        .append(path)
        .append("` ")
        .append(position(diagnostic.members().get("range")))
        .append(" (")
        .append(integer(diagnostic, "severity") == 1 ? "error" : "warning")
        .append(", ")
        .append(text(data, "category"))
        .append(")\n\n");
    out.append("Before: ").append(text(data, "catalogMessage")).append("\n\n");
    out.append("After:\n\n");
    for (String line : text(diagnostic, "message").split("\n", -1)) {
      out.append("> ").append(line).append('\n');
    }
    out.append('\n');

    list(out, "Facts", data, "facts", fact -> text(fact, "name") + " = " + text(fact, "value"));
    steps(out, data);
    if (diagnostic.members().get("relatedInformation") instanceof JsonArray related) {
      out.append("Related:\n\n");
      for (JsonValue value : related.elements()) {
        var location = (JsonObject) ((JsonObject) value).members().get("location");
        String uri = text(location, "uri");
        out.append("- `")
            .append(uri.substring(uri.lastIndexOf('/') + 1))
            .append("` ")
            .append(position(location.members().get("range")))
            .append(": ")
            .append(text((JsonObject) value, "message"))
            .append('\n');
      }
      out.append('\n');
    }
    list(
        out,
        "Code actions",
        data,
        "fixes",
        fix ->
            (((JsonObject) fix).members().get("preferred") == JsonBoolean.TRUE
                    ? "(preferred) "
                    : "")
                + text(fix, "title")
                + ": "
                + text(fix, "effect"));
    if (!(data.members().get("root") instanceof JsonNull)) {
      var root = (JsonObject) data.members().get("root");
      out.append("Root cause: ")
          .append(text(root, "code"))
          .append(" ")
          .append(text(root, "cause"))
          .append("\n\n");
    }
    list(out, "Details", data, "details", detail -> ((JsonString) detail).value());
  }

  private static void steps(StringBuilder out, JsonObject data) {
    var steps = (JsonArray) data.members().get("steps");
    if (steps.elements().isEmpty()) return;
    out.append("Next steps:\n\n");
    int n = 1;
    for (JsonValue value : steps.elements()) {
      var step = (JsonObject) value;
      out.append(n++).append(". ").append(text(step, "text")).append('\n');
      if (step.members().get("example") instanceof JsonString example) {
        out.append("\n   ```\n");
        for (String line : example.value().split("\n", -1))
          out.append("   ").append(line).append('\n');
        out.append("   ```\n");
      }
    }
    out.append('\n');
  }

  private static void list(
      StringBuilder out,
      String title,
      JsonObject data,
      String member,
      java.util.function.Function<JsonValue, String> line) {
    var values = (JsonArray) data.members().get(member);
    if (values.elements().isEmpty()) return;
    out.append(title).append(":\n\n");
    for (JsonValue value : values.elements())
      out.append("- ").append(line.apply(value)).append('\n');
    out.append('\n');
  }

  private static String stored(EditorResult.Stored stored) {
    return switch (stored) {
      case EditorResult.Stored.Unselected _ -> "unselected";
      case EditorResult.Stored.Loaded loaded -> "loaded " + loaded.digest().substring(0, 8);
      case EditorResult.Stored.Unusable unusable ->
          "unusable (" + unusable.cause().text() + ", selector " + unusable.selector() + ")";
      case EditorResult.Stored.Incompatible incompatible ->
          "incompatible (" + incompatible.cause().text() + ")";
    };
  }

  private static String checks(EditorResult.Status status) {
    var parts = new ArrayList<String>();
    for (EditorResult.Check check : status.checks()) {
      String text =
          check.name().name().toLowerCase(java.util.Locale.ROOT)
              + " "
              + check.state().name().toLowerCase(java.util.Locale.ROOT);
      if (!check.missing().isEmpty()) {
        text +=
            " (needs "
                + String.join(
                    ", ",
                    check.missing().stream()
                        .map(m -> m.name().toLowerCase(java.util.Locale.ROOT))
                        .toList())
                + ")";
      }
      parts.add(text);
    }
    return String.join(", ", parts);
  }

  private static String position(JsonValue range) {
    var start = (JsonObject) ((JsonObject) range).members().get("start");
    return (((JsonInteger) start.members().get("line")).value() + 1)
        + ":"
        + (((JsonInteger) start.members().get("character")).value() + 1);
  }

  private static String text(JsonValue object, String member) {
    return ((JsonString) ((JsonObject) object).members().get(member)).value();
  }

  private static long integer(JsonObject object, String member) {
    return ((JsonInteger) object.members().get(member)).value();
  }
}

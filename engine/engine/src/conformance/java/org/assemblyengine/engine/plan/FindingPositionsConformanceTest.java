package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Runs every case under `engine/conformance/fixtures/finding-positions` through the real engine
/// and compares the files a case lists with what the engine makes of its site. A case tied to a
/// plan fixture runs that fixture's site, and a case with a site of its own runs that site over the
/// base it names, each as `ae plan` would: against the stored snapshot and registry dump its
/// command selects. The engine's findings are compared with the case's `findings.json`, member by
/// member (the cells and the count of cells left out among them), with its `lines.txt`, with the
/// cells and the count in its `data.json`, and, for the findings of which it states a summary, with
/// the summary of the finding's explanation in its `summaries.txt`. The `plan-id` case is compared
/// with the plan id the engine gives each of the plan fixtures it lists. The cases are found by
/// listing the directory, so a new case runs without a change here and an empty directory fails.
///
/// The bytes of the event, of the `data` and of the diagnostic's message are written by the command
/// line and the language server, whose own conformance runs hold them.
class FindingPositionsConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("finding-positions");
  private static final Path PLANS = FIXTURES.resolve("plan");
  private static final String PLAN_ID_CASE = "plan-id";
  private static final String PLANS_OF_A_PLAN = ".ae/plans/";

  @TempDir Path temporary;

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(directory -> !directory.getFileName().toString().equals("components"))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the finding positions fixtures hold no case");
    return cases.stream()
        .map(directory -> {
          String name = directory.getFileName().toString();
          return dynamicTest(
              name,
              () -> {
                if (name.equals(PLAN_ID_CASE)) {
                  planIds(directory);
                } else {
                  run(directory, Files.createDirectory(temporary.resolve(name)));
                }
              });
        });
  }

  /// A site laid out for a run, and the stored files its command selects.
  private record Run(Path site, DigestPrefix snapshot, DigestPrefix registry) {}

  private void run(Path directory, Path work) throws IOException {
    Path source = directory;
    if (Files.exists(directory.resolve("plan.txt"))) {
      source = PLANS.resolve(text(directory.resolve("plan.txt")).strip());
      assertTrue(Files.isDirectory(source), "the plan fixture of " + directory + " exists");
    }

    Run run = lay(source, work);
    var engine = new Engine(run.site());
    Planned planned = done(engine.plan(run.snapshot(), run.registry()));
    List<Finding> findings = planned.findings();

    JsonArray expected = array(directory.resolve("findings.json"));
    assertEquals(expected.elements().size(), findings.size(), "the number of findings");
    for (int i = 0; i < findings.size(); i++) {
      assertEquals(
          expected.elements().get(i), event(findings.get(i)), "the finding " + i + " of the event");
    }

    List<String> lines = findings.stream().map(FindingPositionsConformanceTest::line).toList();
    assertEquals(
        Files.readAllLines(directory.resolve("lines.txt"), StandardCharsets.UTF_8),
        lines,
        "the finding lines");

    JsonArray data = array(directory.resolve("data.json"));
    assertEquals(data.elements().size(), findings.size(), "the number of data members");
    for (int i = 0; i < findings.size(); i++) {
      assertEquals(
          data.elements().get(i), cellsData(findings.get(i)), "the cells of the data of " + i);
    }

    summaries(directory, engine, run, findings);
  }

  /// The summary of the explanation of each finding the case states one for, in the order of the
  /// plan's findings.
  private static void summaries(Path directory, Engine engine, Run run, List<Finding> findings)
      throws IOException {
    Path stated = directory.resolve("summaries.txt");
    if (!Files.exists(stated)) {
      return;
    }

    EditorResult result =
        engine.compileForEditor(
            new EditorInputs(Optional.of(run.snapshot()), Optional.of(run.registry())), Map.of());
    List<Explanation> explanations = engine.editorExplanations(result);
    List<String> expected = Files.readAllLines(stated, StandardCharsets.UTF_8);
    assertEquals(findings.size(), explanations.size(), "an explanation for each finding");

    for (int i = 0; i < findings.size(); i++) {
      if (!expected.get(i).equals("-")) {
        assertEquals(
            expected.get(i),
            explanations.get(i).summary().lines().findFirst().orElseThrow(),
            "the summary of " + findings.get(i).message());
      }
    }
  }

  /// The plan fixtures of the `plan-id` case, each with the plan id the engine gives it.
  private void planIds(Path directory) throws IOException {
    int n = 0;
    for (String line : Files.readAllLines(directory.resolve("plans.txt"), StandardCharsets.UTF_8)) {
      String fixture = line.substring(0, line.indexOf(' '));
      String id = line.substring(line.indexOf(' ') + 1);
      Path work = Files.createDirectory(temporary.resolve("plan-" + n++));
      Run run = lay(PLANS.resolve(fixture), work);

      Planned planned = done(new Engine(run.site()).plan(run.snapshot(), run.registry()));

      assertEquals(id, planned.planId(), "the plan id of " + fixture);
    }

    assertTrue(n > 0, "the plan-id case lists plan fixtures");
  }

  /// The site of a fixture directory, as the plan conformance test lays it: the base site without
  /// its plans, then the fixture's own `site/`, with the stored files its `command.txt` selects.
  private Run lay(Path fixture, Path work) throws IOException {
    Path base = fixture.resolve("base.txt");
    if (Files.exists(base)) {
      copy(FIXTURES.resolve(text(base).strip()), work, true);
    }
    copy(fixture.resolve("site"), work, false);

    List<String> command = Files.readAllLines(fixture.resolve("command.txt"));
    assertEquals("plan", command.getFirst(), "the command of " + fixture);
    DigestPrefix snapshot = null;
    DigestPrefix registry = null;
    for (int i = 1; i + 1 < command.size(); i += 2) {
      switch (command.get(i)) {
        case "--snapshot" -> snapshot = new DigestPrefix(command.get(i + 1));
        case "--registry" -> registry = new DigestPrefix(command.get(i + 1));
        default -> throw new AssertionError("a plan option no case uses: " + command.get(i));
      }
    }

    assertTrue(snapshot != null && registry != null, "the command selects both stored files");
    return new Run(work, snapshot, registry);
  }

  private static void copy(Path from, Path to, boolean withoutPlans) throws IOException {
    if (!Files.isDirectory(from)) {
      return;
    }

    try (Stream<Path> walk = Files.walk(from)) {
      for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
        String relative = from.relativize(file).toString().replace('\\', '/');
        if (withoutPlans && relative.startsWith(PLANS_OF_A_PLAN)) {
          continue;
        }

        Path target = to.resolve(relative);
        Files.createDirectories(target.getParent());
        Files.copy(file, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  private static Planned done(Outcome<Planned> outcome) {
    return (Planned) assertInstanceOf(Outcome.Done.class, outcome, outcome::toString).value();
  }

  /// The finding as the case's `findings.json` holds it in an event.
  private static JsonValue event(Finding finding) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("cause", new JsonString(finding.cause().text()));
    members.put("code", new JsonString(finding.code().text()));
    members.put("message", new JsonString(finding.message()));
    switch (finding.place()) {
      case Place.None _ -> {}
      case Place.WholeFile file -> members.put("path", new JsonString(file.path()));
      case Place.Position at -> {
        members.put("column", new JsonInteger(at.column()));
        members.put("line", new JsonInteger(at.line()));
        members.put("path", new JsonString(at.path()));
      }
    }

    if (finding instanceof Finding.Named named) {
      members.put("name", new JsonString(named.name()));
    }

    FindingCells cells = finding.cells();
    if (cells.any()) {
      members.put("cells", cells(cells));
    }

    if (cells.omitted() > 0) {
      members.put("cells_omitted", new JsonInteger(cells.omitted()));
    }

    return new JsonObject(members);
  }

  /// The `cells` and `cellsOmitted` members of the data of the finding's diagnostic.
  private static JsonValue cellsData(Finding finding) {
    return new JsonObject(
        Map.of(
            "cells",
            cells(finding.cells()),
            "cellsOmitted",
            new JsonInteger(finding.cells().omitted())));
  }

  private static JsonArray cells(FindingCells cells) {
    var listed = new ArrayList<JsonValue>();
    for (FindingCells.Cell at : cells.listed()) {
      listed.add(
          new JsonArray(
              List.of(new JsonInteger(at.x()), new JsonInteger(at.y()), new JsonInteger(at.z()))));
    }

    return new JsonArray(listed);
  }

  /// A finding line, which holds neither a cell nor a character the message escapes.
  private static String line(Finding finding) {
    String place =
        switch (finding.place()) {
          case Place.None _ -> "";
          case Place.WholeFile file -> " at " + file.path();
          case Place.Position at -> " at " + at.path() + ":" + at.line() + ":" + at.column();
        };

    return finding.code().text() + " " + finding.cause().text() + place + ": " + finding.message();
  }

  private static JsonArray array(Path file) throws IOException {
    ReadResult read = CanonicalJson.readValue(Files.readAllBytes(file));
    return (JsonArray) assertInstanceOf(ReadResult.Accepted.class, read, file.toString()).value();
  }

  private static String text(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8);
  }
}

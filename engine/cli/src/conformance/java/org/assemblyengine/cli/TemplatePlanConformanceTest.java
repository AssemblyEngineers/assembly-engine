package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.lsp.StandaloneCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Compare stored answers and plans across equivalent box forms and template calls.
class TemplatePlanConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path PANE = FIXTURES.resolve("plan/planned-solved-over-file");

  @TempDir Path temp;

  /// Keep the old envelope and its binding throughout. Each spelling has its own model identity but
  /// must lower the same stored payload to the same cells.
  @Test
  void storedSolveSurvivesBothBoxFormsAndATemplateCall() throws Exception {
    var original = Files.readAllBytes(PANE.resolve("site/data/solved/front.solved"));
    var payload = Engine.solvedPayload(original, "solved");
    var bytes = new byte[payload.remaining()];
    payload.get(bytes);
    assertEquals(
        "sha256:aed00a810e4a844b9b71a6ead09ef4c330b8689112db16b65480017d352bdb73",
        Fingerprint.of(bytes).text());

    Path ordinary = planPane("ordinary", Files.readString(PANE.resolve("site/pane.ae")));
    String expected =
        WorldPlanOutputs.project(Files.readString(PANE.resolve("planned.txt"))).strip();
    assertEquals(temp.resolve("ordinary").resolve(expected), ordinary);
    for (var design :
        List.of(
            """
            pane front {
              at = { at = [2, 1, 2] size = [2, 1, 1] }
              look = "pane.txt"
            }
            """,
            """
            template pane strip(start) {
              at = { at = $start size = [2, 1, 1] }
              look = "pane.txt"
            }
            pane front = strip(start = [2, 1, 2])
            """)) {
      Path expanded = planPane(design.startsWith("pane") ? "sized" : "written", design);
      assertNotEquals(ordinary.getFileName(), expanded.getFileName());
      CaseFiles.assertSameFiles(
          CaseFiles.read(ordinary.resolve("cells")), CaseFiles.read(expanded.resolve("cells")));
    }
  }

  private Path planPane(String name, String design) throws Exception {
    Path site = Files.createDirectory(temp.resolve(name));
    PlanHashTest.copyWithoutPlans(FIXTURES.resolve("plan-directory/one-box"), site);
    CaseFiles.copy(PANE.resolve("site"), site);
    WorldPlanCases.convert(site);
    Files.writeString(site.resolve("bay/pane.ae"), design);
    Path solved = site.resolve("bay/data/solved/front.solved");
    var before = Files.readAllBytes(solved);
    var run =
        CaseFiles.run(
            List.of("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2"), site);
    assertEquals(0, run.status(), run::printed);
    assertArrayEquals(before, Files.readAllBytes(solved));
    return site.resolve(run.out().strip().substring("planned: ".length()));
  }

  @Test
  void onlyTheInstanceUsingTheChangedDefaultLosesItsAnswer() throws Exception {
    String snapshot = FreshSolvesConformanceTest.prepare(temp);
    FreshSolvesConformanceTest.settings(temp, snapshot, "redirect-overrides");
    var original = capture();
    var answers = CaseFiles.read(temp.resolve("bay/data/solved"));
    String written =
        """
        template trace line(w = 9) { width = $w }
        trace a = line(w = 8)
        trace b = line
        """;
    Path design = temp.resolve("bay/traces.ae");
    Files.writeString(design, written);
    sameInputs(original, capture());
    Files.writeString(
        design,
        """
        trace a = renamed(w = 8)
        trace b = renamed()
        """);
    Path definitions = temp.resolve("bay/definitions.ae");
    Files.writeString(
        definitions,
        """
        template trace unused { width = 12 }
        template trace renamed(w = 9) { width = $w }
        """);
    sameInputs(original, capture());
    Files.writeString(definitions, Files.readString(definitions).replace("w = 9", "w = 7"));
    var changed = capture();
    assertEquals(SolveState.CURRENT, state(changed, "a"));
    assertEquals(SolveState.STALE, state(changed, "b"));
    assertArrayEquals(original.texts().get("bay.a"), changed.texts().get("bay.a"));
    // The solver for b reads its first peer, a. A change there stales both answers.
    Files.writeString(definitions, Files.readString(definitions).replace("w = 7", "w = 9"));
    Files.writeString(design, Files.readString(design).replace("w = 8", "w = 7"));
    var dependent = capture();
    assertEquals(SolveState.STALE, state(dependent, "a"));
    assertEquals(SolveState.STALE, state(dependent, "b"));
    assertArrayEquals(original.texts().get("bay.b"), dependent.texts().get("bay.b"));
    CaseFiles.assertSameFiles(answers, CaseFiles.read(temp.resolve("bay/data/solved")));
  }

  private StandaloneCapture.Captured capture() throws Exception {
    return StaleRun.compile(temp, StaleRun.inputs(temp));
  }

  private static SolveState state(StandaloneCapture.Captured captured, String name) {
    return captured.result().bound().orElseThrow().elements().stream()
        .filter(element -> element.name().equals("bay." + name))
        .findFirst()
        .orElseThrow()
        .solved()
        .get("answer");
  }

  private static void sameInputs(
      StandaloneCapture.Captured original, StandaloneCapture.Captured actual) {
    CaseFiles.assertSameFiles(original.texts(), actual.texts());
    for (String name : List.of("a", "b")) {
      assertEquals(SolveState.CURRENT, state(actual, name));
    }
  }
}

package org.assemblyengine.cli;

import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.COMPONENT;
import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.CURRENT;
import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.FIXTURES;
import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.accept;
import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.component;
import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.install;
import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.planner;
import static org.assemblyengine.cli.FieldNamesCompatibilityConformanceTest.solve;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.Explainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercise the effect of opt-in field checks on real solve and plan commands.
class FieldNamesAdmissionConformanceTest {
  private static final String DESIGN = "bay/sound.ae";
  private static final String API = "0.5.33";

  @TempDir Path temporary;

  @Test
  void aQualifiedTargetMustHaveTheClaimBeforeASolverStarts() throws Exception {
    var root = temporary.toRealPath();
    install(root, component("Needs", "0.5.34"), "../field-aspects/solve");
    var inputs = StaleRun.inputs(root);
    var text = refusedSolve(root, inputs);
    assertTrue(text.contains("fixture.presence:audible"), text);
    var editor = planner(root).editor(inputs, Map.of());
    var finding = editor.blocking().findings().getFirst();
    assertEquals("AE2530", finding.code().text());
    var explanation = new Explainer(editor).explain(finding);
    int start = offset(editor, "bay.stone");
    assertEquals(
        new EditorQuery.Range(DESIGN, start, start + "bay.stone".length()),
        explanation.primary().orElseThrow().range());
    assertEquals(List.of("peal"), completion(editor, "bay.stone"));
    var qualified = Files.readString(FIXTURES.resolve("../field-aspects/qualified.ae"));
    Files.writeString(root.resolve(DESIGN), qualified);
    var valid = planner(root).editor(inputs, Map.of());
    assertEquals(
        List.of(Finding.Standing.PENDING),
        valid.diagnostics().stream().map(EditorResult.Diagnostic::standing).toList());
    assertEquals(List.of("peal"), completion(valid, "bay.peal"));
    var metadata = valid.metadata().orElseThrow();
    var kind =
        metadata.kinds().stream().filter(k -> k.name().equals("chime")).findFirst().orElseThrow();
    var source = WorkerBinding.members(kind).getFirst();
    assertEquals(
        List.of("fixture.presence:audible"),
        source.requiredAspects().stream().map(EditorResult.Aspects::label).toList());
  }

  private static String refusedSolve(Path root, EditorInputs inputs) throws Exception {
    var starts = new AtomicInteger();
    var command =
        new SolveCommand((site, selected) -> {
          starts.incrementAndGet();
          return new ChildLauncher(site, selected).startStandalone();
        });
    command.assembly = "bay";
    command.element = "ring";
    command.component = COMPONENT;
    command.solver = "sound";
    command.snapshot = inputs.snapshot().orElseThrow();
    command.registry = inputs.registry().orElseThrow();
    var out = new ByteArrayOutputStream();
    var events =
        new EventSink(
            Rendering.JSON,
            InputStream.nullInputStream(),
            new PrintStream(out),
            new PrintStream(new ByteArrayOutputStream()));
    assertEquals(ExitCode.REFUSED, command.run(root, events));
    assertEquals(0, starts.get());
    var text = out.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("AE2530"), text);
    assertTrue(text.contains("peal"), text);
    assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
    return text;
  }

  @Test
  void optingInRefusesTheSameMissingTargetBeforeStartingAWorker() throws Exception {
    var root = temporary.toRealPath();
    var jar = component("Checked", API);
    Files.write(Files.createDirectories(CURRENT.resolve("checked")).resolve("component.jar"), jar);
    install(root, jar, "missing");
    var inputs = StaleRun.inputs(root);
    refusedSolve(root, inputs);

    var editor = planner(root).editor(inputs, Map.of());
    var advice = check(editor, "AE2530", "pealx", Finding.Standing.ERROR);
    assertTrue(advice.contains("`peal`"), advice);
    assertEquals(List.of("ring", "peal"), completion(editor, "pealx"));
  }

  @Test
  void theAssemblySiteFileSuppliesElementsLikeAnyOtherDesignFile() throws Exception {
    var root = temporary.toRealPath();
    install(root, component("Checked", API), "missing");
    Files.writeString(root.resolve("bay/site.ae"), "bell peal {}");
    Files.writeString(root.resolve(DESIGN), "chime ring { source = peal }");
    var editor = planner(root).editor(StaleRun.inputs(root), Map.of());
    assertTrue(
        editor.diagnostics().stream().noneMatch(item -> item.standing() == Finding.Standing.ERROR),
        editor::toString);
    assertEquals(List.of("peal", "ring"), completion(editor, "peal"));
  }

  @Test
  void onlyTheSelectedAssemblyCanQualifyATarget() throws Exception {
    var root = temporary.toRealPath();
    install(root, component("Checked", API), "missing");
    var source = "chime ring { source = bay.peal }\nbell peal {}\n";
    Files.writeString(root.resolve(DESIGN), source);
    var inputs = StaleRun.inputs(root);
    var editor = planner(root).editor(inputs, Map.of());
    assertEquals(
        List.of(Finding.Standing.PENDING),
        editor.diagnostics().stream().map(EditorResult.Diagnostic::standing).toList(),
        editor::toString);
    assertEquals(List.of("ring", "peal"), completion(editor, "bay.peal"));
    var queries = new EditorQueries(editor);
    assertEquals(
        List.of("peal"),
        queries.completion(DESIGN, source.indexOf("bay.peal") + 5).stream()
            .map(EditorQuery.Completion::label)
            .toList());

    Files.writeString(root.resolve(DESIGN), source.replace("bay.peal", "other.peal"));
    var foreign = planner(root).editor(inputs, Map.of());
    assertFalse(foreign.blocking().findings().isEmpty());
    assertTrue(
        foreign.diagnostics().stream()
            .noneMatch(item -> item.finding().code().text().equals("AE2530")));
    assertEquals(List.of("ring", "peal"), completion(foreign, "other.peal"));
    assertEquals(
        List.of(),
        new EditorQueries(foreign)
            .completion(DESIGN, offset(foreign, "other.peal") + "other.p".length()));
  }

  @Test
  void anOpenWarningAllowsASolveAndAPlanWithoutWritingTheFindingIntoThePlan() throws Exception {
    var root = temporary.toRealPath();
    install(root, component("Checked", API), "warning");
    var run = solve(root);
    assertEquals(0, run.status(), run::printed);
    accept(root, run);
    var inputs = StaleRun.inputs(root);
    var editor = planner(root).editor(inputs, Map.of());
    var advice = check(editor, "AE2540", "bright", Finding.Standing.WARNING);
    assertTrue(advice.contains("tune"), advice);
    assertEquals(List.of(), completion(editor, "bright"));
    assertTrue(editor.blocking().findings().isEmpty(), editor::toString);

    var plan = new BuilderSite(root).plan(inputs.snapshot().orElseThrow().digits());
    assertEquals("finished", plan.path("event").asString(), plan::toString);
    var warning = plan.at("/findings/0");
    assertEquals("AE2540", warning.path("code").asString(), plan::toString);
    assertEquals("warning", warning.at("/explanation/standing").asString(), plan::toString);
    var files = CaseFiles.read(root.resolve(".ae-world/plans"));
    assertFalse(files.isEmpty());
    files.forEach((path, bytes) -> {
      var contents = new String(bytes, StandardCharsets.UTF_8);
      assertFalse(contents.contains("AE2540"), path);
      assertFalse(contents.contains("nothing in the scope"), path);
    });
  }

  @Test
  void theSameOpenWordNeedsAnExplicitRequestToWarn() throws Exception {
    var root = temporary.toRealPath();
    install(root, component("Entry", "0.5.32"), "warning");
    var run = solve(root);
    assertEquals(0, run.status(), run::printed);
    assertFalse(run.printed().contains("AE2540"), run::printed);
    accept(root, run);
    var inputs = StaleRun.inputs(root);
    var editor = planner(root).editor(inputs, Map.of());
    assertTrue(
        editor.diagnostics().stream()
            .noneMatch(item -> item.finding().code().text().equals("AE2540")));
    assertEquals(List.of(), completion(editor, "bright"));
    var plan = new BuilderSite(root).plan(inputs.snapshot().orElseThrow().digits());
    assertEquals("finished", plan.path("event").asString(), plan::toString);
    assertFalse(plan.toString().contains("AE2540"), plan::toString);
  }

  @Test
  void aComponentCannotClaimAnOlderLevelForTheNewDeclarations() throws Exception {
    var root = temporary.toRealPath();
    install(root, component("Checked", "0.5.32"), "omitted");
    var run = solve(root);
    assertEquals(1, run.status(), run::printed);
    assertTrue(run.printed().contains("AE80"), run::printed);
    assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
  }

  private static String check(
      EditorResult editor, String code, String word, Finding.Standing standing) throws IOException {
    var matches =
        editor.diagnostics().stream()
            .filter(item -> item.finding().code().text().equals(code))
            .toList();
    assertEquals(1, matches.size(), editor::toString);
    var match = matches.getFirst();
    assertEquals(standing, match.standing());
    var finding = match.finding();
    var place = (Place.Position) finding.place();
    var position = place.line() + ":" + place.column();
    var actual = String.join(" ", code, finding.cause().text(), place.path(), position);
    var expected = CaseFiles.lines(FIXTURES.resolve("findings.txt"));
    assertEquals(
        List.of(actual), expected.stream().filter(line -> line.startsWith(code + " ")).toList());
    var explanation = new Explainer(editor).explain(match);
    int offset = offset(editor, word);
    assertEquals(
        new EditorQuery.Range(DESIGN, offset, offset + word.length()),
        explanation.primary().orElseThrow().range());
    assertTrue(explanation.fixes().isEmpty());
    return explanation.summary() + " " + explanation.steps();
  }

  private static List<String> completion(EditorResult editor, String word) {
    return new EditorQueries(editor)
        .completion(DESIGN, offset(editor, word)).stream()
            .map(EditorQuery.Completion::label)
            .toList();
  }

  private static int offset(EditorResult editor, String word) {
    return new String(editor.sources().get(DESIGN).bytes(), StandardCharsets.UTF_8).indexOf(word);
  }
}

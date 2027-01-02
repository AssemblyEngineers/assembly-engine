package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Formatter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// The same syntax refusal through each command, including the original file and the offered edit.
class TerminalFindingsConformanceTest {
  private static final Path CASES = StopSubjectSite.FIXTURES.resolve("terminal-findings");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String FILE = "bay/pulse.ae";
  private static final List<List<String>> COMMANDS =
      List.of(
          List.of("fmt", "--check"),
          List.of("fix"),
          List.of(
              "plan",
              "--assembly",
              "bay",
              "--snapshot",
              StopSubjectSite.SNAPSHOT,
              "--registry",
              StopSubjectSite.REGISTRY),
          List.of("solve", "--assembly", "bay", "--stale"));

  @TempDir Path root;

  @BeforeEach
  void world() throws IOException {
    WorkerListFixtures.world(root, "min = [0,0,0] max = [15,15,15]", "");
    StopSubjectSite.installStored(root);
    Files.copy(CASES.resolve("pulse.ae"), root.resolve(FILE));
  }

  @Test
  void catalogCommandsSelectTheAssemblyBeforeCheckingTheInputs() {
    for (String code : List.of("AE8017", "AE8029", "AE5260", "AE8003", "AE8027")) {
      String example = Catalog.find(code).orElseThrow().example().strip();
      assertTrue(example.contains("--assembly bay"), example);
      var command = List.of(example.substring("ae ".length()).split(" "));
      var result = invoke(command, "");
      assertTrue(
          result.status() == ExitCode.REFUSED.status()
              || result.status() == ExitCode.FINISHED.status(),
          example + " " + result.printed());
      assertEquals("", result.err(), example);
    }
  }

  @Test
  void aMisplacedSolverStoreIsRelativeToTheSelectedAssembly() throws IOException {
    installPulse();
    Path legacy = root.resolve("bay/.ae/stores/fixture.pulses");
    Files.createDirectories(legacy);
    var command =
        List.of(
            "solve",
            "tick",
            "--assembly",
            "bay",
            "--component",
            "fixture.pulses",
            "--solver",
            "pace");
    var finding = finding(run(command, "--json"));
    assertEquals("AE8027", finding.get("code").asString());
    assertEquals(
        "Move .ae/stores/fixture.pulses/ to data/stores/fixture.pulses/ by hand.",
        finding.get("message").asString());
    assertTrue(finding.at("/explanation/steps/0/text").asString().contains("assembly"));
    assertTrue(Files.isDirectory(legacy));
    assertFalse(Files.exists(root.resolve("bay/data/stores/fixture.pulses")));
  }

  @Test
  void receiptRecoveryNamesTheWorldHistoryAndKeepsLaterReceipts() {
    var result = invoke(List.of("explain", "AE6008"), "");
    assertEquals(ExitCode.FINISHED.status(), result.status(), result.printed());
    String remedy =
        result.out().lines().filter(line -> line.startsWith("remedy: ")).findFirst().orElseThrow();
    assertTrue(remedy.contains("world"), remedy);
    assertTrue(remedy.contains(".ae-world/history/entries"), remedy);
    assertTrue(remedy.contains("Never delete or edit a receipt."), remedy);
    assertTrue(remedy.contains("every receipt after it"), remedy);
    assertFalse(remedy.contains("site"), remedy);
  }

  @Test
  void identicalSelectorsRetainTheInputAndTheChecksThatActuallyRan() throws IOException {
    String missing = "0".repeat(64);
    var command =
        List.of("plan", "--assembly", "bay", "--snapshot", missing, "--registry", missing);
    var full = run(command, "").out();
    var headings =
        List.of(
            "error[AE8003]: No stored snapshot has a digest that starts with `" + missing + "`.",
            "error[AE8003]: No stored registry dump has a digest that starts with `"
                + missing
                + "`.");
    assertEquals(headings, run(command, "--short").out().lines().toList());
    assertEquals(headings, full.lines().filter(line -> line.startsWith("error[")).toList());
    assertTrue(full.contains("ae fetch snapshot"), full);
    assertTrue(full.contains("ae fetch registry"), full);
    var event = JSON.readTree(run(command, "--json").out().lines().toList().getLast());
    var findings = event.get("findings");
    assertEquals(2, findings.size());
    for (int index = 0; index < 2; index++) {
      var item = findings.get(index);
      assertEquals(
          "The stored file " + missing + " cannot be used: unknown.",
          item.get("message").asString());
      assertEquals(
          headings.get(index), "error[AE8003]: " + item.at("/explanation/summary").asString());
      String detail = item.at("/explanation/details/0").asString();
      assertTrue(detail.contains("stopped before checking the design files"), detail);
      assertFalse(detail.contains("bound and checked"), detail);
    }
    var engine = WorldSolverFixture.jobs(root).engine();
    var selected = Optional.of(new DigestPrefix(missing));
    var editor = engine.compileForEditor(new EditorInputs(selected, selected), Map.of());
    var explanations = engine.editorExplanations(editor);
    assertEquals(headings.getFirst(), "error[AE8003]: " + explanations.get(0).summary());
    assertEquals(headings.getLast(), "error[AE8003]: " + explanations.get(1).summary());
    assertTrue(
        explanations.getFirst().details().getFirst().contains("source checks found problems"));
  }

  /// Give the assembly and a locked library independent files with the same local spelling.
  private void installDataFiles() throws IOException {
    WorkerListFixtures.world(root, "min = [0,0,0] max = [15,15,15]", "\"fixture.pulses\"");
    Path kinds =
        Files.writeString(
            root.resolve("kinds.txt"),
            "component fixture.pulses\nkind pulse\nmember file DATA_FILE required\n");
    Path libraries = Files.writeString(root.resolve("libraries.txt"), "fixture.halls halls\n");
    Path data = Files.createDirectories(root.resolve(".ae-world/libraries/halls/data"));
    Files.writeString(data.resolve("beams.txt"), "beam\n");
    KindsComponents.write(root, kinds, libraries);
    Path local = Files.createDirectories(root.resolve("bay/data"));
    Files.writeString(local.resolve("beams.txt"), "local beam\n");
  }

  @Test
  void planAndEditorOfferTheSameCorrectionForALibraryFile() throws IOException {
    installDataFiles();
    String source = "pulse tick { file = \"fixture.halls:beans.txt\" }\n";
    Files.writeString(root.resolve(FILE), source);
    var command = COMMANDS.get(2);
    var item = finding(run(command, "--json"));
    assertEquals("AE2340", item.get("code").asString());
    assertEquals(
        "The data file fixture.halls:beans.txt cannot be used: missing.",
        item.get("message").asString());
    assertEquals(editor("AE2340"), item.get("explanation"));
    assertEquals(
        "\"fixture.halls:beams.txt\"", item.at("/explanation/fixes/0/edits/0/text").asString());
    assertEquals(source.stripTrailing().replace("beans", "beams"), editedLine(item));
    for (var mode : List.of("", "--short")) {
      var output = run(command, mode).out();
      assertTrue(output.contains("Did you mean `beams.txt`"), output);
    }
    assertEquals(source, Files.readString(root.resolve(FILE)));
  }

  @Test
  void anAssemblyFileCorrectionResolvesFromTheMembersOwnDataDirectory() throws IOException {
    installDataFiles();
    String source = "pulse tick { file = \"beans.txt\" }\n";
    Files.writeString(root.resolve(FILE), source);
    var command = COMMANDS.get(2);
    var item = finding(run(command, "--json"));
    assertEquals("AE2340", item.get("code").asString());
    assertEquals(
        "The data file beans.txt cannot be used: missing.", item.get("message").asString());
    var explanation = item.get("explanation");
    assertEquals(editor("AE2340"), explanation);
    assertEquals("data_files", explanation.at("/facts/1/name").asString());
    assertEquals("beams.txt", explanation.at("/facts/1/value").asString());
    assertTrue(explanation.at("/fixes/0/preferred").asBoolean());
    assertEquals("\"beams.txt\"", explanation.at("/fixes/0/edits/0/text").asString());
    assertEquals(item, finding(run(command, "--json", "--fix-confidence")));
    for (var mode : List.of("", "--short")) {
      var output = run(command, mode).out();
      assertTrue(output.contains("Did you mean `beams.txt`"), output);
    }
    assertEquals(source, Files.readString(root.resolve(FILE)));
    Files.writeString(root.resolve(FILE), editedLine(item) + "\n");
    assertTrue(compileEditor(WorldSolverFixture.jobs(root).engine()).diagnostics().isEmpty());
    var plan = invoke(command, "--json");
    assertEquals(0, plan.status(), plan::printed);
    assertEquals(
        "finished", JSON.readTree(plan.out().lines().toList().getLast()).get("event").asString());
  }

  @Test
  void onlyPathsTheMemberAcceptsCompeteForAnAssemblyCorrection() throws IOException {
    installDataFiles();
    Files.writeString(root.resolve("bay/data/stone-s.txt"), "stone\n");
    Files.writeString(root.resolve("bay/data/beam-s.txt"), "beam\n");
    var command = COMMANDS.get(2);
    for (String path : List.of("stone_s.txt", "beam_s.txt")) {
      String source = "pulse tick { file = \"" + path + "\" }\n";
      Files.writeString(root.resolve(FILE), source);
      var item = finding(run(command, "--json"));
      assertEquals("AE2340", item.get("code").asString());
      var explanation = item.get("explanation");
      assertEquals(editor("AE2340"), explanation);
      assertEquals("beams.txt", explanation.at("/facts/1/value").asString());
      if (path.equals("stone_s.txt")) {
        assertTrue(explanation.get("fixes").isEmpty());
        assertFalse(run(command, "--short").out().contains("Did you mean"));
      } else {
        assertEquals("\"beams.txt\"", explanation.at("/fixes/0/edits/0/text").asString());
        assertEquals("pulse tick { file = \"beams.txt\" }", editedLine(item));
        assertTrue(run(command, "--short").out().contains("Did you mean `beams.txt`"));
      }
      assertFalse(run(command, "").out().contains(path.replace('_', '-')));
      assertEquals(source, Files.readString(root.resolve(FILE)));
    }
  }

  @Test
  void aWorldRelativeSpellingCannotOfferAnInvalidAssemblyEdit() throws IOException {
    installDataFiles();
    String source = "pulse tick { file = \"bay/data/beans.txt\" }\n";
    Files.writeString(root.resolve(FILE), source);
    var command = COMMANDS.get(2);
    var item = finding(run(command, "--json"));
    assertEquals("AE2340", item.get("code").asString());
    var explanation = item.get("explanation");
    assertEquals(editor("AE2340"), explanation);
    assertEquals("beams.txt", explanation.at("/facts/1/value").asString());
    assertTrue(explanation.get("fixes").isEmpty());
    for (var mode : List.of("", "--short")) {
      var output = run(command, mode).out();
      assertFalse(output.contains("bay/data/beams.txt"), output);
    }
    assertEquals(source, Files.readString(root.resolve(FILE)));
  }

  @Test
  void aBlockedPlanCarriesTheRuleText() throws IOException {
    installPulse();
    var expected = JSON.readTree(expected("component.json")).get("rule");
    var editor = editor("AE4360");
    for (var mode : List.of("", "--short", "--json")) {
      var run = invoke(COMMANDS.get(2), mode);
      assertEquals(ExitCode.FINISHED.status(), run.status(), run.out() + run.err());
      assertTrue(run.out().contains(expected.get("message").asString()), run.out());
      if (mode.equals("--json")) {
        var finding = JSON.readTree(run.out().lines().toList().getLast()).at("/findings/0");
        assertEquals(expected.get("message"), finding.get("message"));
        assertEquals(expected.get("code"), finding.get("code"));
        assertEquals(expected.get("cause"), finding.get("cause"));
        assertEquals(expected.get("message"), finding.at("/explanation/summary"));
        assertEquals(editor, finding.get("explanation"));
      } else {
        assertTrue(run.out().contains("error[AE4360]"), run.out());
        assertTrue(run.out().contains("planned: "), run.out());
      }
    }
  }

  @Test
  void stoppedJobRetainsTheReasonAndTheReport() throws IOException {
    installPulse();
    var expected = JSON.readTree(expected("component.json")).get("stop");
    var command = List.of("solve", "bay.tick", "--component", "fixture.pulses", "--solver", "pace");
    for (var mode : List.of("", "--short", "--json")) {
      var run = run(command, mode);
      assertTrue(run.out().contains(expected.get("reason").asString()), run.out());
      if (mode.equals("--json")) {
        var event = JSON.readTree(run.out().lines().toList().getLast());
        var finding = event.at("/findings/0");
        assertEquals(expected.get("code"), finding.get("code"));
        assertEquals(expected.get("cause"), finding.get("cause"));
        assertEquals(
            expected.get("message").asString().replace("tick", "bay.tick"),
            finding.get("message").asString());
        var stop = event.at("/result/report/stops/0");
        var primary = finding.at("/explanation/primary");
        assertEquals(FILE, primary.path("path").asString());
        assertEquals("[1,21]", primary.path("start").toString());
        assertEquals("[1,22]", primary.path("end").toString());
        assertEquals(stop.get("reason"), primary.get("message"));
        assertTrue(finding.path("line").isMissingNode());
        assertTrue(finding.path("column").isMissingNode());
        assertEquals(expected.get("reason"), stop.get("reason"));
        assertEquals(expected.get("box"), stop.get("box"));
        assertEquals(expected.get("subject").get("member"), stop.at("/subject/member"));
        String job = event.at("/result/job").asString();
        assertEquals(
            event.get("result"), JSON.readTree(Files.readString(root.resolve(JobLines.path(job)))));
      } else {
        String location = mode.isEmpty() ? "" : " at bay/pulse.ae:1:21";
        String heading =
            "error[AE8026]"
                + location
                + ": The solve for bay.tick cannot finish: the solver stopped.";
        if (mode.isEmpty()) {
          assertTrue(
              run.out().contains(" --> bay/pulse.ae:1:21: " + expected.get("reason").asString()));
        }
        assertEquals(heading, run.out().lines().toList().get(1));
        assertTrue(run.out().contains("The pulse could not be placed."), run.out());
        assertTrue(run.out().contains("2 4 6 to 3 4 6"), run.out());
        assertTrue(run.out().contains("tick.rate"), run.out());
        String result = run.out().lines().findFirst().orElseThrow().substring("result: ".length());
        String job = JSON.readTree(result).get("job").asString();
        String path = JobLines.path(job);
        assertTrue(
            run.out().contains("stopped: bay.tick, job " + job + ", result in " + path), run.out());
        assertEquals(result + "\n", Files.readString(root.resolve(path)));
      }
    }
  }

  @Test
  void aStoppedStaleSolveLocatesTheReportedField(@TempDir Path directory) throws Exception {
    var site = StopSubjectSite.install(directory.resolve("stale"), JSON.createObjectNode());
    Files.writeString(
        site.root().resolve("bay/pad.ae"),
        """
        platform pad {
          rows = [{ base = 1 level = 8 }]
          pulse first { level = 8 }
        }
        """);
    var stops =
        JSON.readTree(
            """
            [{"reason":"Check the level","box":{"min":[0,0,0],"max":[0,0,0]},
              "subject":{"element":"pad","member":"rows","row":0,"field":"level"}}]
            """);
    var empty = JSON.createArrayNode();
    site.solve("", "Cannot settle", stops, empty, empty, StopSubjectSite.Release.IMMEDIATE);
    var run = StaleRun.run(site.root(), Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(ExitCode.REFUSED, run.exit(), run.out());
    var event = JSON.readTree(run.out().lines().toList().getLast());
    var primary = event.at("/findings/0/explanation/primary");
    assertEquals("bay/pad.ae", primary.path("path").asString(), run.out());
    assertEquals("[2,30]", primary.path("start").toString());
    assertEquals("[2,31]", primary.path("end").toString());
    assertEquals(event.at("/result/report/stops/0/reason"), primary.get("message"));
  }

  /// Give this case one synthetic component, with no external registry or solver service.
  private void installPulse() throws IOException {
    StopSubjectSite.installComponent(root, "fixture.pulses");
    WorkerListFixtures.world(root, "min = [0,0,0] max = [15,15,15]", "\"fixture.pulses\"");
    Files.writeString(root.resolve(FILE), "pulse tick { rate = 4 }\n");
  }

  @Test
  void groupsAllWrittenNamesAcrossFilesAndExcludesDescriptiveBlocks() throws IOException {
    installPulse();
    Files.writeString(root.resolve(FILE), "pulse bay.amber { rate = 4 }\n");
    Files.writeString(
        root.resolve("bay/second.ae"),
        """
        view amber { look = top box = { min = [0,0,0] max = [1,1,1] } }
        protection amber { box = { min = [0,0,0] max = [1,1,1] } }
        owns amber { roles = ["core:base"] }
        """);
    var command = COMMANDS.get(2);
    var item = finding(run(command, "--json"));
    assertEquals("AE2005", item.path("code").asString());
    assertEquals("bay.amber", item.path("name").asString());
    var explanation = item.path("explanation");
    assertEquals(editor("AE2005"), explanation);
    assertEquals("[1,7]", explanation.at("/primary/start").toString());
    assertEquals("[1,16]", explanation.at("/primary/end").toString());
    assertEquals(
        "This name is used more than once.", explanation.at("/primary/message").asString());
    assertEquals(2, explanation.path("related").size());
    assertEquals("[1,6]", explanation.at("/related/0/start").toString());
    assertEquals("[1,11]", explanation.at("/related/0/end").toString());
    assertEquals("[2,12]", explanation.at("/related/1/start").toString());
    assertEquals("[2,17]", explanation.at("/related/1/end").toString());
    assertTrue(run(command, "").out().contains("^^^^^^^^^"));
    assertTrue(run(command, "--short").out().contains(" at bay/pulse.ae:1:7:"));
  }

  @Test
  void dottedLocalNamesStaySeparateFromQualifiedElements() throws IOException {
    installPulse();
    Files.writeString(
        root.resolve(FILE),
        """
        pulse amber { rate = 4 }
        view amber { look = top box = { min = [0,0,0] max = [1,1,1] } }
        protection bay.amber { box = { min = [0,0,0] max = [1,1,1] } }
        """);
    var event = JSON.readTree(run(COMMANDS.get(2), "--json").out().lines().toList().getLast());
    var findings = event.path("findings");
    assertEquals(2, findings.size());
    assertEquals("AE2005", findings.at("/0/code").asString());
    assertEquals("AE1001", findings.at("/1/code").asString());
    var explanation = findings.at("/0/explanation");
    assertEquals(editor("AE2005"), explanation);
    assertEquals("[1,7]", explanation.at("/primary/start").toString());
    assertEquals("[1,12]", explanation.at("/primary/end").toString());
    assertEquals(1, explanation.path("related").size());
    assertEquals("[2,6]", explanation.at("/related/0/start").toString());
    assertEquals("[2,11]", explanation.at("/related/0/end").toString());
  }

  @Test
  void emptyListsMarkBothBracketsInEachOutput() throws IOException {
    installPulse();
    Files.writeString(
        root.resolve(FILE),
        """
        pulse tick { rate = 4 }
        owns tick {
          roles = []
        }
        protection guard {
          box = { min = [0,0,0] max = [1,1,1] }
          allows = []
        }
        """);
    var command = COMMANDS.get(2);
    var event = JSON.readTree(run(command, "--json").out().lines().toList().getLast());
    var findings = event.path("findings");
    assertEquals(2, findings.size());
    for (var item : findings) {
      var explanation = item.path("explanation");
      assertEquals(editor(item.path("code").asString()), explanation);
      var primary = explanation.path("primary");
      boolean roles = item.path("code").asString().equals("AE2320");
      assertEquals(roles ? "[3,11]" : "[7,12]", primary.path("start").toString());
      assertEquals(roles ? "[3,13]" : "[7,14]", primary.path("end").toString());
    }
    String full = run(command, "").out();
    assertEquals(2, full.lines().filter(line -> line.endsWith("^^")).count(), full);
    String shortText = run(command, "--short").out();
    assertTrue(shortText.contains(" at bay/pulse.ae:3:11:"), shortText);
    assertTrue(shortText.contains(" at bay/pulse.ae:7:12:"), shortText);
  }

  @Test
  void sameFindingInAllFormsForCommandsThatReportTheColon() throws IOException {
    var editor = editor("AE1001");
    for (var command : COMMANDS) {
      // A lone colon is repairable by fix. Its mixed refusal is checked below.
      if (command.getFirst().equals("fix")) continue;
      assertEquals(expected("full.txt"), run(command, "").out(), command.toString());
      assertEquals(expected("short.txt"), run(command, "--short").out(), command.toString());
      var finding = finding(run(command, "--json"));
      assertEquals(JSON.readTree(expected("finding.json")), finding, command.toString());
      assertEquals(editor, finding.get("explanation"), command.toString());
      assertEquals(
          Files.readString(CASES.resolve("pulse.ae")), Files.readString(root.resolve(FILE)));
      assertEquals("  rate= 4", editedLine(finding));
    }
  }

  @Test
  void closingBraceAdviceNamesTheLineButFixLeavesTheFileAlone() throws IOException {
    var source =
        Files.readString(StopSubjectSite.FIXTURES.resolve("syntax-recovery/inner-brace.ae"));
    Files.writeString(root.resolve(FILE), source);
    var fix = List.of("fix");
    var text = run(fix, "").out();
    assertTrue(text.contains("Add a closing `}` at the end of line 2."), text);
    var finding = finding(run(fix, "--json"));
    assertEquals("unexpected_end", finding.path("cause").asString());
    assertTrue(finding.at("/explanation/fixes").isEmpty());
    assertEquals(source, Files.readString(root.resolve(FILE)));
  }

  @Test
  void confidenceIsOptionalAndBelongsToEachTestedEdit() throws IOException {
    Files.writeString(root.resolve("bay/other.ae"), "pulse other { rates = [1 2, 3] }\n");
    for (var command : COMMANDS) {
      var plain = run(command, "--json").out().lines().toList();
      var optedIn = run(command, "--json", "--fix-confidence").out().lines().toList();
      assertEquals(plain.size(), optedIn.size());
      assertEquals(plain.subList(0, plain.size() - 1), optedIn.subList(0, optedIn.size() - 1));
      var expected = JSON.readTree(plain.getLast());
      var findings = expected.path("findings");
      assertEquals(2, findings.size(), command.toString());
      for (var item : findings) {
        var fix = assertInstanceOf(ObjectNode.class, item.at("/explanation/fixes/0"));
        assertFalse(fix.has("sure"));
        boolean colon = item.path("path").asString().equals(FILE);
        assertEquals(colon, fix.path("preferred").asBoolean());
        fix.put("sure", colon ? "certain" : "likely");
      }
      assertEquals(expected, JSON.readTree(optedIn.getLast()), command.toString());
      String full = run(command, "").out();
      assertTrue(full.contains("= help: Certain fix."), full);
      assertTrue(full.contains("= help: Likely fix. Check before applying."), full);
      assertEquals(2, run(command, "--short").out().lines().count());
      assertEquals(
          Files.readString(CASES.resolve("pulse.ae")), Files.readString(root.resolve(FILE)));
    }
  }

  @Test
  void confidenceDoesNotCarryOverToTheNextFinding() throws IOException {
    Files.writeString(root.resolve("bay/second.ae"), "pulse second { rate = }\n");
    var command = COMMANDS.get(2);
    var plain = JSON.readTree(run(command, "--json").out().lines().toList().getLast());
    var optedIn =
        JSON.readTree(run(command, "--json", "--fix-confidence").out().lines().toList().getLast());
    assertEquals(2, plain.path("findings").size());
    assertEquals("certain", optedIn.at("/findings/0/explanation/fixes/0/sure").asString());
    assertTrue(plain.at("/findings/1/explanation/fixes").isEmpty());
    assertEquals(plain.at("/findings/1"), optedIn.at("/findings/1"));
  }

  @Test
  void editsUseCodePointsAndMarksUseDisplayColumns() throws IOException {
    checkSeparator("\tlabel = \"界😀\" rate: 4", "\r\n", 19, "\\tlabel = \"界😀\" rate: 4", 21);
    checkSeparator(
        " ".repeat(140) + "rate: 4", "\n", 145, "..." + " ".repeat(110) + "rate: 4", 117);
  }

  /// Reapply each edit to the original, preserving the line endings and lack of a final LF.
  private void checkSeparator(String line, String ending, int column, String display, int offset)
      throws IOException {
    String original = "pulse tick {" + ending + line + ending + "}";
    Files.writeString(root.resolve(FILE), original);
    var command = COMMANDS.getFirst();
    var finding = finding(run(command, "--json"));
    assertEquals(column, finding.path("column").asInt());
    assertEquals(line, finding.at("/explanation/source").asString());
    assertEquals(line.replace("rate:", "rate="), editedLine(finding));
    String repaired = original.replace(line, editedLine(finding));
    assertInstanceOf(
        Outcome.Done.class,
        Formatter.formatDesign(FILE, repaired.getBytes(StandardCharsets.UTF_8)));
    String output = run(command, "").out();
    assertTrue(output.contains("2 | " + display + "\n  | " + " ".repeat(offset) + "^\n"), output);
    assertEquals(original, Files.readString(root.resolve(FILE)));
  }

  /// Apply the recorded edit to a copy of the original line, counting code points.
  private static String editedLine(JsonNode finding) {
    var edit = finding.at("/explanation/fixes/0/edits/0");
    String line = finding.at("/explanation/source").asString();
    int start = line.offsetByCodePoints(0, edit.at("/start/1").asInt() - 1);
    int end = line.offsetByCodePoints(0, edit.at("/end/1").asInt() - 1);
    return line.substring(0, start) + edit.path("text").asString() + line.substring(end);
  }

  /// Check the same selected inputs through the editor's independent compile.
  private static EditorResult compileEditor(Engine engine) throws IOException {
    var inputs =
        new EditorInputs(
            Optional.of(new DigestPrefix(StopSubjectSite.SNAPSHOT)),
            Optional.of(new DigestPrefix(StopSubjectSite.REGISTRY)));
    return engine.compileForEditor(inputs, Map.of());
  }

  /// The CLI must supply the same explanation and line, including each edit, without rereading or
  /// recompiling during its own rendering.
  private JsonNode editor(String code) throws IOException {
    var engine = WorldSolverFixture.jobs(root).engine();
    var result = compileEditor(engine);
    var context = new FindingContext(result);
    var explanation =
        engine.editorExplanations(result).stream()
            .filter(item -> item.finding().code().text().equals(code))
            .findFirst()
            .orElseThrow();
    var point = explanation.finding().place();
    var source =
        point instanceof org.assemblyengine.engine.core.Place.Position at
            ? context.line(at.path(), at.line())
            : Optional.<String>empty();
    var explained =
        new TerminalFindings.Explained(
            context, explanation, context.standing(explanation.finding()).text(), source);
    return JSON.readTree(
        org.assemblyengine.canonical.json.CanonicalJson.write(TerminalJson.of(explained)));
  }

  @Test
  void findingOptionsAreGlobalAndRequireCompatibleModes() {
    for (var command : COMMANDS) {
      String word = command.getFirst();
      String help = CaseFiles.run(List.of(word, "--help"), root).out();
      assertTrue(help.contains("--short"));
      assertTrue(help.contains("--json --fix-confidence"));
      assertTrue(help.contains("certain or likely"));
      for (var invalid :
          List.of(
              List.of("--short", "--short", word),
              List.of("--json", "--short", word),
              List.of("--short", "--json", word),
              List.of("--short=true", word),
              List.of(word, "--short"),
              List.of("--fix-confidence", word),
              List.of("--short", "--fix-confidence", word),
              List.of("--json", "--fix-confidence", "--fix-confidence", word),
              List.of("--json", "--fix-confidence=true", word),
              List.of("--json", word, "--fix-confidence"))) {
        var run = CaseFiles.run(invalid, root);
        assertEquals(ExitCode.USAGE.status(), run.status(), invalid.toString());
        assertTrue(run.out().isEmpty());
        assertFalse(run.err().isEmpty());
      }
    }
  }

  private static String expected(String file) throws IOException {
    return Files.readString(CASES.resolve(file)).replace("pulse.ae", FILE);
  }

  private CaseFiles.Run run(List<String> command, String... modes) {
    var run = invoke(command, modes);
    assertEquals(ExitCode.REFUSED.status(), run.status(), command + " " + run.out() + run.err());
    assertEquals("", run.err());
    return run;
  }

  private CaseFiles.Run invoke(List<String> command, String... modes) {
    var args = new ArrayList<String>();
    for (String mode : modes) {
      if (!mode.isEmpty()) args.add(mode);
    }
    args.addAll(command);
    return CaseFiles.run(args, root);
  }

  private static JsonNode finding(CaseFiles.Run run) {
    var last = JSON.readTree(run.out().lines().toList().getLast());
    assertEquals("refused", last.get("event").asString());
    assertEquals(1, last.get("findings").size());
    return last.at("/findings/0");
  }
}

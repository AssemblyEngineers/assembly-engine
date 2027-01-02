package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCatalog;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceRange;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// Check the generated words of every supported finding with controlled names and no source.
/// Machine values and structural JSON keys can legitimately contain the same spellings.
class TerminalProseTest {
  private static final Pattern WORD = Pattern.compile("\\S+", Pattern.UNICODE_CHARACTER_CLASS);
  private static final String HELP = "  = help: ";

  private static final Pattern CAUSES =
      Pattern.compile(
          Stream.of(Code.values())
              .flatMap(code -> code.causes().stream())
              .map(Cause::text)
              .filter(word -> word.contains("_"))
              .distinct()
              .collect(Collectors.joining("|", "\\b(?:", ")\\b")));

  @Test
  void eachCatalogPairHasReadableProse() {
    for (var code : Code.values()) {
      for (var cause : code.causes()) {
        // A new run exposes every step, including those shared by several causes.
        var terminal = new TerminalFindings();
        Finding finding =
            code.template().contains("{name}")
                    || code.template().contains("{type}")
                    || code.template().contains("{member}")
                ? new Finding.Named(code, cause, Place.NONE, "sample")
                : new Finding.Plain(code, cause, Place.NONE);
        String full = terminal.text(finding, Rendering.TEXT);
        check(full);
        checkHelpLength(full);
        check(terminal.text(finding, Rendering.SHORT));
        var explanation = explanation(terminal, finding);
        check(new String(CanonicalJson.write(explanation), StandardCharsets.UTF_8));
        assertEquals(
            Finding.Standing.of(finding, Set.of()).text(),
            ((JsonString) explanation.members().get("standing")).value());
      }
    }
  }

  /// The limit covers the printed instruction and any example together.
  private static void checkHelpLength(String output) {
    for (String line : output.lines().filter(line -> line.startsWith(HELP)).toList()) {
      assertTrue(WORD.matcher(line.substring(HELP.length())).results().count() <= 60, line);
    }
  }

  @Test
  void rejectsTheSixtyFirstWord() {
    String line = HELP + "word ".repeat(60);
    checkHelpLength(line);
    assertThrows(AssertionError.class, () -> checkHelpLength(line + "example"));
  }

  @Test
  void templateHelpAndRelatedPlacesUseTheSameCapturedFindingInEachForm() {
    var terminal = new TerminalFindings();
    terminal.capture(
        FindingContext.sources(
            Map.of(
                "call.ae", "glint amber = dot(at = soft)".getBytes(StandardCharsets.UTF_8),
                "base.ae",
                    "template glint dot(at) { points = [$at] }".getBytes(StandardCharsets.UTF_8))));
    var start = new Place.Position("call.ae", 1, 24);
    String message = "The instance `amber` gives `at` a word, but `dot` needs a position.";
    String advice = "Write three integers in brackets.";
    var finding =
        new Finding.Plain(
            Code.TEMPLATE_VALUE,
            Cause.WRONG_TYPE,
            start,
            message,
            "",
            List.of(
                new Origin(
                    "Argument", new SourceRange(start, new Place.Position("call.ae", 1, 28))),
                new Origin(
                    "Use",
                    new SourceRange(
                        new Place.Position("base.ae", 1, 36),
                        new Place.Position("base.ae", 1, 39)))),
            advice);
    String full = terminal.text(finding, Rendering.TEXT);
    assertTrue(full.contains("call.ae:1:24"), full);
    assertTrue(full.contains("base.ae:1:36"), full);
    assertTrue(full.contains("^^^^") && full.contains("---"), full);
    assertTrue(full.endsWith(HELP + advice + "\n"), full);
    assertEquals(
        "error[AE2705] at call.ae:1:24: " + message + "\n",
        terminal.text(finding, Rendering.SHORT));
    var fields = explanation(terminal, finding).members();
    assertEquals(new JsonString(message), fields.get("summary"));
    var steps = (JsonArray) fields.get("steps");
    assertEquals(
        new JsonString(advice), ((JsonObject) steps.elements().getFirst()).members().get("text"));
    var related = (JsonArray) fields.get("related");
    assertEquals(
        new JsonString("base.ae"),
        ((JsonObject) related.elements().getFirst()).members().get("path"));
  }

  @Test
  void allSixCodesHaveAnInstructionForEveryCause() {
    for (Code code :
        List.of(
            Code.LOWERING,
            Code.CONFLICT,
            Code.PHYSICAL_COMPONENT,
            Code.PLAN_CELLS,
            Code.PLAN_UNCHANGED,
            Code.PLAN_UNDESCRIBED)) {
      for (Cause cause : code.causes()) {
        var finding = new Finding.Named(code, cause, Place.NONE, "sample");
        String step = FindingCatalog.step(code, cause).orElseThrow();
        String full = new TerminalFindings().text(finding, Rendering.TEXT);
        assertTrue(full.contains(HELP + step + "\n"), full);
      }
    }
  }

  @Test
  void aRepeatedLocalNamePointsToTheDefinitions() {
    var finding = new Finding.Named(Code.LOCAL_NAME, Cause.DUPLICATE_NAME, Place.NONE, "sample");
    String full = new TerminalFindings().text(finding, Rendering.TEXT);
    assertEquals(
        List.of(
            HELP
                + "Rename the repeated definitions so each name is unique in its scope. "
                + "For nested blocks, check the full names joined with underscores. "
                + "Update any references."),
        full.lines().filter(line -> line.startsWith(HELP)).toList());
  }

  @Test
  void aMissingCauseStepPointsToTheCode() {
    var finding = new Finding.Named(Code.PLAN_APPLY, Cause.EMPTY, Place.NONE, "sample");
    String full = new TerminalFindings().text(finding, Rendering.TEXT);
    assertEquals(
        List.of(HELP + "See ae explain AE5002 for the next step."),
        full.lines().filter(line -> line.startsWith(HELP)).toList());
  }

  @Test
  void usageFallsBackButSolverAdviceTakesPriority() {
    var terminal = new TerminalFindings();
    var usage = new Finding.Plain(Code.COMMAND_LINE, Cause.MISSING_COMMAND, Place.NONE);
    var solve = new Finding.Named(Code.SOLVE, Cause.STOPPED, Place.NONE, "sample");
    var stale = new Finding.Named(Code.STALE_SOLVE, Cause.CYCLE, Place.NONE, "sample");
    assertTrue(terminal.text(usage, Rendering.TEXT).contains(HELP + "See ae explain AE1003"));
    assertFalse(terminal.text(solve, Rendering.SHORT).contains(HELP));
    assertTrue(terminal.text(solve, Rendering.TEXT).contains(HELP + "Read the report"));
    assertTrue(terminal.text(stale, Rendering.TEXT).contains(HELP + "Break the loop"));
  }

  @Test
  void sameInstructionPrintsOnceEvenAcrossCapturesButEveryFindingKeepsItsStep() {
    var first = new Finding.Named(Code.PLAN_CELLS, Cause.LONE_HALF, Place.NONE, "first");
    var second = new Finding.Named(Code.PLAN_CELLS, Cause.LONE_HALF, Place.NONE, "second");
    var other = new Finding.Named(Code.PLAN_CELLS, Cause.PROTECTED, Place.NONE, "third");
    var terminal = new TerminalFindings();
    String initial = terminal.text(first, Rendering.TEXT);
    assertTrue(initial.contains(HELP + "Use an even height"), initial);
    assertFalse(initial.contains("registry dump lists"), initial);
    assertTrue(terminal.text(other, Rendering.TEXT).contains(HELP + "Move the element"));
    terminal.capture(FindingContext.sources(Map.of()));
    String repeated = terminal.text(second, Rendering.TEXT);
    assertTrue(repeated.startsWith("error[AE5001]: "), repeated);
    assertTrue(repeated.contains("second"), repeated);
    assertFalse(repeated.contains(HELP), repeated);
    assertEquals(initial, new TerminalFindings().text(first, Rendering.TEXT));
    var event = new Event.Refused(List.of(first, second, other));
    var encoded = (JsonObject) terminal.addTo(event, EventJson.of(event));
    var findings = ((JsonArray) encoded.members().get("findings")).elements();
    assertEquals(3, findings.size());
    var steps =
        findings.stream()
            .map(item -> {
              var original = (JsonObject) item;
              var explanation = (JsonObject) original.members().get("explanation");
              return assertInstanceOf(JsonArray.class, explanation.members().get("steps"));
            })
            .toList();
    assertFalse(steps.getFirst().elements().isEmpty());
    assertEquals(steps.getFirst(), steps.get(1));
    assertFalse(steps.getFirst().equals(steps.getLast()));
  }

  @Test
  void distinguishesLeakedCauseFromLiteralName() {
    assertThrows(AssertionError.class, () -> check("The name is undefined_name."));
    var terminal = new TerminalFindings();
    var finding =
        new Finding.Named(Code.SOLVE, Cause.UNKNOWN_ELEMENT, Place.NONE, "undefined_name");
    for (var rendering : List.of(Rendering.TEXT, Rendering.SHORT)) {
      String output = terminal.text(finding, rendering);
      assertTrue(output.contains("undefined_name"));
      check(output.replace("undefined_name", "sample"));
    }
    assertTrue(
        explanation(terminal, finding)
            .members()
            .get("summary")
            .toString()
            .contains("undefined_name"));
  }

  @Test
  void translatesEveryClassRuleButKeepsQuotedEvidenceAndTheMachineMessage() {
    var terminal = new TerminalFindings();
    String evidence = "\"fixture.pulses.unlisted_member; run_dependent in \\\"entry\\\"\"";
    String reason =
        "unlisted_class in "
            + evidence
            + ": \"java.io.File\"; "
            + "unlisted_member in \"fixture.pulses.Entry\": \"java.lang.String.charAt:(I)C\"; "
            + "run_dependent in \"fixture.pulses.Entry\"";
    var finding =
        new Finding.Named(
            Code.LOCK_COMPONENT,
            Cause.UNLISTED_CLASS,
            Place.NONE,
            "fixture.pulses",
            FindingCells.NONE,
            reason);
    assertEquals(
        "The component fixture.pulses cannot be loaded: unlisted_class: " + reason,
        finding.message());
    for (var mode : List.of(Rendering.TEXT, Rendering.SHORT)) {
      String text = terminal.text(finding, mode);
      assertTrue(text.contains(evidence), text);
      assertTrue(text.contains("unlisted member in \"fixture.pulses.Entry\""), text);
      check(text.replace(evidence, "sample"));
    }
    String summary = ((JsonString) explanation(terminal, finding).members().get("summary")).value();
    assertTrue(summary.contains(evidence), summary);
    check(summary.replace(evidence, "sample"));
  }

  @Test
  void translatesTheAspectCauseAndKeepsTheMemberDetailsAndMachineMessage() {
    var terminal = new TerminalFindings();
    String reason = "sample.music:tunable needs a member named pitch of type INTEGER.";
    var finding =
        new Finding.Named(
            Code.REGISTRATION,
            Cause.MISSING_ASPECT_MEMBER,
            Place.NONE,
            "bell",
            FindingCells.NONE,
            reason);
    assertEquals(
        "The component cannot register bell: missing_aspect_member: " + reason, finding.message());
    String summary = "The component cannot register bell: missing aspect member: " + reason;
    String heading = "error[AE8008]: " + summary + "\n";
    String full = terminal.text(finding, Rendering.TEXT);
    assertTrue(full.startsWith(heading), full);
    check(full);
    assertEquals(heading, terminal.text(finding, Rendering.SHORT));
    assertEquals(new JsonString(summary), explanation(terminal, finding).members().get("summary"));
  }

  @Test
  void identifiesTheRequiredComponentInEveryForm() {
    var terminal = new TerminalFindings();
    var finding =
        Finding.Named.unmetRequirement(
            new Place.WholeFile("component.jar"),
            "fixture.pulses",
            "it requires fixture.gears, which the world does not lock, so add that component"
                + " first");
    for (var mode : List.of(Rendering.TEXT, Rendering.SHORT)) {
      assertTrue(
          terminal.text(finding, mode).lines().findFirst().orElseThrow().contains("fixture.gears"));
    }
    assertTrue(
        explanation(terminal, finding)
            .members()
            .get("summary")
            .toString()
            .contains("fixture.gears"));
  }

  @Test
  void reportsDowngradesAndPropagatedWaits() {
    var terminal = new TerminalFindings();
    var conflict = new Finding.Named(Code.CONFLICT, Cause.STRUCTURE, Place.NONE, "deck");
    var waiting = Finding.Named.dependency(Place.NONE, "other", Finding.Propagation.PENDING_SOLVE);
    var empty = FindingContext.sources(Map.of());
    terminal.capture(
        new EditorResult(
            List.of(new EditorResult.Diagnostic(conflict, Finding.Standing.WARNING)),
            empty.sources(),
            empty.registryInputs(),
            empty.inputs(),
            empty.metadata(),
            empty.bound(),
            empty.status()));
    for (var mode : List.of(Rendering.TEXT, Rendering.SHORT)) {
      assertTrue(terminal.text(conflict, mode).startsWith("warning[AE3004]: "));
      assertTrue(terminal.text(waiting, mode).startsWith("pending[AE3003]: "));
    }
    assertEquals(
        new JsonString("warning"), explanation(terminal, conflict).members().get("standing"));
    assertEquals(
        new JsonString("pending"), explanation(terminal, waiting).members().get("standing"));
  }

  @Test
  void machineMessagesAndEvidenceSurvive() {
    var terminal = new TerminalFindings();
    var summaries =
        Map.of(
            "deck",
                "`deck` and another element conflict because they both put a structure part in the"
                    + " same cell.",
            "map.txt", "`map.txt` names `data/map.txt`, which does not exist.",
            "tick", "The solve for tick cannot finish: the solver stopped.");
    for (var entry :
        Map.of(
                new Finding.Named(Code.CONFLICT, Cause.STRUCTURE, Place.NONE, "deck"),
                "The element deck and another element set one cell, and they conflict: structure.",
                new Finding.Named(Code.DATA_FILE, Cause.MISSING, Place.NONE, "map.txt"),
                "The data file map.txt cannot be used: missing.",
                new Finding.Named(Code.SOLVE, Cause.STOPPED, Place.NONE, "tick"),
                "The solve for tick cannot finish: stopped.")
            .entrySet()) {
      var finding = entry.getKey();
      assertEquals(entry.getValue(), finding.message());
      String summary = summaries.get(finding.name());
      String heading = "error[" + finding.code().text() + "]: " + summary + "\n";
      assertTrue(terminal.text(finding, Rendering.TEXT).startsWith(heading));
      assertEquals(heading, terminal.text(finding, Rendering.SHORT));
      var explained = explanation(terminal, finding);
      assertEquals(new JsonString(summary), explained.members().get("summary"));
      assertEquals(new JsonArray(List.of()), explained.members().get("fixes"));
    }
  }

  /// A controlled sample carries no name or source that could contain a cause.
  private static void check(String prose) {
    assertFalse(CAUSES.matcher(prose).find(), prose);
  }

  /// Inspect the additive object alone, keeping the original event fields out of this check.
  private static JsonObject explanation(TerminalFindings terminal, Finding finding) {
    var event = new Event.Refused(List.of(finding));
    var encoded = (JsonObject) terminal.addTo(event, EventJson.of(event));
    var findings = (JsonArray) encoded.members().get("findings");
    var original = (JsonObject) findings.elements().getFirst();
    assertEquals(new JsonString(finding.message()), original.members().get("message"));
    return (JsonObject) original.members().get("explanation");
  }
}

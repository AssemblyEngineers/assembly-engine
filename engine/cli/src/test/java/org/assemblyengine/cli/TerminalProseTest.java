package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// Check the generated words of every supported finding with controlled names and no source.
/// Machine values and structural JSON keys can legitimately contain the same spellings.
class TerminalProseTest {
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
    var terminal = new TerminalFindings();
    for (var code : Code.values()) {
      for (var cause : code.causes()) {
        Finding finding =
            code.template().contains("{name}")
                    || code.template().contains("{type}")
                    || code.template().contains("{member}")
                ? new Finding.Named(code, cause, Place.NONE, "sample")
                : new Finding.Plain(code, cause, Place.NONE);
        check(terminal.text(finding, Rendering.TEXT));
        check(terminal.text(finding, Rendering.SHORT));
        var explanation = explanation(terminal, finding);
        check(new String(CanonicalJson.write(explanation), StandardCharsets.UTF_8));
        assertEquals(
            Finding.Standing.of(finding, Set.of()).text(),
            ((JsonString) explanation.members().get("standing")).value());
      }
    }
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
  void identifiesTheRequiredComponentInEveryForm() {
    var terminal = new TerminalFindings();
    var finding =
        Finding.Named.unmetRequirement(
            new Place.WholeFile("component.jar"),
            "fixture.pulses",
            "it requires fixture.gears, which the world does not lock, so add that component first");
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
                "`deck` and another element conflict because they both put a structure part in the same cell.",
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

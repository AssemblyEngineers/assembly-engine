package org.assemblyengine.cli;

import static org.assemblyengine.cli.SolveGuardConformanceTest.check;
import static org.assemblyengine.cli.SolveGuardConformanceTest.guard;
import static org.assemblyengine.cli.SolveGuardConformanceTest.solve;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

/// A pad and an existing road can build inside the same protection. A future road cannot.
class NewElementProtectionsConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String BOX =
      "protection well { box = { min = [3,1,2] max = [5,1,2] } allows = [target, occupied] }\n";
  private static final String ROAD = "road occupied { at = { min = [3,1,2] max = [3,1,2] } }\n";
  private static final String GUARDS = "guards.ae";
  private static final String SOLVED = "data/solved/target.answer";

  @TempDir Path site;

  @Test
  void anOccupiedCandidateCannotHideABoxOrReserveTheNextName() throws Exception {
    lay("candidate", BOX.replace("target", "candidate"));
    var checkpoint = WorkerListFixtures.checkpoint(site.toRealPath(), QuerySite.inputs());
    var selection = WorkerSolve.select(checkpoint, "fixture.named", new Name("place"), "candidate");
    var problem = assertInstanceOf(WorkerSolve.Selection.Ready.class, selection).solve().problem();
    assertEquals(List.of(), problem.protections());
    assertEquals(1, problem.protectionsForNewElement().size());
    assertFalse(problem.linkEvidence().isPresent());
    var free = new Name("free");
    assertEquals(free, problem.firstUnused(List.of(new Name("occupied"), free)));
    var result = offer("candidate");
    assertEquals("blocked", result.path("report").path("summary").asString());
    accept(result);
    assertEquals(List.of(), findings());
    Files.writeString(
        site.resolve("new.ae"), ROAD.replace("occupied", "free").replace("[3,", "[5,"));
    assertEquals(List.of("AE5001 protected free"), findings());
  }

  @Test
  void changedBoxesInvalidateTheSavedAnswerAndThePendingReview() throws IOException {
    lay("target", "");
    var empty = offer("target");
    accept(empty);
    var pending = offer("target");
    changed(pending, BOX, false);
    var added = solve(site, "--stale").getLast().path("review");
    assertEquals(1, added.size(), added::toString);
    accept(added.get(0));
    var saved = Files.readAllBytes(site.resolve(SOLVED));
    var next = offer("target");
    changed(next, BOX.replace("well", "pool"), false);
    changed(next, BOX.replace("[5,", "[6,"), false);
    changed(next, "", false);
    changed(next, BOX.replace("[target, occupied]", "[occupied]"), true);
    assertEquals(
        JSON.readTree("[[\"well\",[[3,1,2],[5,1,2]]]]"),
        context(saved).path("protectionsForNewElement"));
    assertFalse(context(saved).has("protections"));
    assertArrayEquals(saved, Files.readAllBytes(site.resolve(SOLVED)));
  }

  @Test
  void aSeparateTargetReadStillDependsOnItsAllowance() throws IOException {
    lay("both", BOX.replace("target", "both"));
    accept(offer("both"));
    var before = context(Files.readAllBytes(site.resolve("data/solved/both.answer")));
    assertEquals(JSON.createArrayNode(), before.path("protections"));
    var pending = offer("both");
    Files.writeString(site.resolve(GUARDS), BOX.replace("[target, occupied]", "[occupied]"));
    check(site, List.of(pending), JSON.createObjectNode(), false);
    assertEquals(SolveState.STALE, state("both"));
    accept(offer("both"));
    var after = context(Files.readAllBytes(site.resolve("data/solved/both.answer")));
    assertEquals(before.path("protectionsForNewElement"), after.path("protectionsForNewElement"));
    assertEquals(after.path("protectionsForNewElement"), after.path("protections"));
  }

  @Test
  void aJobCannotOfferAProtectionThatSpoilsItsOwnAnswer() throws IOException {
    lay("spoil", "");
    var event = solve(site, "spoil", "--component", "fixture.named", "--solver", "place").getLast();
    assertEquals("failed", event.path("result").path("outcome").asString(), event::toString);
    assertFalse(Files.exists(site.resolve("data/solved/spoil.answer")));
    assertFalse(Files.readString(site.resolve("pads.ae")).contains("protection"));
  }

  private void lay(String name, String guards) throws IOException {
    var change = JSON.createObjectNode();
    var files = change.putObject("files");
    files.putNull("tunnels.ae");
    files.put("pads.ae", "pad %s { at = { min = [4,1,2] max = [5,1,2] } }\n".formatted(name));
    files.put("roads.ae", ROAD);
    files.put(GUARDS, guards);
    QuerySite.base(QuerySite.NAMED).changed(change).lay(site);
  }

  private JsonNode offer(String name) throws IOException {
    var event = solve(site, name, "--component", "fixture.named", "--solver", "place").getLast();
    assertEquals("finished", event.path("event").asString(), event::toString);
    return event.path("result");
  }

  private void accept(JsonNode result) throws IOException {
    guard(result);
    check(site, List.of(result), JSON.createObjectNode(), true);
    var copy = result.deepCopy();
    var edits = (ArrayNode) copy.path("edit").path("documentChanges");
    edits.remove(edits.size() - 1);
    StaleAcceptance.commit(List.of(new StaleAcceptance.Offer("", copy)));
  }

  private void changed(JsonNode pending, String guards, boolean current) throws IOException {
    var open = JSON.createObjectNode();
    open.putObject(GUARDS).put("version", 1).put("text", guards);
    check(site, List.of(pending), open, current);
    Files.writeString(site.resolve(GUARDS), guards);
    check(site, List.of(pending), JSON.createObjectNode(), current);
    assertEquals(current ? SolveState.CURRENT : SolveState.STALE, state("target"));
    assertEquals(
        current ? List.of("AE5001 protected target") : List.of("AE3005 stale target"), findings());
  }

  private SolveState state(String name) throws IOException {
    var result = new Engine(site).compileForEditor(QuerySite.inputs(), Map.of());
    return result.bound().orElseThrow().elements().stream()
        .filter(element -> element.name().equals(name))
        .findFirst()
        .orElseThrow()
        .solved()
        .get("answer");
  }

  private List<String> findings() throws IOException {
    var plan = CaseFiles.run(QuerySite.command("--json", "plan"), site);
    var last = JSON.readTree(plan.out().lines().toList().getLast());
    var found = new ArrayList<String>();
    for (var finding : last.path("findings")) {
      String code = finding.path("code").asString();
      if (code.equals("AE4091")) continue;
      found.add(
          code + " " + finding.path("cause").asString() + " " + finding.path("name").asString());
    }
    return found;
  }

  private static JsonNode context(byte[] bytes) {
    int length = java.nio.ByteBuffer.wrap(bytes, 9, 4).getInt();
    return JSON.readTree(java.util.Arrays.copyOfRange(bytes, 13, 13 + length));
  }
}

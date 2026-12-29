package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Exercises the real command and a served job. All acceptance checks, successful or refused, must
/// preserve every byte, including the staged job artifacts and intervening user edits.
class SolveGuardConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solve-guards", "cases.jsonl");

  @TempDir Path temp;

  @Test
  void anUnrelatedUnreadableAnswerRefusesTheReview() throws IOException {
    Path site = temp.resolve("unrelated");
    LinkSite.lay(site, "line alpha { mode = inspect }\n", "line unrelated {}\n");
    var result = single(site, "alpha");
    var broken = Files.createDirectories(site.resolve("data/solved")).resolve("unrelated.answer");
    Files.write(broken, new byte[] {0});
    var refused = check(site, List.of(result), JSON.createObjectNode(), false);
    var reason = refused.path("reason").asString();
    assertTrue(
        reason.contains("unrelated") && reason.contains("data/solved/unrelated.answer"), reason);
    assertFalse(reason.contains("alpha"), reason);
    assertFalse(Files.exists(site.resolve("data/solved/alpha.answer")));
    Files.delete(broken);
    check(site, List.of(result), JSON.createObjectNode(), true);
  }

  @Test
  void aServedTakeRefusesTheSameDamageAndCanBeTakenAgainAfterRepair() throws Exception {
    var site = temp.resolve("served-unrelated");
    LinkSite.lay(site, "line alpha { mode = inspect }\n", "line unrelated {}\n");
    try (var session =
        PendingSolveSession.start(site, selectors(site), temp.resolve("serve.err"))) {
      session.status();
      var result = served(session, "alpha");
      guard(result);
      var broken = Files.createDirectories(site.resolve("data/solved")).resolve("unrelated.answer");
      Files.write(broken, new byte[] {0});
      var request = JSON.createObjectNode().put("job", result.path("job").asString());
      var refused = session.request("ae/job/result", request);
      assertTrue(refused.path("edit").isNull(), refused::toString);
      assertEquals("content_modified", refused.path("refused").path("reason").asString());
      assertFalse(Files.exists(site.resolve("data/solved/alpha.answer")));
      Files.delete(broken);
      var repaired = session.request("ae/job/result", request);
      assertEquals(result, repaired);
      check(site, List.of(repaired), JSON.createObjectNode(), true);
      session.shutdown();
    }
  }

  @Test
  void aStaleAnswerAndHarmlessEditElsewhereStillAllowTheReview() throws IOException {
    Path site = temp.resolve("stale-unrelated");
    LinkSite.lay(site, "line alpha { mode = inspect }\n", "line unrelated {}\n");
    var result = single(site, "alpha");
    var earlier = temp.resolve("earlier");
    LinkSite.lay(earlier, "line unrelated {}\n", "");
    var design = earlier.resolve("site.ae");
    Files.writeString(design, Files.readString(design).replace("15, 79, 15", "14, 79, 15"));
    var unrelated = single(earlier, "unrelated");
    var ordinary = List.of(new StaleAcceptance.Offer("unrelated", unrelated));
    assertTrue(StaleAcceptance.refusal(earlier, ordinary).isEmpty());
    StaleAcceptance.commit(ordinary);
    CaseFiles.copy(earlier.resolve("data/solved"), site.resolve("data/solved"));
    var current = new Engine(site).compileForEditor(LinkSite.inputs(site), Map.of());
    assertEquals(
        EditorResult.SolveState.STALE,
        SolveChanges.element(current, "unrelated").solved().get("answer"));
    check(site, List.of(result), JSON.createObjectNode(), true);
    Files.writeString(site.resolve("other.ae"), "line unrelated {}\n# changed\n");
    check(site, List.of(result), JSON.createObjectNode(), true);
  }

  @Test
  void aFloatingBuildElsewhereStillAllowsTheReview() throws IOException {
    Path site = temp.resolve("floating");
    LinkSite.lay(site, "line alpha { mode = inspect }\n", "");
    StaleCase.lockVanilla(site);
    var result = single(site, "alpha");
    Files.writeString(
        site.resolve("other.ae"),
        "cells float { box = { min = [1, 70, 1] max = [2, 70, 2] } block = \"minecraft:stone\" }\n");
    var plan = CaseFiles.run(LinkSite.command(site, "--json", "plan"), site);
    assertTrue(plan.out().contains("AE4091"), plan::out);
    check(site, List.of(result), JSON.createObjectNode(), true);
  }

  /// A new reverse edge can close a loop after the offer, even in a file the solve never edited.
  @Test
  void aReverseEdgeAndAnIndependentCycleBothRefuseTheReview() throws IOException {
    Path site = temp.resolve("new-loop");
    LinkSite.lay(site, "relay b {}\n", "relay a {}\n");
    var result = single(site, "b");
    var offers = List.of(result);
    check(site, offers, JSON.createObjectNode(), true);
    var loop = "relay a { source = b }\n";
    var buffered = check(site, offers, open("other.ae", 4, loop), false);
    assertTrue(
        buffered.path("reason").asString().contains("digest loop among a, b"), buffered::toString);
    Files.writeString(site.resolve("other.ae"), loop);
    var disk = check(site, offers, JSON.createObjectNode(), false);
    assertEquals(buffered, disk);
    Files.writeString(
        site.resolve("other.ae"), "relay a {}\nrelay c { source = d }\nrelay d { source = c }\n");
    var fresh = solve(site, "b", "--component", "test.line", "--solver", "line").getLast();
    assertEquals("refused", fresh.path("event").asString(), fresh::toString);
    assertTrue(fresh.toString().contains("cycle"), fresh::toString);
    var refused = check(site, offers, JSON.createObjectNode(), false);
    var reason = refused.path("reason").asString();
    assertTrue(reason.contains("c cannot be lowered") && reason.contains("cycle"), reason);
    assertFalse(reason.contains("solve b"), reason);
  }

  @Test
  void refusesAnOccupiedNameBeforeOfferingAnyPartOfTheBatch() throws Exception {
    for (var mode : List.of("fresh", "exact")) {
      var site = temp.resolve(mode);
      var held = "pin new { on = alpha slot = top }\n";
      LinkSite.lay(site, "line alpha {}\nline rack { mode = " + mode + " }\n", held);
      var events = solve(site, "--stale");
      var last = events.getLast();
      assertEquals("refused", last.path("event").asString(), events::toString);
      assertTrue(
          last.path("result").path("report").path("summary").asString().contains("new occupied"),
          last::toString);
      assertTrue(last.path("review").isMissingNode());
      assertEquals(held, Files.readString(site.resolve("other.ae")));
      assertFalse(Files.exists(site.resolve("data/solved/rack.history")));
      assertFalse(Files.exists(site.resolve("data/solved/alpha.answer")));
      assertFalse(Files.exists(site.resolve("data/stores/test.line/rack/intervals")));
    }
  }

  @Test
  void acceptsOnlyAnExactWrittenMatchAndRechecksItBeforeCommit() throws Exception {
    var held = "pin new { slot = top on = rack }\n";
    for (var mode : List.of("exact", "fresh", "manual")) {
      var site = temp.resolve(mode);
      var written = mode.equals("manual") ? "pin new { slot = side }\n" : held;
      LinkSite.lay(site, "line rack { mode = " + mode + " }\n", written);
      var last = solve(site, "rack", "--component", "test.line", "--solver", "line").getLast();
      if (mode.equals("fresh")) {
        assertEquals("refused", last.path("event").asString(), last::toString);
        continue;
      }
      var result = last.path("result");
      assertFalse(result.toString().contains("designFile"), result::toString);
      if (mode.equals("manual")) {
        assertFalse(result.toString().contains("solveGuard"));
        var offers = List.of(new StaleAcceptance.Offer("rack", result));
        assertTrue(StaleAcceptance.refusal(site, offers).isEmpty());
        StaleAcceptance.commit(offers);
        assertEquals(written, Files.readString(site.resolve("other.ae")));
        continue;
      }
      guard(result);
      var empty = JSON.createObjectNode();
      check(site, List.of(result), empty, true);
      Files.writeString(site.resolve("other.ae"), "pin new { slot = top }\n");
      check(site, List.of(result), empty, false);
      assertEquals(
          "refused",
          solve(site, "rack", "--component", "test.line", "--solver", "line")
              .getLast()
              .path("event")
              .asString());
    }
  }

  @Test
  void refusesALateNameCollisionAcrossFilesAndOpenBuffersWithoutWritingHistory() throws Exception {
    var site = temp.resolve("name-race");
    LinkSite.lay(site, "line alpha {}\nline rack { mode = fresh }\n", "");
    var review = solve(site, "--stale").getLast().path("review");
    var results = List.of(review.get(0), review.get(1));
    results.forEach(SolveGuardConformanceTest::guard);
    var empty = JSON.createObjectNode();
    check(site, results, empty, true);
    var taken = "pin new { on = alpha slot = top }\n";
    var refused = check(site, results, open("late.ae", 1, taken), false);
    assertTrue(refused.path("reason").asString().contains("new occupied"), refused::toString);
    Files.writeString(site.resolve("late.ae"), taken);
    check(site, results, empty, false);
    assertEquals(taken, Files.readString(site.resolve("late.ae")));
    assertFalse(Files.exists(site.resolve("data/solved/rack.history")));
  }

  @Test
  void servedReviewCarriesTheSameReportIntoTheGuardedResult() throws Exception {
    var site = temp.resolve("served-report");
    LinkSite.lay(site, "line rack { mode = report }\n", "pin old { slot = side }\n");
    try (var session =
        PendingSolveSession.start(site, selectors(site), temp.resolve("serve.err"))) {
      session.status();
      var result = served(session, "rack");
      assertEquals("Checked pins\nold detached", result.path("report").path("summary").asString());
      guard(result);
      check(site, List.of(result), JSON.createObjectNode(), true);
    }
  }

  /// Every job is guarded when even the last job asked a question with an empty answer.
  @Test
  void bindsEveryJobInTheReviewAndRejectsPartialSets() throws Exception {
    var triggers = row("batch").path("triggers");
    for (var trigger : triggers) {
      String guarded = trigger.asString();
      Path site = temp.resolve(guarded);
      var lines = new StringBuilder();
      for (var name : triggers) {
        lines.append("line ").append(name.asString());
        lines.append(name.asString().equals(guarded) ? " { mode = inspect }\n" : " {}\n");
      }
      LinkSite.lay(site, lines.toString(), "");
      var events = solve(site, "--stale");
      var results = events.getLast().path("review");
      assertEquals(3, results.size(), events::toString);
      var offers = new ArrayList<StaleAcceptance.Offer>();
      String fingerprint = guard(results.get(0)).path("fingerprint").asString();
      for (int index = 0; index < results.size(); index++) {
        var result = results.get(index);
        assertEquals(fingerprint, guard(result).path("fingerprint").asString());
        saved(site, result);
        offers.add(new StaleAcceptance.Offer(triggers.get(index).asString(), result));
        check(site, List.of(result), JSON.createObjectNode(), false);
      }
      assertEquals("unknown_change", StaleAcceptance.refusal(site, offers).orElseThrow().reason());
      var ordered = offers.stream().map(StaleAcceptance.Offer::result).toList();
      check(site, ordered, JSON.createObjectNode(), true);
      check(site, ordered.reversed(), JSON.createObjectNode(), false);
      check(site, ordered.subList(0, 2), JSON.createObjectNode(), false);
      check(site, ordered.subList(1, 3), JSON.createObjectNode(), false);
      check(site, List.of(ordered.getFirst(), ordered.getFirst()), JSON.createObjectNode(), false);
      assertFalse(Files.exists(site.resolve("data/solved/alpha.answer")));
    }
  }

  /// The source's own digest stays the same when its reader sees a different digest through it.
  @Test
  void rechecksTheNamedSourcesDeclaredDigestRead() throws IOException {
    Path site = temp.resolve("read");
    LinkSite.lay(
        site, "line alpha { mode = probe source = oak }\n", "cap oak { on = c from = 1 }\n");
    Files.writeString(site.resolve("c.ae"), "line c {}\n");
    var result = single(site, "alpha");
    check(site, List.of(result), JSON.createObjectNode(), true);
    check(site, List.of(result), open("c.ae", 3, "line c { mode = inspect }\n"), false);
    check(site, List.of(result), open("c.ae", 3, "line c {}\nline unrelated {}\n"), true);
  }

  /// The default resolves to the same element, but the worker can tell if it was written.
  @Test
  void rechecksExplicitSpellingOfAnElementDefault() throws IOException {
    Path site = temp.resolve("spelling");
    LinkSite.lay(site, "line alpha { mode = probe source = trim }\n", "lining trim {}\n");
    Files.writeString(site.resolve("main.ae"), "line main {}\n");
    var result = single(site, "alpha");
    check(site, List.of(result), JSON.createObjectNode(), true);
    check(site, List.of(result), open("other.ae", 3, "lining trim { on = main }\n"), false);
  }

  /// Both kinds give the same member text a different choice index. Only the ordinary reader asks
  /// for that source, and its guarded neighbor never sees the source at all.
  @Test
  void rechecksTheNamedDeclarationInAGuardedBatch() throws IOException {
    Path site = temp.resolve("declaration");
    LinkSite.lay(
        site,
        "line alpha { mode = inspect }\nline reader { source = drive }\n",
        "forward drive { mode = fast }\n");
    var results = solve(site, "--stale").getLast().path("review");
    assertEquals(2, results.size(), results::toString);
    var ordered = List.of(results.get(0), results.get(1));
    check(site, ordered, JSON.createObjectNode(), true);
    check(site, ordered, open("other.ae", 1, "forward drive { mode = fast }\n"), true);
    var refusal =
        check(site, ordered, open("other.ae", 1, "reverse drive { mode = fast }\n"), false);
    assertTrue(refusal.path("reason").asString().contains("reader"), refusal::toString);
  }

  /// A global peer's own digest gives the same answer for both spellings. Only the written
  /// reference changes what the solver can see. A data file is invisible to this view.
  @Test
  void rechecksTheWrittenReferenceOfAReturnedPeer() throws IOException {
    Path site = temp.resolve("peer");
    LinkSite.lay(site, "line alpha { mode = watch }\n", "marker mark {}\n");
    var result = single(site, "alpha");
    check(site, List.of(result), JSON.createObjectNode(), true);
    Files.writeString(site.resolve("other.ae"), "marker mark { source = alpha }\n");
    check(site, List.of(result), JSON.createObjectNode(), false);
    Files.writeString(site.resolve("other.ae"), "marker mark { note = \"note.txt\" }\n");
    Files.writeString(Files.createDirectories(site.resolve("data")).resolve("note.txt"), "new");
    check(site, List.of(result), JSON.createObjectNode(), true);
  }

  /// An ordinary peer reader is checked too, but only when it is in a guarded review. The
  /// independent solve never asked for markers, so its guard alone accepts the same change.
  @Test
  void checksOnlyThePeersReturnedToEachJob() throws IOException {
    Path site = temp.resolve("peer-batch");
    LinkSite.lay(site, "line alpha { mode = inspect }\nline observer {}\n", "marker mark {}\n");
    var changed = open("other.ae", 1, "marker mark { source = alpha }\n");
    var independent = single(site, "alpha");
    check(site, List.of(independent), changed, true);
    var events = solve(site, "--stale");
    var results = events.getLast().path("review");
    assertEquals(2, results.size(), events::toString);
    var ordered = List.of(results.get(0), results.get(1));
    check(site, ordered, JSON.createObjectNode(), true);
    var refusal = check(site, ordered, changed, false);
    assertTrue(refusal.path("reason").asString().contains("observer"), refusal::toString);
  }

  /// A matching block was built by an element missing from the solve's design. Restoring it changes
  /// the empty answer even though the snapshot, store and all named inputs are identical.
  @Test
  void rechecksEmptyBuilderAnswersBeforeTheEdit() throws IOException {
    Path site = temp.resolve("owners");
    var built = builtBlock(site, "arch", "line alpha { mode = probe }\n");
    restoreOwnership(built, site);
    var result = single(site, "alpha");
    check(site, List.of(result), JSON.createObjectNode(), true);
    check(site, List.of(result), open("restored.ae", 1, "line unrelated {}\n"), true);
    check(site, List.of(result), open("restored.ae", 1, "line arch {}\n"), false);
  }

  /// The first job asked only about ownership. Restoring its own write changes its answer while the
  /// second job's guarded question and the selected snapshot still match exactly.
  @Test
  void rechecksTheOrdinaryJobsEmptyOwnBlocksInAGuardedBatch() throws IOException {
    Path site = temp.resolve("own");
    var built = builtBlock(site, "anchor", "line anchor {}\nline beta { mode = inspect }\n");
    var events = solve(site, "--stale");
    var results = events.getLast().path("review");
    assertEquals(2, results.size(), events::toString);
    var ordered = List.of(results.get(0), results.get(1));
    check(site, ordered, JSON.createObjectNode(), true);
    restoreOwnership(built, site);
    var refusal = check(site, ordered, JSON.createObjectNode(), false);
    assertTrue(refusal.path("reason").asString().contains("anchor"), refusal::toString);
  }

  /// Restoring the same history changes only the answer that the ordinary job saw. The saved
  /// context lets an empty first-block answer stay current across the arrival of a new write.
  @Test
  void rechecksTheOrdinaryJobsEmptyFirstBlockInAGuardedBatch() throws IOException {
    var expected = row("first-block");
    Path site = temp.resolve("first");
    var built = builtBlock(site, "first", "line first {}\nline zeta { mode = inspect }\n");
    var events = solve(site, "--stale");
    var results = events.getLast().path("review");
    assertEquals(2, results.size(), events::toString);
    var ordered = List.of(results.get(0), results.get(1));
    var job = ordered.getFirst().path("job").asString();
    var proof =
        JSON.readTree(
            Files.readString(site.resolve(".ae/jobs").resolve(job).resolve("evidence.json")));
    var answers = proof.path("acceptance").path("ownership").path("firstBlocks");
    assertEquals(1, answers.size(), proof::toString);
    assertEquals(expected.path("cell"), answers.get(0).get(0));
    assertEquals(expected.path("before"), answers.get(0).get(1));
    check(site, ordered, JSON.createObjectNode(), true);
    restoreOwnership(built, site);
    var refusal = check(site, ordered, JSON.createObjectNode(), false);
    assertEquals(expected.path("accept"), refusal.path("event"));
    assertTrue(refusal.path("reason").asString().contains("first-block"), refusal::toString);
    assertTrue(refusal.path("reason").asString().contains("solve first again"), refusal::toString);
  }

  /// Use a real apply to produce the ownership index. Only the snapshot is initially visible.
  private Path builtBlock(Path site, String owner, String lines) throws IOException {
    var built = BuilderSite.install(temp.resolve("built"));
    built.design("lamps " + owner + " { box = { min = [3, 64, 0] max = [3, 64, 0] } }");
    built.build(built.snapshot(List.of()));
    LinkSite.lay(site, lines, "");
    var snapshot = LinkSite.inputs(site).snapshot().orElseThrow().digits();
    Files.delete(site.resolve(".ae/snapshots/" + snapshot + ".json"));
    new BuilderSite(site)
        .snapshot(
            List.of(new BuilderSite.Placed(3, 64, 0, "minecraft:oak_log", Map.of("axis", "y"))));
    return built.root();
  }

  static void restoreOwnership(Path built, Path site) throws IOException {
    for (String path : List.of("index", "receipts", "plans")) {
      Path source = built.resolve(path);
      if (Files.exists(source)) Files.move(source, site.resolve(path));
    }
  }

  /// Neither a store read nor a store write is needed to block the solved destinations.
  @Test
  void refusesBlockedSolvedAncestorsWithoutAStore() throws IOException {
    Path site = temp.resolve("blocked");
    LinkSite.lay(site, "line alpha { mode = probe }\n", "");
    var result = single(site, "alpha");
    check(site, List.of(result), JSON.createObjectNode(), true);
    Path data = site.resolve("data");
    Files.writeString(data, "blocked");
    check(site, List.of(result), JSON.createObjectNode(), false);
    Files.delete(data);
    Files.createDirectory(data);
    Files.writeString(data.resolve("solved"), "blocked");
    check(site, List.of(result), JSON.createObjectNode(), false);
    Files.delete(data.resolve("solved"));
    var outside = Files.createDirectory(temp.resolve("outside"));
    Files.createSymbolicLink(data.resolve("solved"), outside);
    check(site, List.of(result), JSON.createObjectNode(), false);
    Files.delete(data.resolve("solved"));
    Files.delete(data);
    Files.createSymbolicLink(data, outside);
    check(site, List.of(result), JSON.createObjectNode(), false);
  }

  /// The original offer, a nonparticipating edit, and two changed link answers are all checked
  /// against the same job. The third file never appears in the original edit list.
  @Test
  void rechecksNamesAndLinksAcrossFilesAndUnsavedDocuments() throws Exception {
    Path site = temp.resolve("links");
    LinkSite.lay(site);
    var result = single(site, "main");
    saved(site, result);
    check(site, List.of(result), JSON.createObjectNode(), true);
    Path other = site.resolve("other.ae");
    String original = Files.readString(other);
    Files.writeString(other, original.replace("width = 9", "width = 11"));
    check(site, List.of(result), JSON.createObjectNode(), true);
    var edited = open("other.ae", 7, original.replace("to = 4", "to = 3"));
    var changed = check(site, List.of(result), edited, false);
    assertTrue(changed.path("reason").asString().contains("main"), changed::toString);
    Files.writeString(other, original);
    var taken = open("elsewhere.ae", 1, "cap east { on = main from = 1 to = 2 }\n");
    var collision = check(site, List.of(result), taken, false);
    assertTrue(collision.path("reason").asString().contains("east"), collision::toString);
    var incoming = "sleeve west { on = main from_at = [8,1,0] to_at = [10,1,0] }\n";
    Files.writeString(site.resolve("new.ae"), incoming);
    check(site, List.of(result), JSON.createObjectNode(), false);
    Files.delete(site.resolve("new.ae"));
    check(site, List.of(result), open("new.ae", 2, incoming), false);
    check(site, List.of(result), open("covers.ae", 1, ""), false);
    var alias = Files.writeString(site.resolve("Covers.ae"), "");
    check(site, List.of(result), JSON.createObjectNode(), false);
    Files.delete(alias);
    assertFalse(Files.exists(site.resolve("covers.ae")));
    check(site, List.of(result), JSON.createObjectNode(), true);
  }

  /// A forged last change, any extra operation and a changed report fail even when the site's
  /// existing file guards would all pass.
  @Test
  void refusesChangedOffersAndArtifacts() throws Exception {
    Path site = temp.resolve("tamper");
    LinkSite.lay(site);
    var result = single(site, "main");
    for (var fault : row("guard").path("faults")) {
      var changed = result.deepCopy();
      var changes = (ArrayNode) changed.path("edit").path("documentChanges");
      var last = (ObjectNode) changes.get(changes.size() - 1);
      switch (fault.asString()) {
        case "remove" -> changes.remove(changes.size() - 1);
        case "duplicate" -> changes.add(last);
        case "move to front" -> {
          changes.remove(changes.size() - 1);
          changes.insert(1, last);
        }
        case "change version" -> last.put("version", 2);
        case "change kind" -> last.put("kind", "unknown");
        case "wrong job" -> last.put("job", "0".repeat(64));
        case "wrong fingerprint" -> last.put("fingerprint", "sha256:" + "0".repeat(64));
        case "extra field" -> last.put("extra", true);
        default -> throw new AssertionError(fault.asString());
      }
      check(site, List.of(changed), JSON.createObjectNode(), false);
    }
    var changed = result.deepCopy();
    ((ObjectNode) changed.path("report")).put("summary", "changed");
    check(site, List.of(changed), JSON.createObjectNode(), false);
    for (var path : result.path("files")) {
      var file = site.resolve(path.asString());
      byte[] bytes = Files.readAllBytes(file);
      Files.delete(file);
      check(site, List.of(result), JSON.createObjectNode(), false);
      Files.writeString(file, "different");
      check(site, List.of(result), JSON.createObjectNode(), false);
      Files.write(file, bytes);
    }
    check(site, List.of(result), JSON.createObjectNode(), true);
  }

  /// A client can compute a new hash for a different edit. It still cannot change the edit that the
  /// engine reconstructs from the staged facts.
  @Test
  void aFreshFingerprintCannotAuthorizeDifferentText() throws Exception {
    Path site = temp.resolve("recomputed");
    LinkSite.lay(site);
    var result = single(site, "main");
    var changed = result.deepCopy();
    var entries = (ArrayNode) changed.path("edit").path("documentChanges");
    entries.remove(entries.size() - 1);
    var file = entries.get(entries.size() - 1);
    assertEquals("designFile", file.path("kind").asString());
    var edit = (ObjectNode) file.path("edits").get(0);
    edit.put("newText", edit.path("newText").asString() + "\n# different text\n");
    var parsed = (ReadResult.Accepted) CanonicalJson.readValue(JSON.writeValueAsBytes(changed));
    var evidence = SolveEvidence.read(site, result.path("job").asString());
    var forged = SolveReview.project((JsonObject) parsed.value(), evidence.fingerprint());
    var offer = JSON.readTree(CanonicalJson.write(forged));
    assertFalse(guard(offer).equals(guard(result)));
    check(site, List.of(offer), JSON.createObjectNode(), false);
    check(site, List.of(result), JSON.createObjectNode(), true);
  }

  /// A newly unreadable destination of an ordinary earlier job refuses the entire set.
  @Test
  void checksTheOrdinaryJobBeforeOfferingTheGuardedBatch() throws Exception {
    Path site = temp.resolve("ordinary-first");
    LinkSite.lay(site, "line alpha {}\nline beta { mode = inspect }\n", "");
    var destination = Files.createDirectories(site.resolve("data/solved")).resolve("alpha.answer");
    var run =
        StaleRun.run(
            site,
            Rendering.JSON,
            StaleRun.Interruption.NONE,
            _ -> Files.writeString(destination, "unreadable"));
    assertEquals(ExitCode.REFUSED, run.exit(), run.out());
    var terminal = JSON.readTree(run.out().lines().toList().getLast());
    assertEquals("refused", terminal.path("event").asString());
    assertEquals("unreadable", Files.readString(destination));
    assertFalse(Files.exists(site.resolve("data/solved/beta.answer")));
    assertTrue(
        CaseFiles.read(site).keySet().stream().noneMatch(path -> path.endsWith("review.json")));
  }

  /// A last ordinary job that added another match must prevent publication of every draft.
  @Test
  void refusesASecondCreationBeforePublishingAnyResult() throws Exception {
    Path site = temp.resolve("late");
    LinkSite.lay(site, "line main { mode = assert }\nline z { mode = duplicate }\n", "");
    var events = solve(site, "--stale");
    var last = events.getLast();
    assertEquals("refused", last.path("event").asString(), events::toString);
    assertTrue(
        last.path("result").path("report").path("summary").asString().contains("main"),
        last::toString);
    assertEquals(
        2, events.stream().filter(event -> event.path("event").asString().equals("job")).count());
    assertFalse(Files.exists(site.resolve("covers.ae")));
    for (var entry : CaseFiles.read(site).entrySet()) {
      if (entry.getKey().endsWith("result.json")) {
        var result = JSON.readTree(entry.getValue());
        assertTrue(result.path("edit").isNull(), result::toString);
      }
      assertFalse(entry.getKey().endsWith("review.json"), entry::getKey);
    }
  }

  /// The result offered at a served take uses the current document version. A preview does not
  /// authorize a later version even when the text is identical.
  @Test
  void checksTheServedVersionAgainAtAcceptance() throws Exception {
    Path site = temp.resolve("served");
    LinkSite.lay(site);
    try (var session =
        PendingSolveSession.start(site, selectors(site), temp.resolve("serve.err"))) {
      session.status();
      var text = Files.readString(site.resolve("lines.ae"));
      var params = JSON.createObjectNode();
      params
          .putObject("textDocument")
          .put("uri", site.resolve("lines.ae").toUri().toString())
          .put("languageId", "ae")
          .put("version", 7)
          .put("text", text);
      session.notify("textDocument/didOpen", params);
      session.status();
      var result = served(session, "main");
      assertFalse(result.path("edit").isNull(), result::toString);
      assertEquals(7, result.path("edit").path("documentChanges").get(0).path("version").asInt());
      check(site, List.of(result), open("lines.ae", 7, text), true);
      check(site, List.of(result), open("lines.ae", 8, text), false);
      check(site, List.of(result), JSON.createObjectNode(), false);
      Files.writeString(site.resolve("late.ae"), "cap east { on = main from = 2 to = 4 }\n");
      var taken =
          session.request(
              "ae/job/result", JSON.createObjectNode().put("job", result.path("job").asString()));
      assertTrue(taken.path("edit").isNull(), taken::toString);
      assertEquals("content_modified", taken.path("refused").path("reason").asString());
      var refusal = check(site, List.of(result), open("lines.ae", 7, text), false);
      assertTrue(refusal.path("reason").asString().contains("east"), refusal::toString);
      session.shutdown();
    }
  }

  /// A served solver may ignore an unreadable history. Its guarded offer cannot replace it.
  @Test
  void refusesUnreadableHistoryOnlyForTheGuardedJob() throws Exception {
    for (String name : List.of("main", "alpha")) {
      Path site = temp.resolve(name);
      LinkSite.lay(site, "line " + name + " {}\n", "");
      var solved = Files.createDirectories(site.resolve("data/solved")).resolve(name + ".answer");
      Files.writeString(solved, "unreadable");
      try (var session =
          PendingSolveSession.start(site, selectors(site), temp.resolve(name + ".err"))) {
        session.status();
        var result = served(session, name);
        if (name.equals("main")) {
          assertEquals("failed", result.path("outcome").asString(), result::toString);
          assertTrue(result.path("edit").isNull(), result::toString);
        } else {
          assertEquals("done", result.path("outcome").asString(), result::toString);
          assertFalse(result.path("edit").isNull(), result::toString);
        }
        assertEquals("unreadable", Files.readString(solved));
        session.shutdown();
      }
    }
  }

  /// The selection is explicit. It cannot be inferred from the offer or from stored files.
  @Test
  void requiresTheSelectedFilesAndRejectsAnUnguardedResult() throws Exception {
    Path site = temp.resolve("inputs");
    LinkSite.lay(site);
    var result = single(site, "main");
    var options = selectors(site);
    for (var missing : List.of(options.subList(0, 2), options.subList(2, 4), List.<String>of())) {
      check(site, List.of(result), JSON.createObjectNode(), false, missing);
    }
    check(site, List.of(result), JSON.createObjectNode(), true, options);
    var snapshot = site.resolve(".ae/snapshots").resolve(options.get(1) + ".json");
    var selection = Files.readAllBytes(snapshot);
    Files.writeString(snapshot, "{}");
    check(site, List.of(result), JSON.createObjectNode(), false, options);
    Files.write(snapshot, selection);
    var store = Files.createDirectories(site.resolve("data/stores/test.line")).resolve("changed");
    Files.writeString(store, "intervening store file");
    check(site, List.of(result), JSON.createObjectNode(), false, options);
    Files.delete(store);
    check(site, List.of(result), JSON.createObjectNode(), true, options);
    Path ordinary = temp.resolve("ordinary");
    LinkSite.lay(ordinary, "line alpha {}\n", "");
    var plain = single(ordinary, "alpha");
    assertFalse(plain.toString().contains("solveGuard"));
    assertFalse(plain.toString().contains("evidence.json"));
    check(ordinary, List.of(plain), JSON.createObjectNode(), false);
  }

  /// The command returns a single terminal event and no side effect on the checked site.
  static JsonNode check(Path site, List<JsonNode> results, JsonNode open, boolean approved)
      throws IOException {
    return check(site, results, open, approved, selectors(site));
  }

  /// Uses the command line and byte stream a client supplies while holding its transaction.
  static JsonNode check(
      Path site, List<JsonNode> results, JsonNode open, boolean approved, List<String> selectors)
      throws IOException {
    var request = JSON.createObjectNode();
    request.set("open", open);
    var offers = request.putArray("offers");
    results.forEach(offers::add);
    var command = new ArrayList<>(List.of("--json", "check-solve"));
    command.addAll(selectors);
    var stdout = new ByteArrayOutputStream();
    var stderr = new ByteArrayOutputStream();
    var before = CaseFiles.read(site);
    int status =
        Ae.run(
            command,
            site,
            new ByteArrayInputStream(JSON.writeValueAsBytes(request)),
            new Ae.Output(
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8),
                Ansi.OFF));
    CaseFiles.assertSameFiles(before, CaseFiles.read(site));
    String text = stdout.toString(StandardCharsets.UTF_8);
    assertEquals("", stderr.toString(StandardCharsets.UTF_8), text);
    assertEquals(approved ? 0 : 1, status, text);
    assertEquals(1, text.lines().count(), text);
    var event = JSON.readTree(text);
    assertEquals(approved ? "approved" : "refused", event.path("event").asString(), text);
    if (approved) {
      assertEquals(guard(results.getFirst()).path("fingerprint"), event.path("fingerprint"), text);
    } else {
      assertFalse(event.path("reason").asString().isEmpty(), text);
    }
    return event;
  }

  /// Starts a solver in a real packaged worker and returns the events in their original order.
  static List<JsonNode> solve(Path site, String... arguments) throws IOException {
    var command = new ArrayList<>(List.of("--json", "solve"));
    command.addAll(List.of(arguments));
    command.addAll(selectors(site));
    var run = CaseFiles.run(command, site);
    assertEquals("", run.err(), run.out());
    var events = run.out().lines().map(JSON::readTree).toList();
    assertEquals(
        events.getLast().path("event").asString().equals("finished") ? 0 : 1,
        run.status(),
        run.out());
    return events;
  }

  /// The successful terminal result is the exact object submitted to the host.
  private static JsonNode single(Path site, String name) throws IOException {
    var last = solve(site, name, "--component", "test.line", "--solver", "line").getLast();
    assertEquals("finished", last.path("event").asString(), last::toString);
    return last.path("result");
  }

  /// Starts a served solve at the first element of the design.
  private static JsonNode served(PendingSolveSession session, String name) throws Exception {
    var start = JSON.createObjectNode().put("component", "test.line").put("solver", "line");
    start
        .putObject("target")
        .put("path", "lines.ae")
        .putObject("start")
        .put("line", 0)
        .put("character", 0);
    var job = session.request("ae/job/start", start).path("job").asString();
    assertFalse(job.isEmpty(), name);
    return session.request("ae/job/result", JSON.createObjectNode().put("job", job));
  }

  /// The selected snapshot and registry are both named by exact hash.
  private static List<String> selectors(Path site) throws IOException {
    var inputs = StaleRun.inputs(site);
    return List.of(
        "--snapshot",
        inputs.snapshot().orElseThrow().digits(),
        "--registry",
        inputs.registry().orElseThrow().digits());
  }

  /// An unsaved open document, with its version, stands in place of the file.
  private static JsonNode open(String path, int version, String text) {
    var open = JSON.createObjectNode();
    open.putObject(path).put("version", version).put("text", text);
    return open;
  }

  /// The guard is mandatory, unique and last, and the result must identify its own job.
  static JsonNode guard(JsonNode result) {
    var changes = result.path("edit").path("documentChanges");
    var guard = changes.get(changes.size() - 1);
    assertEquals("solveGuard", guard.path("kind").asString(), result::toString);
    assertEquals(result.path("job"), guard.path("job"));
    assertEquals(1, guard.path("version").asInt());
    assertEquals(4, guard.size());
    return guard;
  }

  /// No unguarded draft can be retrieved from a successful job directory.
  private static void saved(Path site, JsonNode result) throws IOException {
    var directory = site.resolve(".ae/jobs").resolve(result.path("job").asString());
    assertEquals(result, JSON.readTree(Files.readString(directory.resolve("result.json"))));
    assertTrue(Files.isRegularFile(directory.resolve("evidence.json")));
  }

  /// Loads one independent case, preserving its original fault and job order.
  static JsonNode row(String name) throws IOException {
    for (var line : Files.readAllLines(CASES)) {
      var row = JSON.readTree(line);
      if (row.path("id").asString().equals(name)) return row;
    }
    throw new AssertionError(name);
  }
}

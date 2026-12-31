package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Exercises a real solver, the guarded review check and the next compile on private copies.
class DesignLinkLifecycleConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String MAIN = "bay/data/solved/main.answer";
  private static final String HISTORY = "bay/data/solved/main.history";
  private static final String EAST = "bay/data/solved/east.answer";

  @TempDir Path temporary;

  @Test
  void textBatchShowsEachSummaryWithItsRequestedReportsUnderItsOwnJob() throws Exception {
    var site = temporary.resolve("text");
    LinkSite.layWorld(
        site,
        "line alpha {}\nline rack { mode = report }\n",
        "pin moved { on = rack slot = side }\n");
    var run = CaseFiles.run(LinkSite.command(site, "solve", "--assembly", "bay", "--stale"), site);
    assertEquals(0, run.status(), run::printed);
    var lines = run.out().lines().toList();
    int rack = lines.indexOf("  old renamed to moved");
    assertTrue(rack > 0, run::printed);
    assertTrue(lines.get(rack - 2).startsWith("solved: bay.rack,"), run::printed);
    assertEquals("  Checked pins", lines.get(rack - 1), run::printed);
    assertTrue(lines.get(rack + 1).startsWith("review set:"), run::printed);
    assertEquals(1, lines.stream().filter("  old renamed to moved"::equals).count());
    var ordinary = temporary.resolve("ordinary");
    LinkSite.layWorld(ordinary, "line alpha {}\n", "");
    var plain =
        CaseFiles.run(
            LinkSite.command(ordinary, "solve", "--assembly", "bay", "--stale"), ordinary);
    assertEquals(0, plain.status(), plain::printed);
    var review = plain.out().lines().dropWhile(line -> !line.startsWith("solved:")).toList();
    assertEquals(3, review.size(), plain::printed);
    assertEquals("  Checked line", review.get(1), plain::printed);
    assertTrue(review.getLast().startsWith("review set:"), plain::printed);
  }

  @Test
  void reviewsAnEarlierPinAlongsideANewOneAndSettlesAfterDeletion() throws Exception {
    var site = temporary.resolve("pins");
    LinkSite.layWorld(
        site,
        "line alpha {}\nline rack { mode = report }\n",
        "pin moved { on = rack slot = side }\n");
    var results = stale(site, "alpha", "rack");
    var rack = results.getLast();
    assertEquals(
        "Checked pins\nold renamed to moved", rack.path("report").path("summary").asString());
    assertEquals(List.of("covers.ae"), designFiles(rack));
    accept(site, results);
    assertEquals(
        "old,new", Files.readString(site.resolve("bay/data/stores/test.line/rack/intervals")));
    var history = Files.readAllBytes(site.resolve("bay/data/solved/rack.history"));
    assertFalse(context(history).has("links"));
    assertEquals(List.of(), stale(site));
    Files.delete(site.resolve("bay/covers.ae"));
    Files.writeString(site.resolve("bay/other.ae"), "pin old { slot = side }\n");
    assertEquals(SolveState.CURRENT, state(site, "rack"));
    assertEquals(List.of(), stale(site));
    var repeat = single(site, "rack");
    assertEquals("Checked pins\nold detached", repeat.path("report").path("summary").asString());
    assertEquals(List.of(), designFiles(repeat));
    accept(site, List.of(repeat));
    assertArrayEquals(history, Files.readAllBytes(site.resolve("bay/data/solved/rack.history")));
    assertFalse(Files.exists(site.resolve("bay/covers.ae")));
  }

  @Test
  void reportOnlyKeepsTheCapturedSummaryWhenThePinChangesBeforeAcceptance() throws Exception {
    var site = temporary.resolve("review");
    LinkSite.layWorld(site, "line rack { mode = review }\n", "pin old { on = rack slot = side }\n");
    var result = single(site, "rack");
    assertEquals("Checked pins\nold present", result.path("report").path("summary").asString());
    var proof = site.resolve(".ae-world/jobs").resolve(result.path("job").asString());
    var facts = JSON.readTree(Files.readString(proof.resolve("evidence.json"))).path("acceptance");
    assertFalse(facts.has("links"), facts::toString);
    SolveGuardConformanceTest.guard(result);
    var detached = "pin old { slot = side }\n";
    Files.writeString(site.resolve("bay/other.ae"), detached);
    accept(site, List.of(result));
    assertEquals(detached, Files.readString(site.resolve("bay/other.ae")));
    assertEquals(List.of(), stale(site));
  }

  @Test
  void aRequiredKindInALibraryChangesTheAnswerEvenWithoutSiteUse() throws Exception {
    var site = temporary.resolve("library");
    LinkSite.layWorld(site, "line main { mode = inspect }\n", "");
    LinkSite.useCover(site, false);
    var empty = single(site, "main");
    accept(site, List.of(empty));
    var saved = Files.readAllBytes(site.resolve(MAIN));
    assertEquals(0, context(saved).path("links").get(1).get(0).get(8).size());
    assertEquals(SolveState.CURRENT, state(site, "main"));

    var lock = site.resolve("world.lock");
    var original = Files.readString(lock);
    Files.writeString(lock, LinkSite.coverLibrary(site, LinkSite.OAK));
    assertEquals(SolveState.STALE, state(site, "main"));
    var refusal =
        SolveGuardConformanceTest.check(site, List.of(empty), JSON.createObjectNode(), false);
    assertTrue(refusal.path("reason").asString().contains("cap"), refusal::toString);
    accept(site, List.of(single(site, "main")));
    var rows = context(Files.readAllBytes(site.resolve(MAIN))).path("links").get(1).get(0).get(8);
    assertEquals("oak", rows.get(0).get(0).asString());
    assertEquals(SolveState.CURRENT, state(site, "main"));
    Files.writeString(lock, original);
    assertEquals(SolveState.STALE, state(site, "main"));
  }

  @Test
  void listingARequiredComponentDoesNotChangeAnEmptyAnswerButASiteMatchDoes() throws Exception {
    var site = temporary.resolve("site");
    LinkSite.layWorld(site, "line main { mode = inspect }\n", "");
    LinkSite.useCover(site, false);
    accept(site, List.of(single(site, "main")));
    var saved = Files.readAllBytes(site.resolve(MAIN));
    LinkSite.useCover(site, true);
    assertEquals(SolveState.CURRENT, state(site, "main"));
    accept(site, List.of(single(site, "main")));
    assertArrayEquals(saved, Files.readAllBytes(site.resolve(MAIN)));
    Files.writeString(site.resolve("bay/other.ae"), LinkSite.OAK);
    assertEquals(SolveState.STALE, state(site, "main"));
    LinkSite.useCover(site, false);
    assertTrue(
        WorldSolverFixture.jobs(site)
            .engine()
            .compileForEditor(LinkSite.inputs(site), Map.of())
            .bound()
            .isEmpty());
  }

  @Test
  void predictingAnAdditionStillRequiresSiteUseAtOfferAndAcceptance() throws Exception {
    var site = temporary.resolve("addition");
    LinkSite.layWorld(site, "line main { mode = unkeyed }\n", "");
    LinkSite.useCover(site, false);
    var refused =
        CaseFiles.run(
            LinkSite.command(
                site,
                "--json",
                "solve",
                "--assembly",
                "bay",
                "main",
                "--component",
                "test.line",
                "--solver",
                "line"),
            site);
    assertEquals(1, refused.status(), refused::printed);
    assertTrue(refused.printed().contains("uses"), refused::printed);
    LinkSite.useCover(site, true);
    var offer = single(site, "main");
    assertEquals(List.of("covers.ae"), designFiles(offer));
    LinkSite.useCover(site, false);
    SolveGuardConformanceTest.check(site, List.of(offer), JSON.createObjectNode(), false);
    LinkSite.useCover(site, true);
    accept(site, List.of(offer));
    assertEquals(SolveState.CURRENT, state(site, "main"));
  }

  @Test
  void fillsOnlyTheUncoveredGapAndSettlesAfterTheCoversSolve() throws Exception {
    Path site = temporary.resolve("gaps");
    LinkSite.layWorld(site);
    var first = single(site, "main");
    assertEquals(List.of("covers.ae"), designFiles(first));
    assertFalse(Files.exists(site.resolve("bay/covers.ae")));
    assertFalse(Files.exists(site.resolve(MAIN)));
    accept(site, List.of(first));
    assertEquals(LinkSite.OAK, Files.readString(site.resolve("bay/other.ae")));
    var added = Files.readString(site.resolve("bay/covers.ae"));
    assertTrue(added.contains("sleeve east"), added);
    assertTrue(added.contains("from_at = [8, 1, 0]"), added);
    assertTrue(added.contains("to_at = [10, 1, 0]"), added);
    assertEquals(SolveState.CURRENT, state(site, "main"));
    assertEquals(SolveState.ABSENT, state(site, "east"));
    assertEquals(SolveState.ABSENT, state(site, "oak"));
    var answer = Files.readAllBytes(site.resolve(MAIN));
    var history = Files.readAllBytes(site.resolve(HISTORY));
    assertEquals(
        List.of(
            "sha256:9da861d2dccff54a029ddb023ad2ec9a134a703a1af12427fba87e49784096ab",
            "sha256:d63a2262015d926504ebcc9d281b9bc0b972888104cd6ce4782cdd70e6315419"),
        List.of(Fingerprint.of(answer).text(), Fingerprint.of(history).text()));
    assertEquals(context(answer).path("links"), context(history).path("links"));
    assertEquals(
        "east", context(answer).path("links").get(1).get(1).get(8).get(0).get(0).asString());
    var covers = stale(site);
    assertEquals(2, covers.size());
    assertTrue(covers.stream().allMatch(result -> designFiles(result).isEmpty()));
    accept(site, covers);
    assertEquals(List.of(), stale(site));
    var repeat = single(site, "main");
    assertEquals(List.of(), designFiles(repeat));
    accept(site, List.of(repeat));
    assertArrayEquals(answer, Files.readAllBytes(site.resolve(MAIN)));
    assertArrayEquals(history, Files.readAllBytes(site.resolve(HISTORY)));
    assertEquals(added, Files.readString(site.resolve("bay/covers.ae")));
    assertEquals(List.of(), stale(site));

    Files.delete(site.resolve("bay/covers.ae"));
    Files.delete(site.resolve(EAST));
    assertEquals(SolveState.STALE, state(site, "main"));
    assertEquals(SolveState.CURRENT, state(site, "oak"));
    // Oak's own file still matches. Its digest read waits on the pending line.
    var result =
        WorldSolverFixture.jobs(site).engine().compileForEditor(LinkSite.inputs(site), Map.of());
    var pending =
        result.blocking().findings().stream()
            .filter(Finding::pending)
            .map(Finding.Named.class::cast)
            .map(f -> SolveStaleConformanceTest.local(f.name()) + " " + f.cause().text())
            .distinct()
            .sorted()
            .toList();
    assertEquals(List.of("main stale", "oak dependency"), pending);
    var savedOak = Files.readAllBytes(site.resolve("bay/data/solved/oak.answer"));
    var missing = stale(site, "main", "oak");
    assertEquals(List.of("covers.ae"), designFiles(missing.getFirst()));
    assertEquals(List.of(), designFiles(missing.getLast()));
    accept(site, missing);
    assertEquals(added, Files.readString(site.resolve("bay/covers.ae")));
    assertArrayEquals(answer, Files.readAllBytes(site.resolve(MAIN)));
    assertArrayEquals(history, Files.readAllBytes(site.resolve(HISTORY)));
    assertArrayEquals(savedOak, Files.readAllBytes(site.resolve("bay/data/solved/oak.answer")));
    assertEquals(LinkSite.OAK, Files.readString(site.resolve("bay/other.ae")));
    assertEquals("line main {}\n", Files.readString(site.resolve("bay/lines.ae")));
    accept(site, stale(site, "east"));
    assertEquals(List.of(), stale(site));
  }

  @Test
  void onlyTheRequestedDesignChangesAffectTheLineAndASecondLineDetectsTheMissingCrossing()
      throws Exception {
    Path site = temporary.resolve("crossing");
    LinkSite.layWorld(site);
    accept(site, List.of(single(site, "main")));
    accept(site, stale(site));
    Files.writeString(
        site.resolve("bay/other.ae"), LinkSite.OAK.replace("width = 9", "width = 11"));
    assertEquals(SolveState.CURRENT, state(site, "main"));
    Files.move(site.resolve("bay/other.ae"), site.resolve("bay/moved.ae"));
    assertEquals(SolveState.CURRENT, state(site, "main"));
    Files.writeString(site.resolve("bay/moved.ae"), LinkSite.OAK.replace("to = 4", "to = 3"));
    assertEquals(SolveState.STALE, state(site, "main"));
    Files.writeString(
        site.resolve("bay/moved.ae"), LinkSite.OAK.replace("width = 9", "width = 11"));
    Files.writeString(site.resolve("bay/under.ae"), "line under {}\n");
    assertEquals(SolveState.STALE, state(site, "main"));
    var main = single(site, "main");
    assertEquals("oak omits under from across", main.path("report").path("summary").asString());
    assertEquals(List.of(), designFiles(main));
    accept(site, List.of(main));
    var under = single(site, "under");
    assertEquals("oak omits under from across", under.path("report").path("summary").asString());
    assertEquals(List.of(), designFiles(under));
    accept(site, List.of(under));
    var peer =
        context(Files.readAllBytes(site.resolve("bay/data/solved/under.answer")))
            .path("links")
            .get(1);
    assertEquals(2, peer.size());
    assertEquals("peers", peer.get(0).get(2).get(0).asString());
    assertEquals(0, peer.get(1).get(8).size());
    Files.writeString(site.resolve("bay/west.ae"), "cap west { on = under from = 8 to = 10 }\n");
    assertEquals(SolveState.STALE, state(site, "under"));
    assertEquals(SolveState.CURRENT, state(site, "main"));
    assertEquals(List.of(), designFiles(single(site, "main")));
  }

  @Test
  void severalNewElementsAreOneCheckedAnswerAndOneReview() throws Exception {
    for (String mode : List.of("two", "keyed", "unkeyed")) {
      Path site = temporary.resolve(mode);
      LinkSite.layWorld(site, "line main { mode = " + mode + " }\n", "");
      var offer = single(site, "main");
      assertEquals(List.of("covers.ae"), designFiles(offer));
      accept(site, List.of(offer));
      var rows = context(Files.readAllBytes(site.resolve(MAIN))).path("links").get(1).get(1).get(8);
      assertEquals(2, rows.size());
      assertEquals("east", rows.get(0).get(0).asString());
      assertEquals("west", rows.get(1).get(0).asString());
      assertEquals(SolveState.CURRENT, state(site, "main"));
      assertEquals(List.of(), designFiles(single(site, "main")));
      var next = stale(site);
      assertEquals(2, next.size());
      accept(site, next);
      assertEquals(List.of(), stale(site));
    }
  }

  @Test
  void anUnpredictedMatchAnOldQueryOrANameConflictOffersNothing() throws Exception {
    for (String mode : List.of("wrong", "legacy", "exhausted", "collision")) {
      Path site = temporary.resolve(mode);
      LinkSite.layWorld(site, "line main { mode = " + mode + " }\n", LinkSite.OAK);
      var run =
          CaseFiles.run(
              LinkSite.command(
                  site,
                  "--json",
                  "solve",
                  "--assembly",
                  "bay",
                  "main",
                  "--component",
                  "test.line",
                  "--solver",
                  "line"),
              site);
      assertEquals(1, run.status(), run::printed);
      var last = JSON.readTree(run.out().lines().toList().getLast());
      assertEquals("refused", last.path("event").asString(), last::toString);
      assertTrue(last.path("result").path("edit").isNull(), last::toString);
      assertFalse(Files.exists(site.resolve("bay/covers.ae")));
      assertFalse(Files.exists(site.resolve(MAIN)));
      assertFalse(Files.exists(site.resolve("bay/data/stores/test.line/main/intervals")));
      assertEquals(LinkSite.OAK, Files.readString(site.resolve("bay/other.ae")));
    }
  }

  private static JsonNode context(byte[] bytes) {
    int length = java.nio.ByteBuffer.wrap(bytes, 9, 4).getInt();
    return JSON.readTree(java.util.Arrays.copyOfRange(bytes, 13, 13 + length));
  }

  /// Compile once with the snapshot and once without it. The design question is independent of it.
  private static SolveState state(Path site, String name) throws Exception {
    var inputs = LinkSite.inputs(site);
    var current = state(site, name, inputs);
    assertEquals(current, state(site, name, new EditorInputs(Optional.empty(), inputs.registry())));
    return current;
  }

  private static SolveState state(Path site, String name, EditorInputs inputs) throws Exception {
    var result = WorldSolverFixture.jobs(site).engine().compileForEditor(inputs, Map.of());
    return result.bound().orElseThrow().elements().stream()
        .filter(element -> element.name().equals("bay." + name))
        .findFirst()
        .orElseThrow()
        .solved()
        .get("answer");
  }

  private static List<String> designFiles(JsonNode result) {
    var paths = new ArrayList<String>();
    for (var entry : result.path("edit").path("documentChanges")) {
      if (entry.path("kind").asString().equals("designFile")) {
        paths.add(
            Path.of(java.net.URI.create(entry.path("uri").asString())).getFileName().toString());
      }
    }
    return paths;
  }

  private static JsonNode single(Path site, String target) throws IOException {
    return run(site, "solve", target, "--component", "test.line", "--solver", "line")
        .path("result");
  }

  private static List<JsonNode> stale(Path site) throws IOException {
    var offers = new ArrayList<JsonNode>();
    run(site, "solve", "--stale").path("review").forEach(offers::add);
    return List.copyOf(offers);
  }

  /// Compare both the real starts and their corresponding review entries in solve order.
  private static List<JsonNode> stale(Path site, String... expected) throws IOException {
    var run =
        CaseFiles.run(
            LinkSite.command(site, "--json", "solve", "--assembly", "bay", "--stale"), site);
    assertEquals(0, run.status(), run::printed);
    var events = run.out().lines().map(JSON::readTree).toList();
    var jobs = events.stream().filter(e -> e.path("event").asString().equals("job")).toList();
    assertEquals(
        List.of(expected),
        jobs.stream()
            .map(e -> SolveStaleConformanceTest.local(e.path("element").asString()))
            .toList());
    var offers = new ArrayList<JsonNode>();
    events.getLast().path("review").forEach(offers::add);
    assertEquals(
        jobs.stream().map(e -> e.path("job")).toList(),
        offers.stream().map(e -> e.path("job")).toList());
    return List.copyOf(offers);
  }

  private static JsonNode run(Path site, String... arguments) throws IOException {
    var command = new ArrayList<>(List.of("--json"));
    command.addAll(List.of(arguments));
    command.addAll(List.of("--assembly", "bay"));
    var run = CaseFiles.run(LinkSite.command(site, command.toArray(String[]::new)), site);
    assertEquals(0, run.status(), run::printed);
    var last = JSON.readTree(run.out().lines().toList().getLast());
    assertEquals("finished", last.path("event").asString(), last::toString);
    return last;
  }

  /// The private test owns the site from approval to commit.
  private static void accept(Path site, List<JsonNode> results) throws IOException {
    approve(site, results);
    var offers = results.stream().map(WorldSolverFixture::offer).toList();
    var review = StaleAcceptance.WorldReview.read(site, offers);
    assertEquals(Optional.empty(), review.check());
    review.commit();
  }

  private static void approve(Path site, List<JsonNode> results) throws IOException {
    var request = JSON.createObjectNode();
    request.putObject("open");
    var entries = request.putArray("offers");
    results.forEach(entries::add);
    var output = new ByteArrayOutputStream();
    var error = new ByteArrayOutputStream();
    int status =
        Ae.run(
            LinkSite.command(site, "--json", "check-solve"),
            site,
            new ByteArrayInputStream(JSON.writeValueAsBytes(request)),
            new Ae.Output(
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(error, true, StandardCharsets.UTF_8),
                Ansi.OFF));
    var text = output.toString(StandardCharsets.UTF_8);
    assertEquals(0, status, () -> text + error.toString(StandardCharsets.UTF_8));
    assertEquals("approved", JSON.readTree(text).path("event").asString(), text);
  }
}

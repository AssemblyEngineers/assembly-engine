package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Runs `ae` on a site with a deck and a pier, whose solvers ask for each other's kind. Neither
/// names the other, so both can be solved in either order.
class SolverPeersLifecycleConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PIER =
      "pier north {\n  at = { min = [2, 0, 2] max = [2, 0, 2] }\n}\n";
  private static final String DECK = "deck main {\n  at = { min = [2, 1, 2] max = [6, 1, 2] }\n}\n";

  @TempDir Path temporary;
  private Path site;

  @Test
  void bothSolveTogetherOrOneByOneInEitherOrderAndGiveTheSameBytes() throws Exception {
    lay();
    solveStale();
    assertEquals(List.of(), pending());
    var together = written();
    assertEquals(
        List.of("data/solved/main.answer", "data/solved/north.answer"),
        together.keySet().stream().filter(path -> path.startsWith("data/solved/")).toList());

    lay();
    solve("main", "deck");
    assertEquals(List.of("AE3005 absent north"), pending());
    solve("north", "pier");
    assertEquals(together, written());

    lay();
    solve("north", "pier");
    solve("main", "deck");
    assertEquals(together, written());
  }

  @Test
  void storedAnswersStayCurrentAcrossBoxSpellingsAndTemplateInputs() throws Exception {
    lay();
    solveStale();
    Path answers = site.resolve("bay/data/solved");
    var before = CaseFiles.read(answers);
    for (String design :
        List.of(
            DECK,
            "deck main { at = { at = [2, 1, 2] size = [5, 1, 1] } }",
            """
            template deck strip(start, span) {
              at = { at = $start size = $span }
            }
            deck main = strip(start = [2, 1, 2], span = [5, 1, 1])
            """)) {
      Files.writeString(site.resolve("bay/decks.ae"), design);
      var plan = last("plan");
      Path cells = site.resolve(plan.path("path").asString()).resolve("cells");
      assertTrue(Files.notExists(cells) || CaseFiles.read(cells).isEmpty(), plan::toString);
      assertEquals(List.of(), pending());
      CaseFiles.assertSameFiles(before, CaseFiles.read(answers));
    }
  }

  @Test
  void aChangedMemberOfEitherMakesBothStale() throws Exception {
    for (var edit :
        Map.of(
                "piers.ae", "pier north {\n  at = { min = [2, 0, 2] max = [3, 0, 2] }\n}\n",
                "decks.ae", "deck main {\n  at = { min = [2, 1, 2] max = [7, 1, 2] }\n}\n")
            .entrySet()) {
      lay();
      solveStale();

      Files.writeString(site.resolve("bay").resolve(edit.getKey()), edit.getValue());

      assertEquals(List.of("AE3005 stale main", "AE3005 stale north"), pending(), edit.getKey());
      solveStale();
      assertEquals(List.of(), pending(), edit.getKey());
    }
  }

  @Test
  void solvingOneAgainWithoutAChangeLeavesTheOtherCurrent() throws Exception {
    lay();
    solveStale();
    var first = written();

    solve("main", "deck");

    assertEquals(List.of(), pending());
    assertEquals(first, written());
  }

  /// The moved file records a peer of the name its element has now. Were that taken for damage, no
  /// solve of the site would run until the file was deleted by hand.
  @Test
  void anElementThatTakesAPeersNameWithItsSolvedFileIsSolvedAgain() throws Exception {
    lay();
    solveStale();

    Files.delete(site.resolve("bay/decks.ae"));
    Files.delete(site.resolve("bay/data/solved/main.answer"));
    Files.move(
        site.resolve("bay/data/solved/north.answer"), site.resolve("bay/data/solved/main.answer"));
    var piers = site.resolve("bay/piers.ae");
    Files.writeString(piers, Files.readString(piers).replace("north", "main"));

    assertEquals(List.of("AE3005 stale main"), pending());
    solveStale();
    assertEquals(List.of(), pending());
  }

  private void lay() throws IOException {
    site = temporary.toRealPath();
    var change = JSON.createObjectNode();
    var files = change.putObject("files");
    files.put("piers.ae", PIER);
    files.put("decks.ae", DECK);
    files.putNull("library/peers/inland.ae");
    files.putNull("library/others/remote.ae");
    QuerySite.base(QuerySite.PEERS).changed(change).layWorld(site);
  }

  /// Solves every pending element and accepts the whole review set.
  private void solveStale() throws Exception {
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (JsonNode result : last("solve", "--stale").path("review")) {
      offers.add(WorldSolverFixture.offer(result));
    }
    accept(offers);
  }

  private void solve(String element, String solver) throws Exception {
    var result =
        last("solve", element, "--component", "fixture.peers", "--solver", solver).path("result");
    assertEquals("done", result.path("outcome").asString(), result::toString);
    accept(List.of(new StaleAcceptance.Offer(element, result)));
  }

  private void accept(List<StaleAcceptance.Offer> offers) throws IOException {
    if (offers.isEmpty()) return;
    var review = StaleAcceptance.WorldReview.read(site, offers);
    assertEquals(Optional.empty(), review.check());
    review.commit();
  }

  /// The last event of a command, which has to succeed.
  private JsonNode last(String... command) throws Exception {
    var arguments = new ArrayList<>(List.of("--json"));
    arguments.addAll(List.of(command));
    var run = CaseFiles.run(QuerySite.worldCommand(arguments.toArray(String[]::new)), site);
    assertEquals(0, run.status(), run::printed);
    return JSON.readTree(run.out().lines().toList().getLast());
  }

  /// The solves a plan waits for or refuses, as code, cause and name.
  private List<String> pending() throws Exception {
    var run = CaseFiles.run(QuerySite.worldCommand("--json", "plan"), site);
    var found = new ArrayList<String>();
    for (JsonNode finding : JSON.readTree(run.out().lines().toList().getLast()).path("findings")) {
      // No element of the site sets a cell, which is a warning of every plan of it.
      if (finding.path("code").asString().equals("AE5007")) continue;
      found.add(
          "%s %s %s"
              .formatted(
                  finding.path("code").asString(),
                  finding.path("cause").asString(),
                  SolveStaleConformanceTest.local(finding.path("name").asString())));
    }
    found.sort(CodePointOrder.INSTANCE);
    return found;
  }

  /// The design files and the solved files of the site, by path.
  private Map<String, String> written() throws IOException {
    var written = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    var assembly = site.resolve("bay");
    try (Stream<Path> files = Files.walk(assembly)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        String path = assembly.relativize(file).toString().replace('\\', '/');
        written.put(path, new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
      }
    }
    written.put(StaleBindings.TABLE, Files.readString(site.resolve(StaleBindings.TABLE)));
    return written;
  }
}

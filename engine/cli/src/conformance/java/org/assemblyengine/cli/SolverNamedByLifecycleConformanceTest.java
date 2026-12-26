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

/// Runs `ae` on a site with a tunnel that guards its own box and lets in the lamp it carries and
/// the bank that fits it. The bank reads the tunnel's digest, so the tunnel is solved first.
class SolverNamedByLifecycleConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String TUNNEL =
      "tunnel main {\n  at = { min = [2, 1, 2] max = [8, 3, 4] }\n  carries = lamp\n}\n";
  private static final String LAMP = "road lamp {\n  at = { min = [3, 1, 2] max = [3, 1, 2] }\n}\n";
  private static final String BANK =
      "fit bank {\n  at = { min = [4, 1, 2] max = [4, 1, 2] }\n  fits = main\n}\n";
  private static final String STRAY =
      "cells stray {\n  box = { min = [5, 1, 2] max = [5, 1, 2] }\n  block = \"minecraft:stone\"\n}\n";
  private static final String FORK =
      "fork prong {\n  at = { min = [20, 1, 2] max = [20, 1, 2] }\n}\n";
  private static final String EXTRA =
      "fit extra {\n  at = { min = [6, 1, 2] max = [6, 1, 2] }\n  fits = main\n}\n";

  @TempDir Path temporary;
  private Path site;

  @Test
  void theGuardLetsInTheElementsThatBuildWithItsOwnerAndNoOther() throws Exception {
    lay();
    assertEquals(2, solveStale());
    assertEquals(List.of(), findings());
    assertGuard("allows = [main, lamp, bank]");

    var accepted = written();
    assertEquals(0, solveStale());
    assertEquals(accepted, written());

    Files.writeString(site.resolve("stray.ae"), STRAY);
    assertEquals(List.of("AE5001 protected stray"), findings());
  }

  @Test
  void anElementThatComesToNameTheTargetMakesItStaleAndIsLetInByItsNextSolve() throws Exception {
    lay();
    solveStale();
    var bank = written().get("data/solved/bank.answer");

    Files.writeString(site.resolve("extra.ae"), EXTRA);
    // The fits wait for the tunnel they read, which is stale.
    assertEquals(
        List.of("AE3003 dependency bank", "AE3003 dependency extra", "AE3005 stale main"),
        findings());

    // The run solves the tunnel, the new fit and the bank that waited, which comes out as it was.
    assertEquals(3, solveStale());
    assertEquals(List.of(), findings());
    assertGuard("allows = [main, lamp, bank, extra]");
    assertEquals(bank, written().get("data/solved/bank.answer"));
  }

  @Test
  void solvingOneByOneGivesTheSameBytesAsOneRun() throws Exception {
    lay();
    solveStale();
    var together = written();

    lay();
    solve("main", "bore");
    solve("bank", "shape");
    assertEquals(together, written());
  }

  /// The solve was not told of the element it adds, which names the target in the member it asked
  /// about, so its own solved file would be stale at once.
  @Test
  void aSolveThatAskedCannotAddAnElementThatNamesItsTarget() throws Exception {
    lay();
    Files.writeString(site.resolve("forks.ae"), FORK);

    var run =
        CaseFiles.run(
            QuerySite.command(
                "--json", "solve", "prong", "--component", "fixture.named", "--solver", "split"),
            site);
    var result = JSON.readTree(run.out().lines().toList().getLast()).path("result");

    assertEquals("failed", result.path("outcome").asString(), run::printed);
    var summary = result.path("report").path("summary").asString();
    assertTrue(
        summary.contains("new fit side: the solved file would be stale in the edited design"),
        summary);
  }

  private void lay() throws IOException {
    site = temporary.toRealPath();
    var change = JSON.createObjectNode();
    var files = change.putObject("files");
    files.put("tunnels.ae", TUNNEL);
    files.put("lamps.ae", LAMP);
    files.put("banks.ae", BANK);
    QuerySite.base(QuerySite.NAMED).changed(change).lay(site);
  }

  private void assertGuard(String allows) throws IOException {
    var design = Files.readString(site.resolve("tunnels.ae"));
    assertTrue(design.contains("protection main_guard {"), design);
    assertTrue(design.contains(allows), design);
  }

  /// Solves every pending element and accepts the whole review set, and gives how many were solved.
  private int solveStale() throws Exception {
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (JsonNode result : last("solve", "--stale").path("review")) {
      offers.add(new StaleAcceptance.Offer("", result));
    }
    if (!offers.isEmpty()) accept(offers);
    return offers.size();
  }

  private void solve(String element, String solver) throws Exception {
    var result =
        last("solve", element, "--component", "fixture.named", "--solver", solver).path("result");
    assertEquals("done", result.path("outcome").asString(), result::toString);
    accept(List.of(new StaleAcceptance.Offer(element, result)));
  }

  private void accept(List<StaleAcceptance.Offer> offers) throws IOException {
    assertEquals(Optional.empty(), StaleAcceptance.refusal(site, offers));
    StaleAcceptance.commit(offers);
  }

  /// The last event of a command, which has to succeed.
  private JsonNode last(String... command) throws Exception {
    var arguments = new ArrayList<>(List.of("--json"));
    arguments.addAll(List.of(command));
    var run = CaseFiles.run(QuerySite.command(arguments.toArray(String[]::new)), site);
    assertEquals(0, run.status(), run::printed);
    return JSON.readTree(run.out().lines().toList().getLast());
  }

  /// What a plan of the site finds, as code, cause and name.
  private List<String> findings() throws Exception {
    var run = CaseFiles.run(QuerySite.command("--json", "plan"), site);
    var found = new ArrayList<String>();
    for (JsonNode finding : JSON.readTree(run.out().lines().toList().getLast()).path("findings")) {
      // The elements set their stones in the air, which is a warning of every plan of the site.
      if (finding.path("code").asString().equals("AE4091")) continue;
      found.add(
          "%s %s %s"
              .formatted(
                  finding.path("code").asString(),
                  finding.path("cause").asString(),
                  finding.path("name").asString()));
    }
    found.sort(CodePointOrder.INSTANCE);
    return found;
  }

  /// The design files and the solved files of the site, by path.
  private Map<String, String> written() throws IOException {
    var written = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    try (Stream<Path> files = Files.walk(site)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        String path = site.relativize(file).toString().replace('\\', '/');
        if (path.startsWith(".ae/")) continue;
        written.put(path, new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
      }
    }
    return written;
  }
}

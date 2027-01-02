package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Compare order, payload and freshness with the same elements written separately.
class NamedRowPlanConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String MIDDLE = "  each middle(start = [4, 0, 2]) {}\n";
  private static final String ROWS =
      """
      template pier post(start, size) { at = { at = $start size = $size } }
      pier rail = post(size = [1, 1, 1]) {
        each west(start = [2, 0, 2]) {}
        each middle(start = [4, 0, 2]) {}
        each east(start = [6, 0, 2]) {}
      }
      """;

  @TempDir Path site;

  @Test
  void theLaterRowWinsAtAnOverlapInEitherOrder() throws IOException {
    PlanHashTest.oneBoxWorld(site);
    comparePlans("west", "east");
    comparePlans("east", "west");
  }

  private void comparePlans(String first, String last) throws IOException {
    String block =
        "cells patch_%s { box = { min = [2, 0, 2] max = [2, 0, 2] } block = \"minecraft:%s\" }\n";
    String firstBlock = first.equals("west") ? "stone" : "dirt";
    String lastBlock = last.equals("west") ? "stone" : "dirt";
    Path plain = plan(block.formatted(first, firstBlock) + block.formatted(last, lastBlock));
    Path expanded =
        plan(
            """
            template cells tile(start) { box = { at = $start size = [1, 1, 1] } }
            cells patch = tile(start = [2, 0, 2]) {
              each %s { block = "minecraft:%s" }
              each %s { block = "minecraft:%s" }
            }
            """
                .formatted(first, firstBlock, last, lastBlock));
    // The written designs have distinct identities even when the planned cells agree.
    assertNotEquals(plain, expanded);
    CaseFiles.assertSameFiles(
        CaseFiles.read(plain.resolve("cells")), CaseFiles.read(expanded.resolve("cells")));
    assertArrayEquals(
        Files.readAllBytes(plain.resolve("order.json")),
        Files.readAllBytes(expanded.resolve("order.json")));
    var cell = JSON.readTree(Files.readString(expanded.resolve("cells/c.0.0.json"))).get(0);
    assertEquals("bay.patch_" + last, cell.path("owner").path("element").asString());
    assertEquals("minecraft:" + lastBlock, cell.path("to").path("block").asString());
  }

  private Path plan(String design) throws IOException {
    Files.writeString(site.resolve("bay/floor.ae"), design);
    var run =
        CaseFiles.run(
            List.of(
                "--json", "plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2"),
            site);
    assertEquals(0, run.status(), run::printed);
    return site.resolve(
        JSON.readTree(run.out().lines().toList().getLast()).path("path").asString());
  }

  @Test
  void removingTheMiddleRowStalesOnlyTheSolverThatReadIt() throws Exception {
    var change = JSON.createObjectNode();
    var files = change.putObject("files");
    files.put("decks.ae", "deck main { at = { min = [2, 1, 2] max = [6, 1, 2] } }");
    files.put(
        "piers.ae",
        """
        pier rail_west { at = { min = [2, 0, 2] max = [2, 0, 2] } }
        pier rail_middle { at = { min = [4, 0, 2] max = [4, 0, 2] } }
        pier rail_east { at = { min = [6, 0, 2] max = [6, 0, 2] } }
        """);
    files.putNull("library/peers/inland.ae");
    files.putNull("library/others/remote.ae");
    var fixture = QuerySite.base(QuerySite.PEERS).changed(change);
    fixture.layWorld(site);
    solve(List.of("main", "rail_east", "rail_middle", "rail_west"));
    Path answers = site.resolve("bay/data/solved");
    var plain = CaseFiles.read(answers);

    fixture.layWorld(site);
    Path design = site.resolve("bay/piers.ae");
    Files.writeString(design, ROWS);
    solve(List.of("main", "rail_east", "rail_middle", "rail_west"));
    // The envelope includes the payload and the recorded peers of each solver.
    CaseFiles.assertSameFiles(plain, CaseFiles.read(answers));

    Files.writeString(design, ROWS.replace(MIDDLE, ""));
    // The removed element's answer would otherwise stop binding as an orphan (AE2342).
    Files.delete(answers.resolve("rail_middle.answer"));
    var result = StaleRun.compile(site, StaleRun.inputs(site)).result();
    var bound = result.bound().orElseThrow(() -> new AssertionError(result.findings()));
    assertEquals(
        List.of("bay.main", "bay.rail_east", "bay.rail_west"),
        bound.elements().stream().map(element -> element.name()).sorted().toList());
    for (var element : bound.elements()) {
      assertEquals(
          element.name().equals("bay.main") ? SolveState.STALE : SolveState.CURRENT,
          element.solved().get("answer"),
          element.name());
    }
    solve(List.of("main"));
    for (String name : List.of("rail_west.answer", "rail_east.answer")) {
      assertArrayEquals(plain.get(name), Files.readAllBytes(answers.resolve(name)));
    }
    assertNotEquals(
        Engine.solvedPayload(plain.get("main.answer"), "answer"),
        Engine.solvedPayload(Files.readAllBytes(answers.resolve("main.answer")), "answer"));
  }

  private void solve(List<String> expected) throws IOException {
    var run = CaseFiles.run(QuerySite.worldCommand("--json", "solve", "--stale"), site);
    assertEquals(0, run.status(), run::printed);
    var terminal = JSON.readTree(run.out().lines().toList().getLast());
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (JsonNode result : terminal.path("review")) {
      offers.add(WorldSolverFixture.offer(result));
    }
    assertEquals(expected, offers.stream().map(StaleAcceptance.Offer::element).sorted().toList());
    var review = StaleAcceptance.WorldReview.read(site, offers);
    assertEquals(Optional.empty(), review.check());
    review.commit();
  }
}

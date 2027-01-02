package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.function.BiConsumer;
import org.assemblyengine.engine.apply.ScriptedMod;
import tools.jackson.databind.ObjectMapper;

/// Each case starts with bay's stone at the origin and an activated, unbuilt loft.
record SharedDriftRows(
    BuilderSite site, String snapshot, BiConsumer<String, CaseFiles.Run> report) {
  private static final ObjectMapper JSON = new ObjectMapper();

  void distinctCells() throws IOException {
    placeLoftStone(1);
    apply("loft", 1);
    // The earlier snapshot still has bay's stone, but shows air where loft placed its block.
    var diff = run(0, "index diff --snapshot " + snapshot);
    assertTrue(
        diff.out().contains("(1, 64, 0) assembly loft, contributors loft.floor"),
        diff::printed);
    assertTrue(diff.out().contains("drifted: 1 of 2 records read"), diff::printed);
    report.accept("index diff on drift", diff);

    var accepted = run(0, "index accept-drift --assembly loft --snapshot " + snapshot);
    assertEquals("accepted: 1 records in a-000000000001\n", accepted.out());
    assertEquals("agrees: 1 records\n", run(0, "index diff --snapshot " + snapshot).out());

    // Expose the surviving record to identify its owner and contributors, not just its count.
    var missing = run(0, "index diff --snapshot " + site.laterSnapshot(List.of()));
    assertTrue(
        missing.out().contains("(0, 64, 0) assembly bay, contributors bay.base"),
        missing::printed);
    assertTrue(missing.out().contains("drifted: 1 of 1 records read"), missing::printed);
    report.accept("index accept-drift --assembly loft", accepted);
  }

  void sharedCell() throws IOException {
    placeLoftStone(0);
    Files.writeString(
        site.root().resolve("world.ae"), "\nyields loft { to = [bay] }\n", StandardOpenOption.APPEND);
    // Refresh the visible owner before applying loft's hidden claim at the same cell.
    apply("bay", 0);
    apply("loft", 0);
    String air = site.laterSnapshot(List.of());
    var before = run(0, "index diff --snapshot " + air);
    assertTrue(
        before.out().contains("assembly bay, contributors bay.base, loft.floor"), before::printed);
    var refused = run(1, "index accept-drift --assembly loft --snapshot " + air);
    assertTrue(refused.out().contains("AE4410"), refused::printed);
    assertTrue(refused.out().contains("bay.base, loft.floor"), refused::printed);
    assertTrue(refused.out().contains("accepted: 0 records"), refused::printed);
    assertEquals(before.out(), run(0, "index diff --snapshot " + air).out());
    report.accept("index accept-drift on shared cell", refused);
  }

  private void placeLoftStone(int x) throws IOException {
    Files.writeString(
        site.root().resolve("loft/design.ae"),
        ("cells floor { box = { min = [%d,64,0] max = [%d,64,0] }"
                + " block = \"minecraft:stone\" }\n")
            .formatted(x, x));
  }

  private void apply(String assembly, int writes) throws IOException {
    String command = "--json plan --assembly " + assembly + " --snapshot " + snapshot;
    var planned = run(0, command + " --registry " + site.registry());
    String id = JSON.readTree(planned.out().lines().toList().getLast()).path("plan_id").asString();
    long receipt = site.receipts() + 1;
    try (var mod = site.mod()) {
      var stored = site.root().resolve(".ae-world/snapshots/" + snapshot + ".json");
      mod.on("GET /v1/snapshot", new ScriptedMod.Reply(200, Files.readString(stored)));
      if (writes > 0) {
        String done = BuilderSite.done(id, receipt, ScriptedMod.LAST_POSTED, writes);
        mod.on("POST /v1/transactions", new ScriptedMod.Reply(202, done));
      }
      var applied = site.against("apply", id);
      assertEquals(0, applied.status(), applied::printed);
      assertEquals(receipt, site.receipts(), applied::printed);
    }
  }

  private CaseFiles.Run run(int status, String words) {
    var result = CaseFiles.run(List.of(words.split(" ")), site.root());
    assertEquals(status, result.status(), result::printed);
    return result;
  }
}

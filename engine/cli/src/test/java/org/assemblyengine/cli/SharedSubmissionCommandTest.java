package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Enter through the ordinary commands from a sibling of the assembly named by the plan.
class SharedSubmissionCommandTest {
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String RECEIPTS = ".ae-world/history/entries/";
  @TempDir Path root;

  @BeforeEach
  void setup() throws IOException {
    SharedPlanCommandTest.sharedWorld(root);
    Files.delete(root.resolve("bay/floor.ae"));
    var cells = root.resolve("loft/cells.ae");
    Files.writeString(cells, Files.readString(cells).replace("minecraft:dirt", "minecraft:stone"));
  }

  @Test
  void checksTheSelectedPlanBeforeContactAndRehearsesWithoutReceipts() throws IOException {
    var id = plan();
    try (var mod = new ScriptedMod()) {
      server(mod, id);
      assertEquals(
          "dry run passed: " + id + "\n", submit(0, "apply", id.substring(0, 9), "--dry-run"));
      assertFalse(Files.exists(root.resolve(RECEIPTS)));
      var before = mod.requests();
      Files.delete(root.resolve(".ae-world/plans/" + id + ".coverage.json"));
      var refused = submit(1, "apply", id);
      assertTrue(refused.contains("coverage"), refused);
      assertEquals(before, mod.requests());
      assertFalse(Files.exists(root.resolve(RECEIPTS)));
    }
  }

  @Test
  void rejectsAChangedManifestEvenWhenItNamesAnExistingSibling() throws IOException {
    var id = plan();
    var manifest = root.resolve(".ae-world/plans/" + id + "/manifest.json");
    Files.writeString(
        manifest,
        Files.readString(manifest).replace("\"assembly\":\"loft\"", "\"assembly\":\"bay\""));
    try (var mod = new ScriptedMod()) {
      server(mod, id);
      var refused = submit(1, "apply", id);
      assertTrue(refused.contains("AE4407"), refused);
      assertTrue(mod.requests().isEmpty());
      assertFalse(Files.exists(root.resolve(RECEIPTS)));
    }
  }

  @Test
  void reversesTheRecordedAssemblyAfterItsDirectoryAndPlanAreGone() throws IOException {
    var id = plan();
    try (var mod = new ScriptedMod()) {
      server(mod, id);
      assertEquals("applied: " + RECEIPTS + FIRST + "\n", submit(0, "apply", id));
      assertTrue(
          Files.readString(root.resolve(RECEIPTS + FIRST + "/receipt.json"))
              .contains("\"assembly\":\"loft\""));
      Files.delete(root.resolve("loft/cells.ae"));
      Files.delete(root.resolve("loft/assembly.ae"));
      Files.delete(root.resolve("loft"));
      Files.delete(root.resolve(".ae-world/plans/" + id + "/manifest.json"));
      var before = mod.requests();
      submit(1, "rollback", "--stage", FIRST);
      submit(1, "rollback", FIRST, "--servers", "missing.json", "--server", "other");
      assertEquals(before, mod.requests());
      assertFalse(Files.exists(root.resolve(RECEIPTS + SECOND)));
      assertEquals(
          "rolled back: " + RECEIPTS + SECOND + "\n", submit(0, "rollback", RECEIPTS + FIRST));
      assertTrue(
          Files.readString(root.resolve(RECEIPTS + SECOND + "/receipt.json"))
              .contains("\"assembly\":\"loft\""));
      assertEquals(2, mod.requests().stream().filter(route -> route.startsWith("POST ")).count());
    }
  }

  @Test
  void countsOnlyTheRecordedElementOnAReplannedSharedAssembly() throws IOException {
    var header = root.resolve("loft/assembly.ae");
    Files.writeString(header, Files.readString(header).replace("[0,0,0]", "[0,-1,0]"));
    var cells = root.resolve("loft/cells.ae");
    var tile =
        "cells tile { box = { min = [1,-1,1] max = [1,-1,1] } block = \"minecraft:stone\" }";
    Files.writeString(cells, tile);
    var id = plan();
    try (var mod = new ScriptedMod()) {
      server(mod, id);
      mod.on("GET /v1/snapshot", firstChunk());
      assertEquals("applied: " + RECEIPTS + FIRST + "\n", submit(0, "apply", id));
    }
    Files.writeString(
        cells,
        tile
            + "\n"
            + tile.replace("tile", "step").replace("[1,-1,1]", "[2,-1,1]")
            + "\n"
            + "downgrade tile { code = \"AE5009\" reason = \"The tile stays as it is.\" }");
    var args =
        List.of("plan", "--assembly", "loft", "--snapshot", "bda553", "--registry", "0fd2c7");
    var explicit = new ArrayList<>(List.of("--json"));
    explicit.addAll(args);
    var first = run(0, explicit);
    explicit.addAll(1, List.of("--events", "1"));
    assertEquals(first, run(0, explicit));
    explicit.set(2, "2");
    var second = run(0, explicit);
    var original = finished(first).members();
    var counted = finished(second).members();
    assertFalse(original.containsKey("unchanged"));
    assertEquals(new JsonInteger(1), counted.get("unchanged"));
    assertEquals(original.get("review"), counted.get("review"));
    assertEquals(original.get("plan_id"), counted.get("plan_id"));
    var warnings = ((JsonArray) original.get("findings")).elements();
    assertEquals(3, warnings.size(), first);
    var remaining = ((JsonArray) counted.get("findings")).elements();
    assertEquals(2, remaining.size(), second);
    assertTrue(warnings.containsAll(remaining), first);
    var warning = ((JsonObject) remaining.getFirst()).members();
    assertEquals(new JsonString("AE5007"), warning.get("code"));
    assertEquals(new JsonString("loft.step"), warning.get("name"));
    assertEquals(new JsonString("nothing_written"), warning.get("cause"));
    var stale = ((JsonObject) remaining.getLast()).members();
    assertEquals(new JsonString("AE5470"), stale.get("code"));
    assertEquals(new JsonString("not_raised"), stale.get("cause"));
    var text = run(0, args);
    assertTrue(text.contains("AE5470"), text);
    assertTrue(text.contains("loft.step wrote nothing"), text);
    assertFalse(text.contains("loft.tile wrote nothing"), text);
    assertTrue(text.contains("unchanged: 1 element\nplanned: .ae-world/plans/"), text);
  }

  private static JsonObject finished(String output) {
    var last = output.lines().toList().getLast();
    var result = CanonicalJson.read(last.getBytes(StandardCharsets.UTF_8));
    return (JsonObject) ((ReadResult.Accepted) result).value();
  }

  @Test
  void reversesAnIndexOnlyApplyWithoutReadingAServerFile() throws IOException {
    var header = root.resolve("loft/assembly.ae");
    Files.writeString(header, Files.readString(header).replace("[0,0,0]", "[0,-1,0]"));
    Files.writeString(
        root.resolve("loft/cells.ae"),
        "cells tile { box = { min = [1,-1,1] max = [1,-1,1] } block = \"minecraft:stone\" }");
    var id = plan();
    try (var mod = new ScriptedMod()) {
      server(mod, id);
      mod.on("GET /v1/snapshot", firstChunk());
      assertEquals("applied: " + RECEIPTS + FIRST + "\n", submit(0, "apply", id));
      assertFalse(Files.exists(root.resolve(RECEIPTS + FIRST + "/request.json")));
      Files.delete(root.resolve("servers.json"));
      var before = mod.requests();
      assertEquals("rolled back: " + RECEIPTS + SECOND + "\n", submit(0, "rollback", FIRST));
      assertEquals(before, mod.requests());
      assertFalse(Files.exists(root.resolve(RECEIPTS + SECOND + "/request.json")));
    }
  }

  @Test
  void reversesTheDoneStagesLastFirst() throws IOException {
    Files.writeString(
        root.resolve("loft/cells.ae"),
        "cells tile { box = { min = [1,0,1] max = [2,0,1] } block = \"minecraft:stone\" }");
    var id = plan("--stage", "1");
    try (var mod = new ScriptedMod()) {
      server(mod, id);
      assertEquals(
          "applied: " + RECEIPTS + FIRST + "\napplied: " + RECEIPTS + SECOND + "\n",
          submit(0, "apply", id));
      var blocked = submit(1, "rollback", FIRST);
      assertTrue(blocked.contains("AE4408") && blocked.contains(SECOND), blocked);
      var json = submit(1, "--json", "rollback", FIRST);
      assertTrue(json.contains("\"event\":\"refused\""), json);
      assertTrue(json.contains("\"code\":\"AE4408\""), json);
      assertTrue(json.contains("\"blockers\":["), json);
      assertTrue(json.contains("\"cause\":\"later_stage\""), json);
      assertTrue(json.contains("\"undo_first\":\"" + SECOND + "\""), json);
      var reversed = submit(0, "--json", "rollback", "--stage", FIRST).lines().toList();
      assertEquals(4, reversed.size());
      assertTrue(reversed.get(1).contains("\"rolls_back\":\"" + SECOND + "\""), reversed::toString);
      assertTrue(reversed.get(2).contains("\"rolls_back\":\"" + FIRST + "\""), reversed::toString);
      assertEquals(4, mod.requests().stream().filter(route -> route.startsWith("POST ")).count());
      var repeated = submit(1, "--json", "rollback", FIRST);
      assertTrue(repeated.contains("\"code\":\"AE6009\""), repeated);
      assertTrue(repeated.contains("\"cause\":\"rolled_back\""), repeated);
      var unknown = submit(1, "--json", "rollback", "r-000000000099");
      assertTrue(unknown.contains("\"code\":\"AE6009\""), unknown);
      assertTrue(unknown.contains("\"cause\":\"unknown\""), unknown);
    }
  }

  /// Publish through the CLI and use its printed plan name as the apply argument.
  private String plan(String... options) {
    var args =
        new ArrayList<>(
            List.of("plan", "--assembly", "loft", "--snapshot", "bda553", "--registry", "0fd2c7"));
    args.addAll(List.of(options));
    var output = run(0, args);
    var prefix = "planned: .ae-world/plans/";
    return output
        .lines()
        .filter(line -> line.startsWith(prefix))
        .findFirst()
        .orElseThrow(() -> new AssertionError(output))
        .substring(prefix.length());
  }

  private String submit(int status, String... arguments) {
    var args = new ArrayList<>(List.of(arguments));
    if (!args.contains("--servers"))
      args.addAll(List.of("--servers", "servers.json", "--server", "sandbox"));
    return run(status, args);
  }

  /// Both outputs are significant for a command that can report progress before a refusal.
  private String run(int status, List<String> args) {
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    int actual = Ae.run(args, root.resolve("bay"), output, output);
    var text = bytes.toString(StandardCharsets.UTF_8);
    assertEquals(status, actual, text);
    return text;
  }

  /// The confirmation reads just the first chunk of the four-chunk fixture.
  private static Reply firstChunk() throws IOException {
    try (var files = Files.list(PlanHashTest.ONE_BOX.resolve(".ae/snapshots"))) {
      var capture = CanonicalJson.read(Files.readAllBytes(files.toList().getFirst()));
      var snapshot = (JsonObject) ((ReadResult.Accepted) capture).value();
      var fields = new LinkedHashMap<>(snapshot.members());
      var box = new LinkedHashMap<>(((JsonObject) fields.get("box")).members());
      box.put("count_x", new JsonInteger(1));
      fields.put("box", new JsonObject(box));
      var chunks = ((JsonArray) fields.get("chunks")).elements();
      fields.put("chunks", new JsonArray(List.of(chunks.getFirst())));
      return new Reply(
          200, new String(CanonicalJson.write(new JsonObject(fields)), StandardCharsets.UTF_8));
    }
  }

  /// The sandbox reports the registry the plan used and acknowledges each submitted request.
  private void server(ScriptedMod mod, String id) throws IOException {
    Files.writeString(
        root.resolve("servers.json"),
        """
        {"sandbox":{"port":%d,"key":"test","sandbox":true,"sites":["%s"]}}
        """
            .formatted(mod.port(), root));
    var info =
        Path.of(System.getProperty("assembly.fixtureRoot"), "sync-protocol/info/response.json");
    mod.on("GET /v1/info", new Reply(200, Files.readString(info)));
    mod.on(
        "GET /v1/registry",
        new Reply(200, Files.readString(root.resolve(".ae-world/plans/" + id + "/registry.json"))));
    mod.on(
        "POST /v1/transactions",
        done(id, FIRST),
        done(id, SECOND),
        done(id, "r-000000000003"),
        done(id, "r-000000000004"));
  }

  /// Each fixture transaction writes one cell and echoes the exact request fingerprint.
  private static Reply done(String id, String receipt) {
    var key = id + ":" + receipt;
    var digest =
        Fingerprint.of(key.getBytes(StandardCharsets.UTF_8)).text().substring("sha256:".length());
    return new Reply(
        202,
        """
        {"cells":1,"finished_tick":1728003,"id":"tx-%s","key":"%s","request":"%s","state":"done","written":1}
        """
            .formatted(digest, key, ScriptedMod.LAST_POSTED)
            .strip());
  }
}

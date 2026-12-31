package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.apply.ScriptedMod;

/// Verify the pending refusal before completing the recorded operation explicitly.
final class WorldSettlementCases {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));

  private WorldSettlementCases() {}

  static boolean pending(Map<String, byte[]> original) {
    return pendingEntries(original).findAny().isPresent();
  }

  private static Stream<Map<String, JsonValue>> pendingEntries(Map<String, byte[]> original) {
    return original.entrySet().stream()
        .filter(file -> file.getKey().endsWith("/receipt.json"))
        .map(file ->
            ((JsonObject) ((ReadResult.Accepted) CanonicalJson.read(file.getValue())).value())
                .members())
        .filter(fields ->
            new JsonString("prepared").equals(fields.get("state"))
                || (new JsonString("done").equals(fields.get("state"))
                    && !fields.containsKey("index")));
  }

  /// Compare the world at the boundary between recovery and an independent new command.
  record Recovery(
      Path directory,
      WorldHistoryCases history,
      WorldApplyPlan plan,
      Map<String, byte[]> end,
      ScriptedMod sandbox,
      ScriptedMod live) {

    void check(Path work) throws IOException {
      var requests = new ArrayList<String>();
      Path source = directory.resolve("sandbox.requests.txt");
      if (Files.exists(source)) requests.addAll(CaseFiles.lines(source));
      if (directory.getParent().getFileName().toString().equals("apply")) requests.removeFirst();
      // Only a prepared receipt with a transaction needs info and a lookup. A completed
      // receipt or index-only operation settles entirely from recorded evidence.
      int lookups =
          Math.toIntExact(
              pendingEntries(history.original())
                  .filter(fields -> new JsonString("prepared").equals(fields.get("state")))
                  .filter(fields -> fields.containsKey("request"))
                  .count());
      assertEquals(
          requests.subList(0, 2 * lookups).stream().map(plan::output).toList(),
          sandbox.requests(),
          "requests before retry");
      assertEquals(List.of(), live.requests(), "live requests before retry");
      assertEquals(List.of(), sandbox.putText(), "protection writes before retry");
      var expected = history.expected(settledFiles());
      expected.put(WorldHistoryCases.LOCK, new byte[0]);
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    }

    /// A retry that adds a receipt changes the manifest and can reverse its target. Use the
    /// separately named fixture for the just-settled prefix, including its still-done target.
    private Map<String, byte[]> settledFiles() throws IOException {
      return switch (directory.getFileName().toString()) {
        case "reconciled-done", "reconciled-merge", "settled-apply-done" ->
            prefix("applied", "merged");
        case "settled-index-only" -> prefix("applied-index-only", "merged-index-only");
        case "settled-index-only-staged" ->
            prefix("applied-index-only-staged", "merged-index-only");
        case "settled-rollback-failed" -> prefix("rollback-failed", "merged");
        default -> end;
      };
    }

    private Map<String, byte[]> prefix(String receipts, String index) throws IOException {
      var files = new TreeMap<String, byte[]>();
      CaseFiles.read(FIXTURES.resolve("receipt/" + receipts + "/receipts"))
          .forEach((name, bytes) -> files.put("receipts/" + name, bytes));
      CaseFiles.read(FIXTURES.resolve("index/" + index + "/index"))
          .forEach((name, bytes) -> files.put("index/" + name, bytes));
      plan.project(files, history.imported());
      return files;
    }
  }

  static CaseFiles.Run run(Path work, List<String> arguments, Recovery recovery)
      throws IOException {
    var pending = pendingEntries(recovery.history().original()).findFirst();
    if (pending.isEmpty()) return CaseFiles.run(arguments, work);
    var before = CaseFiles.read(work);
    var blocked = CaseFiles.run(arguments, work);
    var entry = pending.orElseThrow();
    String operation = ((JsonString) entry.get("kind")).value();
    String id = ((JsonString) entry.get("receipt_id")).value();
    assertEquals(new CaseFiles.Run(1, refusal(arguments, operation, id), ""), blocked);
    assertEquals(List.of(), recovery.sandbox().requests(), "blocked sandbox requests");
    assertEquals(List.of(), recovery.live().requests(), "blocked live requests");
    if (arguments.contains("--dry-run")) {
      CaseFiles.assertSameFiles(before, CaseFiles.read(work));
      return blocked;
    }
    before.put(WorldHistoryCases.LOCK, new byte[0]);
    CaseFiles.assertSameFiles(before, CaseFiles.read(work));
    boolean json = arguments.contains("--json");
    var settled =
        CaseFiles.run(
            json ? List.of("--json", "world", "settle") : List.of("world", "settle"), work);
    if (settled.status() != 0) return settled;
    String expected =
        json
            ? "{\"command\":\"world settle\",\"event\":\"started\"}\n{\"event\":\"finished\"}\n"
            : "World settled.\n";
    assertEquals(new CaseFiles.Run(0, expected, ""), settled);
    recovery.check(work);
    return CaseFiles.run(arguments, work);
  }

  private static String refusal(List<String> arguments, String operation, String id) {
    String path = WorldHistoryCases.ENTRIES + id + "/receipt.json";
    String name = operation + " requires ae world settle";
    String message = "The ownership index is invalid: " + name + " (pending).";
    if (!arguments.contains("--json")) return "AE5003 pending at " + path + ": " + message + "\n";
    String command = arguments.get(1);
    String member = command.equals("apply") ? "plan_id" : "receipt_id";
    String selector = arguments.get(2);
    String server = arguments.get(arguments.indexOf("--server") + 1);
    return "{\"command\":\""
        + command
        + "\",\"event\":\"started\",\""
        + member
        + "\":\""
        + selector
        + "\",\"server\":\""
        + server
        + "\"}\n"
        + "{\"event\":\"refused\",\"findings\":[{\"cause\":\"pending\",\"code\":\"AE5003\",\"message\":\""
        + message
        + "\",\"name\":\""
        + name
        + "\",\"path\":\""
        + path
        + "\"}]}\n";
  }
}

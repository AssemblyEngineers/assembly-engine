package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Checks saved-record precedence independently of the game and compares it with the snapshot
/// fixtures.
final class RegionStorageFixtures {
  static final String FILE = "region-storage.json";

  private static final String PATH = SyncProtocolFixtures.FIXTURES + "/" + FILE;
  private static final String NEIGHBOR_CASE = "snapshot-queued-below-full-neighbor";
  private static final int HEADER_BYTES = 4096;
  private static final Pattern TABLE_ENTRY = Pattern.compile("[0-9a-f]{8}");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Map<String, String> EXPECTED_STATUS =
      Map.of(
          "snapshot-queued-full",
          "ok",
          "snapshot-zero-entry-queued-record",
          "unsafe",
          NEIGHBOR_CASE,
          "unsafe",
          "snapshot-queued-record-absent",
          "unreadable",
          "snapshot-held-corrupt-entry",
          "ok",
          "snapshot-short-header-no-storage-read",
          "unreadable");

  private RegionStorageFixtures() {}

  static void check(Path fixtures, List<Finding> findings) throws IOException {
    Path file = fixtures.resolve(FILE);
    if (!Files.isRegularFile(file)) {
      findings.add(new Finding(PATH, 0, "is missing"));
      return;
    }
    JsonNode scenarios;
    try {
      byte[] bytes = Files.readAllBytes(file);
      ReferenceJson.read(bytes);
      scenarios = JSON.readTree(bytes).path("scenarios");
    } catch (ReferenceJson.Refused | JacksonException e) {
      findings.add(new Finding(PATH, 0, "is not canonical JSON"));
      return;
    }
    if (!scenarios.isArray() || scenarios.size() != EXPECTED_STATUS.size()) {
      findings.add(new Finding(PATH, 0, "must list each saved-record precedence scenario once"));
      return;
    }
    checkScenarios(fixtures, scenarios, findings);
  }

  private static void checkScenarios(Path fixtures, JsonNode scenarios, List<Finding> findings)
      throws IOException {
    var missing = new TreeSet<>(EXPECTED_STATUS.keySet());
    for (JsonNode scenario : scenarios) {
      String name = scenario.path("case").asString();
      if (!missing.remove(name)) {
        findings.add(new Finding(PATH, 0, "has an unknown or repeated case " + name));
        continue;
      }
      Optional<ScenarioInput> input = ScenarioInput.parse(scenario, NEIGHBOR_CASE.equals(name));
      if (input.isEmpty()) {
        findings.add(new Finding(PATH, 0, name + " has invalid region inputs"));
        continue;
      }
      Result result = input.get().evaluate();
      checkDeclaredResult(
          name,
          scenario.path("expected_status").asString(),
          input.get().expectedLookups(),
          result,
          findings);
      checkSnapshotResult(fixtures, name, result.status(), findings);
    }
    for (String name : missing) {
      findings.add(new Finding(PATH, 0, "does not describe " + name));
    }
  }

  private static void checkDeclaredResult(
      String name, String statedStatus, int statedLookups, Result result, List<Finding> findings) {
    if (!result.status().equals(statedStatus) || !EXPECTED_STATUS.get(name).equals(statedStatus)) {
      findings.add(
          new Finding(PATH, 0, name + " computes " + result.status() + ", not " + statedStatus));
    }
    if (statedLookups != result.lookups()) {
      findings.add(
          new Finding(
              PATH,
              0,
              name
                  + " must make "
                  + result.lookups()
                  + " storage lookup(s), not "
                  + statedLookups));
    }
  }

  private static void checkSnapshotResult(
      Path fixtures, String name, String status, List<Finding> findings) throws IOException {
    Path response = fixtures.resolve(name).resolve(SyncProtocolFixtures.RESPONSE);
    if (Files.isRegularFile(response)) {
      JsonNode answer = JSON.readTree(response);
      String actual = answer.path("chunks").path(0).path("status").asString();
      if (!status.equals(actual)) {
        String path =
            SyncProtocolFixtures.FIXTURES + "/" + name + "/" + SyncProtocolFixtures.RESPONSE;
        findings.add(
            new Finding(
                path,
                0,
                "the chunk status is " + actual + ", but the region inputs require " + status));
      }
    }
  }

  private record ScenarioInput(
      int bytes,
      boolean held,
      boolean neighborsFull,
      RegionEntry target,
      Optional<RegionEntry> neighbor,
      int expectedLookups) {
    static Optional<ScenarioInput> parse(JsonNode scenario, boolean needsNeighbor) {
      JsonNode regionBytes = scenario.path("region_bytes");
      int bytes = regionBytes.asInt(-1);
      JsonNode held = scenario.path("held");
      boolean heldValue = held.asBoolean();
      var target =
          new RegionEntry(
              scenario.path("table_entry").asString(), scenario.path("storage_record").asString());
      JsonNode neighborsFull = scenario.path("neighbors_full");
      boolean neighborsFullValue = neighborsFull.asBoolean();
      JsonNode storageReads = scenario.path("storage_reads");
      int reads = storageReads.asInt(-1);
      boolean hasNeighbor =
          scenario.has("neighbor_table_entry") || scenario.has("neighbor_storage_record");
      var neighbor =
          new RegionEntry(
              scenario.path("neighbor_table_entry").asString(),
              scenario.path("neighbor_storage_record").asString());
      if (!held.isBoolean()
          || !neighborsFull.isBoolean()
          || !regionBytes.isIntegralNumber()
          || bytes < 0
          || !storageReads.isIntegralNumber()
          || reads < 0
          || !target.valid()
          || hasNeighbor != needsNeighbor
          || (hasNeighbor && !neighbor.valid())) {
        return Optional.empty();
      }
      return Optional.of(
          new ScenarioInput(
              bytes,
              heldValue,
              neighborsFullValue,
              target,
              hasNeighbor ? Optional.of(neighbor) : Optional.empty(),
              reads));
    }

    Result evaluate() {
      RecordLookup lookup = target.lookup(held, bytes);
      return switch (lookup.status()) {
        case FULL -> fullTarget(lookup.lookups());
        case BELOW_FULL -> new Result("unsafe", lookup.lookups());
        case UNGENERATED -> new Result("ungenerated", lookup.lookups());
        case UNREADABLE -> new Result("unreadable", lookup.lookups());
      };
    }

    // Neighbor readiness is relevant only after the target is known to be full.
    private Result fullTarget(int lookups) {
      if (neighbor.isEmpty()) {
        return new Result(neighborsFull ? "ok" : "unsafe", lookups);
      }
      RecordLookup adjacent = neighbor.get().lookup(false, bytes);
      return new Result(
          adjacent.status() == RecordStatus.FULL ? "ok" : "unsafe", lookups + adjacent.lookups());
    }
  }

  private record RegionEntry(String tableEntry, String savedRecord) {
    boolean valid() {
      return TABLE_ENTRY.matcher(tableEntry).matches()
          && switch (savedRecord) {
            case "full", "below_full", "absent" -> true;
            default -> false;
          };
    }

    RecordLookup lookup(boolean held, int bytes) {
      if (held) {
        return new RecordLookup(RecordStatus.FULL, 0);
      }
      if (bytes == 0) {
        return new RecordLookup(RecordStatus.UNGENERATED, 0);
      }
      if (bytes < HEADER_BYTES) {
        return new RecordLookup(RecordStatus.UNREADABLE, 0);
      }
      // A complete header permits a storage lookup. Its entry settles the result only if storage
      // has no saved record, since queued data can be newer than the table.
      RecordStatus status =
          switch (savedRecord) {
            case "full" -> RecordStatus.FULL;
            case "below_full" -> RecordStatus.BELOW_FULL;
            case "absent" ->
                tableEntry.equals("00000000") ? RecordStatus.UNGENERATED : RecordStatus.UNREADABLE;
            default -> throw new IllegalStateException("unexpected saved record " + savedRecord);
          };
      return new RecordLookup(status, 1);
    }
  }

  private enum RecordStatus {
    FULL,
    BELOW_FULL,
    UNGENERATED,
    UNREADABLE
  }

  private record RecordLookup(RecordStatus status, int lookups) {}

  private record Result(String status, int lookups) {}
}

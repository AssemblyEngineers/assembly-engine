package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Reads every case of the independently authored private-store fixture.
sealed interface PrivateStoreScenario {
  Path GOLDEN = Path.of(System.getProperty("assembly.fixtureRoot"), "solver-private-store");

  String id();

  /// The authoring API surface and legacy constructor behavior.
  record Api(String id, String level, List<String> methods, String record, String compatibility)
      implements PrivateStoreScenario {}

  /// The files and callback behavior to run against the worker.
  record Job(
      String id,
      Map<String, String> before,
      Optional<Map<String, String>> liveChange,
      Map<String, String> writes,
      boolean reads,
      Outcome outcome,
      Expected expected)
      implements PrivateStoreScenario {
    Map<String, String> after() {
      return liveChange.orElse(before);
    }
  }

  /// Isolates which store read marks the solver's result as dependent on the store.
  enum ReadProbe {
    NONE,
    ALL,
    NAMES_ONLY,
    MISSING_FILE_ONLY;

    String text() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /// The callback's intended terminal state, independent of the projected edit.
  enum Outcome {
    DONE,
    STOPPED,
    FAILED,
    CANCELLED;

    String text() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /// The expected proposal or refusal and the independent companion inventory.
  record Expected(Status status, List<String> files, Optional<String> fingerprint) {}

  /// How an ended job is projected to the client.
  enum Status {
    PLAIN,
    OFFERED,
    STORE_MODIFIED,
    STOPPED,
    FAILED,
    CANCELLED
  }

  /// A name and byte length used for limit and name validation without embedding large blobs.
  record FileSize(String name, int bytes) {}

  /// The files offered to the authoring API and whether the whole offer is valid.
  record Validation(String id, List<FileSize> files, boolean valid)
      implements PrivateStoreScenario {}

  /// A store-only disk change and the compile observations that must not change with it.
  record Planner(
      String id, Map<String, String> before, Map<String, String> after, List<String> unchanged)
      implements PrivateStoreScenario {}

  /// A directory that blocks solve admission for this component.
  record StoreRefusal(String id, String directory, JsonObject finding)
      implements PrivateStoreScenario {}

  /// A private file that cannot supply an element's raw data member.
  record Raw(String id, String path, String code, String cause) implements PrivateStoreScenario {}

  /// Fails if a named golden scenario is missing or a row was repeated.
  static List<PrivateStoreScenario> read() throws IOException {
    var rows =
        CaseFiles.lines(GOLDEN.resolve("cases.jsonl")).stream()
            .map(PrivateStoreSite::json)
            .map(PrivateStoreScenario::caseOf)
            .toList();
    var ids = rows.stream().map(PrivateStoreScenario::id).collect(Collectors.toSet());
    var required =
        Set.of(
            "authoring-surface",
            "missing-store-and-legacy-result",
            "read-only-empty-store",
            "replacement-and-creation",
            "write-only-is-guarded",
            "same-bytes-and-name-order",
            "changed-bytes-refuse",
            "added-file-refuses",
            "removed-file-refuses",
            "read-never-called",
            "stopped-no-companions",
            "failed-no-companions",
            "cancelled-no-companions",
            "flat-regular-filenames",
            "traversal-filename",
            "nested-filename",
            "absolute-filename",
            "backslash-filename",
            "duplicate-filename",
            "count-at-limit",
            "count-over-limit",
            "bytes-at-limit",
            "file-bytes-over-limit",
            "total-bytes-over-limit",
            "misplaced-component-store",
            "orphan-owner-directory",
            "element-name-is-a-component-file",
            "deeper-filename",
            "store-is-not-raw-data",
            "planning-isolation");
    assertEquals(rows.size(), ids.size(), "duplicate private-store fixture id");
    assertTrue(
        ids.containsAll(required),
        () ->
            "missing fixtures: "
                + required.stream().filter(id -> !ids.contains(id)).sorted().toList());
    return rows;
  }

  /// Parses a fixture row into the concrete operation it exercises.
  private static PrivateStoreScenario caseOf(JsonObject row) {
    String id = text(row, "id");
    return switch (text(row, "phase")) {
      case "api" ->
          new Api(
              id,
              text(row, "level"),
              strings(row, "methods"),
              text(row, "record"),
              text(row, "compatibility"));
      case "misplaced", "orphan" ->
          new StoreRefusal(id, text(row, "directory"), object(row, "finding"));
      case "raw" -> new Raw(id, text(row, "path"), text(row, "code"), text(row, "cause"));
      case "job" -> job(id, row);
      case "validation" -> new Validation(id, fileSizes(row), truth(row, "valid"));
      case "planner" ->
          new Planner(id, files(row, "before"), files(row, "after"), strings(row, "unchanged"));
      default -> throw new AssertionError("unknown fixture phase for " + id);
    };
  }

  /// Reads the before and after snapshots and the expected projection of one job.
  private static Job job(String id, JsonObject row) {
    var before = files(row, "before");
    var liveChange =
        Optional.ofNullable(row.members().get("after"))
            .map(value -> files(assertInstanceOf(JsonObject.class, value)));
    var outcome =
        Optional.ofNullable(row.members().get("outcome"))
            .map(PrivateStoreScenario::text)
            .map(value -> Outcome.valueOf(value.toUpperCase(Locale.ROOT)))
            .orElse(Outcome.DONE);

    var expected = object(row, "expected");
    var status = Status.valueOf(text(expected, "status").toUpperCase(Locale.ROOT));
    var fingerprint =
        Optional.ofNullable(expected.members().get("fingerprint")).map(PrivateStoreScenario::text);
    return new Job(
        id,
        before,
        liveChange,
        files(row, "writes"),
        truth(row, "reads"),
        outcome,
        new Expected(status, strings(expected, "files"), fingerprint));
  }

  /// Expands compact count and size fixtures into named file entries.
  private static List<FileSize> fileSizes(JsonObject row) {
    var names = Optional.ofNullable(row.members().get("names"));
    if (names.isPresent()) {
      return assertInstanceOf(JsonArray.class, names.orElseThrow()).elements().stream()
          .map(PrivateStoreScenario::text)
          .map(name -> new FileSize(name, 0))
          .toList();
    }

    int count = size(row.members().get("count"));
    List<Integer> sizes = values(row, "sizes").stream().map(PrivateStoreScenario::size).toList();
    assertTrue(sizes.size() == 1 || sizes.size() == count, "missing generated file sizes");
    return IntStream.range(0, count)
        .mapToObj(index ->
            new FileSize("file_" + index, sizes.size() == 1 ? sizes.getFirst() : sizes.get(index)))
        .toList();
  }

  private static int size(JsonValue value) {
    return Math.toIntExact(assertInstanceOf(JsonInteger.class, value).value());
  }

  private static boolean truth(JsonObject row, String key) {
    return JsonBoolean.TRUE.equals(assertInstanceOf(JsonBoolean.class, row.members().get(key)));
  }

  private static Map<String, String> files(JsonObject row, String member) {
    return files(object(row, member));
  }

  private static Map<String, String> files(JsonObject row) {
    var files = new TreeMap<String, String>();
    row.members().forEach((name, value) -> files.put(name, text(value)));
    return files;
  }

  static JsonObject object(JsonObject row, String name) {
    return assertInstanceOf(JsonObject.class, row.members().get(name));
  }

  static List<JsonValue> values(JsonObject row, String name) {
    return assertInstanceOf(JsonArray.class, row.members().get(name)).elements();
  }

  static List<String> strings(JsonObject row, String name) {
    return values(row, name).stream().map(PrivateStoreScenario::text).toList();
  }

  static String text(JsonObject row, String name) {
    return text(row.members().get(name));
  }

  private static String text(JsonValue value) {
    return assertInstanceOf(JsonString.class, value).value();
  }
}

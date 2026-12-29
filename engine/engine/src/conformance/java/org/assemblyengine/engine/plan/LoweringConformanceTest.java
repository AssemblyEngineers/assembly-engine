package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.store.StoredNames;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/lowering` through the planner. Each case's
/// site is laid over the base's in a fresh directory and planned against its one stored snapshot
/// and registry dump, with the jars its lock names loaded and their lowerers run. A published plan
/// must have the findings of `findings.txt`, and the elements, roles, written cells with their
/// co-owners and conflict cells of `plan.txt`, a cell planned to air being a `clear` cell; a
/// refusal the findings of `findings.txt`; and a thrown case a throwable whose chain of causes is
/// `thrown.txt`, with nothing under `.ae/` written. The cases are found by listing the directory,
/// so a new case runs without a change here and an empty directory fails.
class LoweringConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "lowering");
  private static final String BASE = "base";
  private static final String BUILD = Fingerprint.of(new byte[0]).text();

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(p -> !p.getFileName().toString().equals(BASE))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the lowering fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static void run(Path directory) throws IOException {
    Path site = Files.createTempDirectory("lowering-case");
    try {
      lay(FIXTURES.resolve(BASE).resolve("site"), site);
      lay(directory.resolve("site"), site);
      storeLocks(site);
      var planner = new Planner(site, BUILD);
      DigestPrefix snapshot = stored(site, ".ae/snapshots");
      DigestPrefix registry = stored(site, ".ae/registry");
      Path thrown = directory.resolve("thrown.txt");
      Path findings = directory.resolve("findings.txt");
      Path plan = directory.resolve("plan.txt");

      if (Files.exists(thrown)) {
        SortedMap<String, byte[]> before = files(site.resolve(".ae"));
        Throwable failure = assertThrows(Throwable.class, () -> planner.plan(snapshot, registry));
        var chain = new ArrayList<String>();
        for (Throwable link = failure; link != null; link = link.getCause()) {
          chain.add(link.getClass().getName());
        }
        assertEquals(lines(thrown), chain, "the thrown chain of causes");
        assertSameFiles(before, files(site.resolve(".ae")));
        return;
      }

      Outcome<Planned> outcome = planner.plan(snapshot, registry);
      List<String> expected = Files.exists(findings) ? lines(findings) : List.of();
      if (!Files.exists(plan)) {
        assertInstanceOf(Outcome.Refused.class, outcome, outcome.toString());
        var refused = (Outcome.Refused<Planned>) outcome;
        assertEquals(expected, described(refused.findings()), "the refusal's findings");
        return;
      }

      var published =
          assertInstanceOf(
              Planned.class,
              assertInstanceOf(Outcome.Done.class, outcome, outcome.toString()).value());
      assertEquals(expected, described(published.findings()), "the plan's findings");
      Path messages = directory.resolve("messages.txt");
      if (Files.exists(messages)) {
        assertEquals(
            lines(messages),
            published.findings().stream().map(Finding::message).toList(),
            "the findings' messages");
      }

      Path planDirectory = site.resolve(published.path());
      JsonObject manifest = object(Files.readAllBytes(planDirectory.resolve("manifest.json")));
      // A finding of a code the catalog gives the severity warning does not block the plan.
      boolean blocks = published.findings().stream().anyMatch(f -> !f.code().warning());
      assertEquals(
          blocks ? JsonBoolean.TRUE : JsonBoolean.FALSE,
          manifest.members().get("blocking"),
          "blocking");
      assertEquals(lines(plan), planLines(manifest, planDirectory), "the plan");
      if (directory.getFileName().toString().startsWith("data-file-library")) {
        replayLibrary(site, manifest);
      }
    } finally {
      delete(site);
    }
  }

  /// Replays the published manifest with and without a new entry in its locked library.
  private static void replayLibrary(Path site, JsonObject manifest) throws IOException {
    JsonArray paths = assertInstanceOf(JsonArray.class, manifest.members().get("data_files"));
    var listed = paths.elements().stream().map(LoweringConformanceTest::string).toList();
    String model = string(manifest.members().get("model"));
    assertEquals(model, ModelHash.read(site, listed).orElseThrow());

    Path data = site.resolve(listed.getFirst()).getParent();
    Path solved = Files.createDirectory(data.resolve("solved")).resolve("tablet.grade");
    Files.writeString(solved, "new result");
    assertTrue(ModelHash.read(site, listed).isEmpty());
    Files.delete(solved);
    assertEquals(model, ModelHash.read(site, listed).orElseThrow());
  }

  /// The fixture lists the manifest declarations first, then writes and clears, then conflicts.
  private static List<String> planLines(JsonObject manifest, Path planDirectory)
      throws IOException {
    var lines = new ArrayList<String>();
    appendManifestLines(manifest, lines);
    var cells = readCellLines(planDirectory.resolve("cells"));
    cells.values().stream()
        .filter(cell -> !cell.conflict())
        .map(CellLine::text)
        .forEach(lines::add);
    cells.values().stream().filter(CellLine::conflict).map(CellLine::text).forEach(lines::add);
    return lines;
  }

  private static void appendManifestLines(JsonObject manifest, List<String> lines) {
    for (JsonValue element :
        assertInstanceOf(JsonArray.class, manifest.members().get("elements")).elements()) {
      lines.add("element " + string(element));
    }

    var roles = assertInstanceOf(JsonObject.class, manifest.members().get("roles")).members();
    for (String name : sorted(roles).keySet()) {
      var declaration = assertInstanceOf(JsonObject.class, roles.get(name)).members();
      boolean scoped =
          assertInstanceOf(JsonBoolean.class, declaration.get("scoped")) == JsonBoolean.TRUE;
      lines.add("role " + name + " " + string(declaration.get("class")) + " " + scoped);
    }

    if (manifest.members().containsKey("data_files")) {
      for (JsonValue file :
          assertInstanceOf(JsonArray.class, manifest.members().get("data_files")).elements()) {
        lines.add("data " + string(file));
      }
    }
  }

  /// All cell kinds share a position index so a conflict and a write cannot claim the same cell.
  private static SortedMap<CellPosition, CellLine> readCellLines(Path directory)
      throws IOException {
    var cells = new TreeMap<CellPosition, CellLine>(BOTTOM_UP);
    if (!Files.isDirectory(directory)) {
      return cells;
    }
    try (Stream<Path> files = Files.list(directory)) {
      for (Path file : files.sorted().toList()) {
        for (JsonValue value :
            assertInstanceOf(JsonArray.class, read(Files.readAllBytes(file))).elements()) {
          var cell = assertInstanceOf(JsonObject.class, value).members();
          CellPosition at = CellPosition.read(cell.get("at"));
          assertEquals(
              null, cells.put(at, CellLine.from(cell, at)), "a cell given twice at " + at.text());
        }
      }
    }
    return cells;
  }

  /// The fixture text and the output group to which it belongs.
  private record CellLine(boolean conflict, String text) {
    static CellLine from(Map<String, JsonValue> cell, CellPosition at) {
      String position = at.text();
      if (cell.get("kind").equals(new JsonString("conflict"))) {
        var elements = assertInstanceOf(JsonArray.class, cell.get("elements")).elements();
        String owners =
            String.join(" ", elements.stream().map(LoweringConformanceTest::string).toList());
        return new CellLine(true, "conflict " + position + " " + owners);
      }

      boolean clears = cell.get("kind").equals(new JsonString("clear"));
      assertTrue(
          clears || cell.get("kind").equals(new JsonString("write")),
          "a lowering case has only write, clear and conflict cells");
      String owner =
          cell.get("owner") instanceof JsonObject o
              ? string(o.members().get("element")) + " " + string(o.members().get("role"))
              : "- -";
      var coOwners = new ArrayList<String>();
      if (cell.get("co_owners") != null) {
        assertInstanceOf(JsonArray.class, cell.get("co_owners"))
            .elements()
            .forEach(name -> coOwners.add(" " + string(name)));
      }
      String write =
          (clears ? "clear " : "write ")
              + position
              + " "
              + (clears ? "" : content(cell.get("to")) + " ")
              + content(cell.get("from"))
              + " "
              + owner
              + String.join("", coOwners);
      return new CellLine(false, write);
    }
  }

  /// The coordinates as serialized in the plan, before sorting by height.
  private record CellPosition(long x, long y, long z) {
    static CellPosition read(JsonValue value) {
      var coordinates = assertInstanceOf(JsonArray.class, value).elements();
      assertEquals(3, coordinates.size(), "a cell position has three coordinates");
      return new CellPosition(
          assertInstanceOf(JsonInteger.class, coordinates.get(0)).value(),
          assertInstanceOf(JsonInteger.class, coordinates.get(1)).value(),
          assertInstanceOf(JsonInteger.class, coordinates.get(2)).value());
    }

    String text() {
      return x + " " + y + " " + z;
    }
  }

  // Cells from the bottom up, by y, then z, then x.
  private static final Comparator<CellPosition> BOTTOM_UP =
      Comparator.comparingLong(CellPosition::y)
          .thenComparingLong(CellPosition::z)
          .thenComparingLong(CellPosition::x);

  // A content as the fixtures write it: its block, then its properties in code point order.
  private static String content(JsonValue value) {
    var content = assertInstanceOf(JsonObject.class, value).members();
    var properties =
        sorted(assertInstanceOf(JsonObject.class, content.get("properties")).members());
    String block = string(content.get("block"));
    if (properties.isEmpty()) {
      return block;
    }
    var joined = new ArrayList<String>();
    properties.forEach((name, v) -> joined.add(name + "=" + string(v)));
    return block + "[" + String.join(",", joined) + "]";
  }

  private static SortedMap<String, JsonValue> sorted(Map<String, JsonValue> members) {
    var sorted = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    sorted.putAll(members);
    return sorted;
  }

  private static String string(JsonValue value) {
    return assertInstanceOf(JsonString.class, value).value();
  }

  private static JsonObject object(byte[] bytes) {
    return assertInstanceOf(JsonObject.class, read(bytes));
  }

  private static JsonValue read(byte[] bytes) {
    ReadResult result = CanonicalJson.read(bytes);
    JsonValue value =
        assertInstanceOf(ReadResult.Accepted.class, result, result.toString()).value();
    assertFalse(value instanceof JsonNull, "a plan file holds a value");
    return value;
  }

  /// A finding as `findings.txt` writes it: code, cause, path, place and named part.
  private static List<String> described(List<Finding> findings) {
    return findings.stream()
        .map(finding -> {
          String named = finding instanceof Finding.Named n ? n.name() : "-";
          return finding.code().text()
              + " "
              + finding.cause().text()
              + " "
              + place(finding.place())
              + " "
              + named;
        })
        .toList();
  }

  private static String place(Place place) {
    return switch (place) {
      case Place.None _ -> "- -";
      case Place.WholeFile file -> file.path() + " -";
      case Place.Position at -> at.path() + " " + at.line() + ":" + at.column();
    };
  }

  // The digest the one stored file of a directory is named by.
  private static DigestPrefix stored(Path site, String directory) throws IOException {
    assertEquals(
        1, StoredNames.files(site.resolve(directory)).size(), "one stored file in " + directory);
    return StoredNames.selector(site.resolve(directory));
  }

  // Gives the site's snapshot store its three empty lock files, as a store a fetch made holds them,
  // so the lock a plan takes creates no file in a case that compares the site's files.
  private static void storeLocks(Path site) throws IOException {
    Path store = site.resolve(".ae/snapshots");
    if (Files.isDirectory(store)) {
      for (String lock : List.of(".fetch.lock", ".plan.lock", ".prune.lock")) {
        Files.write(store.resolve(lock), new byte[0]);
      }
    }
  }

  // Copies every file under a directory to the same place under another, replacing what is there.
  private static void lay(Path from, Path to) throws IOException {
    for (Map.Entry<String, byte[]> file : files(from).entrySet()) {
      Path target = to.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      Files.write(target, file.getValue());
    }
  }

  private static SortedMap<String, byte[]> files(Path directory) throws IOException {
    var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    if (!Files.isDirectory(directory)) {
      return files;
    }
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            directory.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
      }
    }
    return files;
  }

  private static void assertSameFiles(
      SortedMap<String, byte[]> expected, SortedMap<String, byte[]> actual) {
    assertEquals(expected.keySet(), actual.keySet(), "the files under .ae/");
    expected.forEach((path, bytes) -> assertArrayEquals(bytes, actual.get(path), path));
  }

  private static List<String> lines(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8).lines().toList();
  }

  private static void delete(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }
}

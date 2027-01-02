package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.assemblyengine.world.snapshot.TiledSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the cases of `engine/conformance/fixtures/tiled-snapshots` that select snapshots in a site,
/// those with a `select.txt`, against the snapshot store: what each selector selects or why it is
/// refused, the candidates of a refused selector, the tick, tiles and chunks of what it selects,
/// the fingerprint of its view, the content of each cell the case reads through the view a compile
/// reads, and the findings with their places. The cases of regions and fetches are run by
/// `TiledFetchConformanceTest`, those of compiles by `TiledSnapshotsCacheConformanceTest`, and
/// those of prunes by the command that makes them. It fails when the directory holds no case it
/// runs. It also pins that a fetch into a store that lacks its lock files makes them, which no
/// fixture of this contract can show.
class TiledSnapshotsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tiled-snapshots");
  private static final Path POOL = FIXTURES.resolve("pool");
  private static final String NONE = "-";
  private static final String UNKNOWN = "unknown";

  @TestFactory
  Stream<DynamicTest> everySiteCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(directory -> Files.isRegularFile(directory.resolve("select.txt")))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the tiled snapshots fixtures hold no case that selects");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  @Test
  void aFetchIntoAStoreThatLacksItsLockFilesMakesThemBeforeItAsksTheServer() throws Exception {
    Path site = Files.createTempDirectory("tiled-snapshots-fetch");
    try (var server = new FakeServer(503, new byte[0])) {
      Files.createDirectories(site.resolve(".ae/snapshots"));
      String servers =
          "{\"main\": {\"key\": \"c3RvcmUta2V5LWZvci1maXh0dXJlcw==\", \"port\": "
              + server.port()
              + ", \"sandbox\": false, \"sites\": [\""
              + JsonPaths.inString(site.toString())
              + "\"]}}";
      Files.writeString(site.resolve("servers.json"), servers, StandardCharsets.UTF_8);

      Outcome<String> refused =
          new SnapshotStore(site)
              .fetchSnapshot(
                  "servers.json", "main", new SnapshotBox("minecraft:overworld", 0, 0, 1, 1))
              .map(FetchedSnapshot::path);

      assertInstanceOf(Outcome.Refused.class, refused);
      try (Stream<Path> store = Files.list(site.resolve(".ae/snapshots"))) {
        assertEquals(
            List.of(".fetch.lock", ".plan.lock", ".prune.lock"),
            store.map(file -> file.getFileName().toString()).sorted().toList());
      }

      // The fetch has ended, so its lock is free for a prune to take.
      Path lock = site.resolve(".ae/snapshots/.fetch.lock");
      assertFalse(LockHolder.held(lock), "the fetch lock is released");
    } finally {
      delete(site);
    }
  }

  /// The site a case's `site.txt` lays out of the pool, and the dimension it gives the site.
  private record Laid(Path site, Optional<String> dimension) {}

  private void run(Path directory) throws IOException {
    Path site = Files.createTempDirectory("tiled-snapshots-case");
    try {
      Laid laid = lay(directory, site);
      var lines = new ArrayList<String>();
      var findings = new ArrayList<String>();
      var views = new ArrayList<String>();
      for (String selector : lines(directory.resolve("select.txt"))) {
        lines.add("select " + selector);
        select(laid, selector, cells(directory), lines, findings).ifPresent(views::add);
      }
      if (views.size() > 1) {
        lines.add(views.stream().distinct().count() == 1 ? "views agree" : "views differ");
      }

      assertEquals(lines(directory.resolve("expected.txt")), lines, "expected.txt");
      Path stated = directory.resolve("findings.txt");
      assertEquals(Files.exists(stated) ? lines(stated) : List.of(), findings, "findings.txt");
    } finally {
      delete(site);
    }
  }

  /// Selects one snapshot, adds its lines and findings, and gives its view's fingerprint when the
  /// selector selects a file the reader accepts.
  private Optional<String> select(
      Laid laid, String selector, List<Position> cells, List<String> lines, List<String> findings)
      throws EngineIoException {
    DigestPrefix prefix = DigestPrefix.parse(selector).orElseThrow();
    var store = new SnapshotStore(laid.site());
    Outcome<SnapshotLoad> outcome = store.loadSnapshot(prefix);
    if (outcome instanceof Outcome.Refused<SnapshotLoad> refused) {
      lines.add("refused");
      Finding finding = refused.findings().getFirst();
      if (finding.place() instanceof Place.None) {
        List<String> candidates = store.snapshotCandidates(prefix);
        lines.add("candidates " + (candidates.isEmpty() ? NONE : String.join(",", candidates)));
      }
      refused.findings().forEach(f -> findings.add(line(f)));
      return Optional.empty();
    }

    SnapshotLoad loaded = ((Outcome.Done<SnapshotLoad>) outcome).value();
    SnapshotTiles snapshot = loaded.snapshot();
    boolean manifest = snapshot instanceof TiledSnapshot;
    lines.add("selected " + (manifest ? "manifest " : "snapshot ") + loaded.digest());
    lines.add("tick " + snapshot.tick());
    if (manifest) {
      lines.add("tiles " + snapshot.tiles().size());
    }
    lines.add("chunks " + snapshot.tiles().stream().mapToInt(t -> t.chunks().size()).sum());

    // A compile of a site of another dimension gives the site's cells no content, and reads no
    // cell of the snapshot.
    boolean other = laid.dimension().filter(d -> !d.equals(snapshot.dimension())).isPresent();
    if (other) {
      lines.add("other dimension");
      findings.add(line(StoredFindings.otherDimension(loaded, prefix.digits())));
    }

    String view = fingerprint(snapshot);
    lines.add("view " + view);
    var read = new SnapshotView(snapshot);
    for (Position at : cells) {
      String content = other ? UNKNOWN : read.read(at).map(this::described).orElse(UNKNOWN);
      lines.add("cell " + at.x() + "," + at.y() + "," + at.z() + " " + content);
    }
    return Optional.of(view);
  }

  /// The fingerprint of the view: the canonical object of its chunks in key order, each with its
  /// position, its status and the fingerprint of its palette and runs, and its dimension, height
  /// and `min_y`.
  private String fingerprint(SnapshotTiles snapshot) {
    List<SnapshotChunk> chunks =
        snapshot.tiles().stream()
            .flatMap(tile -> tile.chunks().stream())
            .sorted(
                Comparator.comparingInt((SnapshotChunk c) -> c.chunk().cz())
                    .thenComparingInt(c -> c.chunk().cx()))
            .toList();

    var listed = new ArrayList<JsonValue>();
    for (SnapshotChunk chunk : chunks) {
      listed.add(
          new JsonArray(
              List.of(
                  new JsonInteger(chunk.chunk().cx()),
                  new JsonInteger(chunk.chunk().cz()),
                  new JsonString(status(chunk)),
                  new JsonString(content(snapshot, chunk)))));
    }

    var view = new LinkedHashMap<String, JsonValue>();
    view.put("chunks", new JsonArray(listed));
    view.put("dimension", new JsonString(snapshot.dimension()));
    view.put("height", new JsonInteger(snapshot.height()));
    view.put("min_y", new JsonInteger(snapshot.minY()));
    return Fingerprint.of(new JsonObject(view)).text();
  }

  private static String status(SnapshotChunk chunk) {
    return switch (chunk) {
      case SnapshotChunk.Ok _ -> "ok";
      case SnapshotChunk.Missing missing -> missing.status().name().toLowerCase(Locale.ROOT);
    };
  }

  /// The fingerprint of an `ok` chunk's palette and runs as the protocol writes them, or nothing
  /// for a chunk that holds no cells.
  private static String content(SnapshotTiles snapshot, SnapshotChunk chunk) {
    if (!(chunk instanceof SnapshotChunk.Ok)) {
      return "";
    }

    var area = new Snapshot.Area(chunk.chunk().cx(), chunk.chunk().cz(), 1, 1);
    byte[] written =
        new Snapshot(
                snapshot.dimension(),
                snapshot.tick(),
                snapshot.minY(),
                snapshot.height(),
                area,
                List.of(chunk))
            .toBytes();
    JsonObject root = (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(written)).value();
    var only = (JsonObject) ((JsonArray) root.members().get("chunks")).elements().getFirst();

    var cells = new LinkedHashMap<String, JsonValue>();
    cells.put("palette", only.members().get("palette"));
    cells.put("runs", only.members().get("runs"));
    return Fingerprint.of(new JsonObject(cells)).text();
  }

  /// A content as the fixtures write it: the block, then its properties in brackets.
  private String described(Content content) {
    if (content.properties().isEmpty()) {
      return content.block();
    }
    return content.block()
        + content.properties().entrySet().stream()
            .map(property -> property.getKey() + "=" + property.getValue())
            .collect(Collectors.joining(",", "[", "]"));
  }

  /// A finding as `findings.txt` holds it: the code, the cause, the name and the place.
  private static String line(Finding finding) {
    String name = finding instanceof Finding.Named named ? named.name() : NONE;
    String place = finding.place() instanceof Place.WholeFile file ? file.path() : NONE;
    return finding.code().text() + " " + finding.cause().text() + " " + name + " " + place;
  }

  /// Lays the files `site.txt` names out of the pool, each under the name the site gives it.
  private static Laid lay(Path directory, Path site) throws IOException {
    Optional<String> dimension = Optional.empty();
    for (String line : lines(directory.resolve("site.txt"))) {
      String[] parts = line.split(" ", -1);
      if (parts[0].equals("dimension")) {
        dimension = Optional.of(parts[1]);
        continue;
      }

      String kind = Map.of("snapshot", "snapshots", "manifest", "manifests").get(parts[0]);
      String pooled = parts.length > 2 ? parts[2] : parts[1];
      Path target = site.resolve(".ae").resolve(kind).resolve(parts[1] + ".json");
      Files.createDirectories(target.getParent());
      Files.copy(POOL.resolve(kind).resolve(pooled + ".json"), target);
    }
    return new Laid(site, dimension);
  }

  private static List<Position> cells(Path directory) throws IOException {
    Path file = directory.resolve("cells.txt");
    if (!Files.exists(file)) {
      return List.of();
    }

    var cells = new ArrayList<Position>();
    for (String line : lines(file)) {
      String[] axes = line.split(",", -1);
      cells.add(
          new Position(Long.parseLong(axes[0]), Long.parseLong(axes[1]), Long.parseLong(axes[2])));
    }
    return cells;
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

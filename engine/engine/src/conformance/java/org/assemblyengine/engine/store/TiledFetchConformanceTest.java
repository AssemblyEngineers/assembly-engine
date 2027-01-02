package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.engine.command.TileFetch;
import org.assemblyengine.engine.command.TileProgress;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotStreamRequest;
import org.assemblyengine.sync.protocol.StreamEnd;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the cases of `engine/conformance/fixtures/tiled-snapshots` that cut regions into tiles and
/// that fetch tiles from a stream: the tiles of the regions, their totals, the request digest and
/// the coverage of a design, and what a fetch asks for, reuses, stores and writes, with the finding
/// it ends with. A fetch runs against a scripted mod that answers the info and the stream the case
/// gives. The cases that select a snapshot, script editor compiles or prune are run by the commands
/// that make those. It fails when the directory holds no case of either kind it runs.
class TiledFetchConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tiled-snapshots");
  private static final Path POOL = FIXTURES.resolve("pool");
  private static final Path INFO =
      Path.of(
          System.getProperty("assembly.fixtureRoot"), "streamed-fetch", "info", "response.json");
  private static final String KEY = "c3RvcmUta2V5LWZvci1maXh0dXJlcw==";
  private static final String NONE = "-";
  // A stream that stays open is read for this long before the fetch gives up on it. The first line
  // counts from the request, so the time leaves room for a loaded agent to connect.
  private static final Duration IDLE = Duration.ofSeconds(1);

  @TestFactory
  Stream<DynamicTest> everyCaseThatCutsRegions() throws IOException {
    List<Path> cases = cases(directory -> !Files.exists(directory.resolve("frames.txt")));
    assertFalse(cases.isEmpty(), "the tiled snapshots fixtures hold no case of regions");
    return cases.stream()
        .map(
            directory -> dynamicTest(directory.getFileName().toString(), () -> regions(directory)));
  }

  @TestFactory
  Stream<DynamicTest> everyCaseThatFetches() throws IOException {
    List<Path> cases = cases(directory -> Files.exists(directory.resolve("frames.txt")));
    assertFalse(cases.isEmpty(), "the tiled snapshots fixtures hold no case of a fetch");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> fetch(directory)));
  }

  private static List<Path> cases(Predicate<Path> kind) throws IOException {
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      return entries
          .filter(directory -> Files.isRegularFile(directory.resolve("regions.txt")))
          .filter(kind)
          .sorted()
          .toList();
    }
  }

  // ---- regions

  /// A group of lines of `regions.txt`: the dimension, the regions, the box options, the design
  /// cells and whether the tiles are left out of the expected file.
  private record Group(
      String dimension,
      List<String> regions,
      List<String> options,
      List<long[]> design,
      boolean summary) {}

  private void regions(Path directory) throws IOException {
    var expected = new ArrayList<String>();
    var findings = new ArrayList<String>();
    for (Group group : groups(lines(directory.resolve("regions.txt")))) {
      expected.addAll(answer(group, findings));
      expected.add("---");
    }

    List<String> stated = lines(directory.resolve("expected.txt"));
    assertEquals(stated, expected.subList(0, expected.size() - 1), "expected.txt");
    Path file = directory.resolve("findings.txt");
    assertEquals(Files.exists(file) ? lines(file) : List.of(), findings, "findings.txt");
  }

  private static List<Group> groups(List<String> lines) {
    var groups = new ArrayList<Group>();
    var current = new ArrayList<String>();
    for (String line : lines) {
      if (line.equals("---")) {
        groups.add(group(current));
        current = new ArrayList<>();
      } else {
        current.add(line);
      }
    }

    groups.add(group(current));
    return groups;
  }

  private static Group group(List<String> lines) {
    String dimension = "minecraft:overworld";
    var regions = new ArrayList<String>();
    var options = new ArrayList<String>();
    var design = new ArrayList<long[]>();
    boolean summary = false;
    for (String line : lines) {
      String[] words = line.split(" ", 2);
      switch (words[0]) {
        case "dimension" -> dimension = words[1];
        case "region" -> regions.add(words[1]);
        case "option" -> options.add(words[1]);
        case "design" -> {
          String[] at = words[1].split(",", -1);
          design.add(new long[] {Long.parseLong(at[0]), Long.parseLong(at[1])});
        }
        case "summary" -> summary = true;
        case "resume" -> {}
        default -> throw new AssertionError("a line of regions.txt: " + line);
      }
    }
    return new Group(dimension, regions, options, design, summary);
  }

  /// The lines of the expected file for a group, and the findings it raises.
  private static List<String> answer(Group group, List<String> findings) {
    if (!group.options().isEmpty()) {
      // A box option beside a region is found before any region value is read, and names nothing.
      findings.add("AE1003 unknown_option " + NONE + " " + NONE);
      return List.of("refused");
    }

    var parsed = new ArrayList<Region>();
    for (String text : group.regions()) {
      Optional<Region> region = Region.read(text);
      if (region.isEmpty()) {
        findings.add("AE1003 invalid_value " + NONE + " " + NONE);
        return List.of("refused");
      }
      parsed.add(region.get());
    }

    if (!RegionTiles.acceptable(parsed)) {
      findings.add("AE1003 invalid_value " + NONE + " " + NONE);
      return List.of("refused");
    }
    return tiles(group, parsed);
  }

  private static List<String> tiles(Group group, List<Region> regions) {
    List<Snapshot.Area> tiles = RegionTiles.cut(regions);
    var lines = new ArrayList<String>();
    lines.add("tiles " + tiles.size());
    if (!group.summary()) {
      tiles.forEach(tile -> lines.add(text(tile)));
    }

    lines.add("chunks " + tiles.stream().mapToLong(t -> (long) t.countX() * t.countZ()).sum());
    lines.add(
        "largest " + tiles.stream().mapToLong(t -> (long) t.countX() * t.countZ()).max().orElse(0));
    byte[] body = RegionTiles.request(group.dimension(), tiles);
    lines.add("request " + StoreReader.digest(body));

    if (!group.design().isEmpty()) {
      lines.addAll(coverage(group.design(), tiles));
    }
    return lines;
  }

  /// How many design cells there are, how many lie in a chunk no tile holds, and how many have a
  /// cell in such a chunk within 16 steps of them.
  private static List<String> coverage(List<long[]> design, List<Snapshot.Area> tiles) {
    long unknown = 0;
    long gaps = 0;
    for (long[] cell : design) {
      if (!covered(tiles, Math.floorDiv(cell[0], 16), Math.floorDiv(cell[1], 16))) {
        unknown++;
      }
      if (gap(tiles, cell[0], cell[1])) {
        gaps++;
      }
    }
    return List.of("design " + design.size(), "unknown " + unknown, "margin gaps " + gaps);
  }

  private static boolean covered(List<Snapshot.Area> tiles, long cx, long cz) {
    return tiles.stream()
        .anyMatch(t ->
            cx >= t.cx()
                && cx < (long) t.cx() + t.countX()
                && cz >= t.cz()
                && cz < (long) t.cz() + t.countZ());
  }

  /// Whether some chunk no tile holds has a cell within 16 steps of the cell, counting steps along
  /// x and z only.
  private static boolean gap(List<Snapshot.Area> tiles, long x, long z) {
    for (long cx = Math.floorDiv(x - 16, 16); cx <= Math.floorDiv(x + 16, 16); cx++) {
      for (long cz = Math.floorDiv(z - 16, 16); cz <= Math.floorDiv(z + 16, 16); cz++) {
        long dx = Math.max(0, Math.max(cx * 16 - x, x - (cx * 16 + 15)));
        long dz = Math.max(0, Math.max(cz * 16 - z, z - (cz * 16 + 15)));
        if (dx + dz <= 16 && !covered(tiles, cx, cz)) {
          return true;
        }
      }
    }
    return false;
  }

  private static String text(Snapshot.Area box) {
    return box.cx() + "," + box.cz() + "," + box.countX() + "," + box.countZ();
  }

  // ---- fetches

  /// What a case's `site.txt` says besides the files: whether the server lists the site, and the
  /// protocol the mod speaks.
  private record Laid(boolean listed, String protocol) {}

  private void fetch(Path directory) throws Exception {
    Path site = Files.createTempDirectory("tiled-fetch-case");
    try (StreamingMod mod = StreamingMod.start()) {
      Laid laid = lay(directory, site);
      List<String> given = lines(directory.resolve("regions.txt"));
      Group group = group(given);
      boolean resume = given.contains("resume");
      List<Region> regions =
          group.regions().stream().map(text -> Region.read(text).orElseThrow()).toList();
      List<Snapshot.Area> tiles = RegionTiles.cut(regions);
      String requestDigest = StoreReader.digest(RegionTiles.request(group.dimension(), tiles));

      script(directory, mod, laid);
      Files.writeString(site.resolve("servers.json"), servers(site, mod, laid));
      byte[] journalBefore = journal(site, requestDigest);

      var reached = new ArrayList<TileProgress>();
      Outcome<String> outcome =
          new SnapshotStore(site)
              .fetchTiles(
                  "servers.json",
                  "main",
                  new TileFetch(group.dimension(), regions, resume),
                  reached::add,
                  IDLE)
              .map(FetchedSnapshot::path);

      var lines = new ArrayList<String>();
      var findings = new ArrayList<String>();
      describe(mod, outcome, tiles, reached, lines, findings);
      expectStores(site, outcome, requestDigest, journalBefore, reached, lines);

      assertEquals(lines(directory.resolve("expected.txt")), lines, "expected.txt");
      Path stated = directory.resolve("findings.txt");
      assertEquals(Files.exists(stated) ? lines(stated) : List.of(), findings, "findings.txt");
    } finally {
      delete(site);
    }
  }

  /// The lines of the expected file about the requests the mod got and how the fetch ended.
  private static void describe(
      StreamingMod mod,
      Outcome<String> outcome,
      List<Snapshot.Area> tiles,
      List<TileProgress> reached,
      List<String> lines,
      List<String> findings) {
    boolean info = mod.requests().stream().anyMatch(r -> r.startsWith("GET /v1/info"));
    if (info) {
      lines.add("info");
    }

    if (outcome instanceof Outcome.Refused<String> refused) {
      refused.findings().forEach(f -> findings.add(line(f)));
    }

    if (beforeTheStream(outcome)) {
      lines.add("refused");
      return;
    }

    List<Snapshot.Area> asked = asked(mod);
    lines.add("ask " + asked.size());
    asked.forEach(box -> lines.add(text(box)));
    List<Snapshot.Area> held = tiles.stream().filter(box -> !asked.contains(box)).toList();
    lines.add("reused " + held.size());
    held.forEach(box -> lines.add(text(box)));
    lines.add("result " + (outcome instanceof Outcome.Done<String> ? "complete" : "failed"));
    reached.stream()
        .filter(progress -> !progress.reused())
        .forEach(progress -> lines.add("snapshot " + digest(progress.path())));
  }

  /// Whether the fetch ended at one of the checks that come before it asks for anything.
  private static boolean beforeTheStream(Outcome<String> outcome) {
    return outcome instanceof Outcome.Refused<String> refused
        && Set.of(Code.UNKNOWN_SERVER, Code.ENVIRONMENT_UNREADABLE, Code.SYNC_PROTOCOL)
            .contains(refused.findings().getFirst().code());
  }

  private static List<Snapshot.Area> asked(StreamingMod mod) {
    if (mod.streamRequests().isEmpty()) {
      return List.of();
    }

    byte[] body = mod.streamRequests().getFirst();
    var parsed = (Parsed.Accepted<SnapshotStreamRequest>) SnapshotStreamRequest.read(body);
    return parsed.value().boxes();
  }

  /// The lines about the manifest and the journal the fetch left, whose bytes must be those of the
  /// file of the pool that has its name.
  private static void expectStores(
      Path site,
      Outcome<String> outcome,
      String requestDigest,
      byte[] journalBefore,
      List<TileProgress> reached,
      List<String> lines)
      throws IOException {
    if (beforeTheStream(outcome)) {
      return;
    }

    if (outcome instanceof Outcome.Done<String> done) {
      String name = done.value();
      lines.add("manifest " + digest(name));
      assertArrayEquals(
          Files.readAllBytes(POOL.resolve("manifests").resolve(Path.of(name).getFileName())),
          Files.readAllBytes(site.resolve(name)),
          "the manifest is the file of the pool");
    }

    byte[] journalAfter = journal(site, requestDigest);
    if (journalAfter.length > 0 && !reached.isEmpty()) {
      lines.add("journal " + requestDigest);
      assertArrayEquals(
          Files.readAllBytes(POOL.resolve("fetches").resolve(requestDigest + ".json")),
          journalAfter,
          "the journal is the file of the pool");
    }
    if (journalBefore.length > 0 && journalAfter.length == 0) {
      lines.add("journal removed " + requestDigest);
    }
  }

  private static byte[] journal(Path site, String requestDigest) throws IOException {
    Path file = site.resolve(".ae/fetches").resolve(requestDigest + ".json");
    return Files.exists(file) ? Files.readAllBytes(file) : new byte[0];
  }

  private static String digest(String path) {
    String name = Path.of(path).getFileName().toString();
    return name.substring(0, name.length() - ".json".length());
  }

  /// Answers the info and the stream as the case says: the frames of `frames.txt`, in the order
  /// they arrive, and the end frame its last line gives.
  private static void script(Path directory, StreamingMod mod, Laid laid) throws IOException {
    byte[] info = Files.readAllBytes(INFO);
    String text =
        new String(info, StandardCharsets.UTF_8)
            .replace("\"protocol\":\"0.2.0\"", "\"protocol\":\"" + laid.protocol() + "\"");
    mod.info(200, text.getBytes(StandardCharsets.UTF_8));

    List<String> rows = lines(directory.resolve("frames.txt"));
    if (rows.equals(List.of("none"))) {
      return;
    }

    var chunks = new ArrayList<byte[]>();
    int frames = 0;
    StreamingMod.Ending ending = StreamingMod.Ending.CLOSE;
    for (String row : rows) {
      if (row.startsWith("frame ")) {
        chunks.add(
            line(
                Files.readAllBytes(POOL.resolve("snapshots").resolve(row.substring(6) + ".json"))));
        frames++;
        continue;
      }
      chunks.add(line(end(row, frames)));
      ending = row.endsWith(" open") ? StreamingMod.Ending.HOLD_OPEN : StreamingMod.Ending.CLOSE;
    }
    mod.stream(200, chunks, ending);
  }

  /// The end frame a line of `frames.txt` stands for.
  private static byte[] end(String row, int frames) {
    return switch (row) {
      case "end complete", "end complete open" -> new StreamEnd.Complete(frames).toBytes();
      case "end failed fault" -> StreamEnd.fault(frames, "the mod broke").toBytes();
      case "end failed stopped" -> StreamEnd.stopped(frames, "the server is stopping").toBytes();
      default -> throw new AssertionError("a line of frames.txt: " + row);
    };
  }

  private static byte[] line(byte[] bytes) {
    byte[] line = Arrays.copyOf(bytes, bytes.length + 1);
    line[bytes.length] = '\n';
    return line;
  }

  private static String servers(Path site, StreamingMod mod, Laid laid) {
    String listed = laid.listed() ? site.toString() : site + "-other";
    return "{\"main\": {\"key\": \""
        + KEY
        + "\", \"port\": "
        + mod.port()
        + ", \"sandbox\": false, \"sites\": [\""
        + JsonPaths.inString(listed)
        + "\"]}}";
  }

  /// Lays the files `site.txt` names out of the pool, each under the name the site gives it.
  private static Laid lay(Path directory, Path site) throws IOException {
    boolean listed = true;
    String protocol = "0.2.0";
    Path file = directory.resolve("site.txt");
    for (String line : Files.exists(file) ? lines(file) : List.<String>of()) {
      String[] parts = line.split(" ", -1);
      switch (parts[0]) {
        case "server" -> listed = false;
        case "protocol" -> protocol = parts[1];
        default -> {
          String kind =
              switch (parts[0]) {
                case "snapshot" -> "snapshots";
                case "manifest" -> "manifests";
                default -> "fetches";
              };
          String pooled = parts.length > 2 ? parts[2] : parts[1];
          Path target = site.resolve(".ae").resolve(kind).resolve(parts[1] + ".json");
          Files.createDirectories(target.getParent());
          Files.copy(POOL.resolve(kind).resolve(pooled + ".json"), target);
        }
      }
    }
    return new Laid(listed, protocol);
  }

  /// A finding as `findings.txt` holds it: the code, the cause, the name and the place.
  private static String line(Finding finding) {
    String name = finding instanceof Finding.Named named ? named.name() : NONE;
    String place = finding.place() instanceof Place.WholeFile file ? file.path() : NONE;
    return finding.code().text() + " " + finding.cause().text() + " " + name + " " + place;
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

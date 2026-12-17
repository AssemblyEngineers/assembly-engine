package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.TiledSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the cases of `engine/conformance/fixtures/tiled-snapshots` that script editor compiles,
/// those with an `events.txt`, against a snapshot store that shares one cache across the script:
/// each compile loads, reuses the entry, or is refused, and the line it prints is the line of
/// `expected.txt`. A reuse is the store handing back a load it handed back before, the same object,
/// so a store that reads the files again shows as a load, and so does a store that hands back a
/// load which a later load should have replaced as a reuse.
///
/// The cases name a file by four hexadecimal digits and select it by a prefix of them, while a
/// stored file is named by the digest of its bytes. The files are therefore made here: each name
/// gets a real file whose digest starts with the first two digits of the name, found by trying
/// ticks, and a selector of a whole name selects that file by its whole digest. A selector of two
/// digits is given as written, so a prefix that two files share is ambiguous and one that no file
/// has is unknown, as the case says. A manifest of tiles that are all stored is found among the
/// manifests that the first candidates of its tiles give, and a manifest that lists a tile no event
/// stores is found by changing the digest it lists for that tile. The search is the same on every
/// machine, and it fails when it finds nothing. The stamp of a file is its modification time in
/// seconds, over a size its bytes fix.
class TiledSnapshotsCacheConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tiled-snapshots");
  private static final String DIMENSION = "minecraft:overworld";
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final int GROUP_DIGITS = 2;
  private static final int CANDIDATES_PER_TILE = 64;
  private static final int NONCES = 1 << 20;
  private static final int TICKS = 1 << 22;

  @TestFactory
  Stream<DynamicTest> everyCompileCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(directory -> Files.isRegularFile(directory.resolve("events.txt")))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the tiled snapshots fixtures hold no case that compiles");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  /// A file a script lays: where it goes under the site, its bytes, which are text, and their
  /// digest.
  private record Made(String path, String text, String digest) {
    static Made of(String directory, byte[] bytes) {
      String digest = StoreReader.digest(bytes);
      return new Made(
          directory + "/" + digest + ".json", new String(bytes, StandardCharsets.UTF_8), digest);
    }
  }

  /// The tiles one name can be, found in the order of their ticks: the ones whose digest starts
  /// with the name's group. Each name has a range of ticks of its own, so that two names are two
  /// files even when their groups and boxes are the same.
  private static final class Candidates {
    private final String group;
    private final int cx;
    private final long last;
    private long tick;
    private final List<Snapshot> found = new ArrayList<>();

    Candidates(String group, int cx, int ordinal) {
      this.group = group;
      this.cx = cx;
      this.tick = (long) ordinal * TICKS + 1;
      this.last = tick + TICKS;
    }

    Snapshot get(int index) {
      while (found.size() <= index) {
        found.add(next());
      }
      return found.get(index);
    }

    private Snapshot next() {
      while (tick < last) {
        Snapshot candidate = tile(cx, tick++);
        if (StoreReader.digest(candidate.toBytes()).startsWith(group)) {
          return candidate;
        }
      }
      throw new IllegalStateException("no tile with a digest that starts with " + group);
    }
  }

  private void run(Path directory) throws Exception {
    Path site = Files.createTempDirectory("tiled-snapshots-cache");
    try {
      List<String> events = lines(directory.resolve("events.txt"));
      Map<String, Made> made = mint(events);
      var names = new HashMap<String, String>();
      made.forEach((name, file) -> names.put(file.digest(), name));

      var script = new Script(site, made, names);
      for (String event : events) {
        script.play(event);
      }

      assertEquals(lines(directory.resolve("expected.txt")), script.printed, "expected.txt");
    } finally {
      delete(site);
    }
  }

  /// The site a script plays in, the one store and cache its compiles share, the loads the store
  /// has handed back, and the line each compile printed.
  private static final class Script {
    private final Path site;
    private final Map<String, Made> made;
    private final Map<String, String> names;
    private final SnapshotStore store;
    private final List<String> printed = new ArrayList<>();
    // Every load the store has handed back, by identity: a read makes a new one.
    private final Set<SnapshotLoad> handed = Collections.newSetFromMap(new IdentityHashMap<>());

    Script(Path site, Map<String, Made> made, Map<String, String> names) {
      this.site = site;
      this.made = made;
      this.names = names;
      this.store = new SnapshotStore(site, new SnapshotCache());
    }

    void play(String event) throws IOException, EngineIoException {
      String[] parts = event.split(" ", -1);
      switch (parts[0]) {
        case "snapshot", "manifest" -> lay(made.get(parts[1]), stamp(parts[2]));
        case "touch" -> Files.setLastModifiedTime(file(parts[1]), stamp(parts[2]));
        case "remove" -> Files.delete(file(parts[1]));
        case "compile" -> printed.add("compile " + parts[1] + ": " + compile(parts[1]));
        default -> throw new IllegalArgumentException("an events line that is none: " + event);
      }
    }

    private String compile(String selector) throws EngineIoException {
      Made whole = made.get(selector);
      if (whole == null && selector.length() != GROUP_DIGITS) {
        // The digests are real, so a selector of another length would be compared with digits
        // the case does not control.
        throw new IllegalArgumentException(
            selector + " is neither a name the events lay nor a group");
      }

      var prefix = new DigestPrefix(whole == null ? selector : whole.digest());
      Outcome<SnapshotLoad> outcome = store.loadSnapshot(prefix);
      if (outcome instanceof Outcome.Refused<SnapshotLoad> refused) {
        return "refused " + refused.findings().getFirst().cause().text();
      }

      SnapshotLoad load = ((Outcome.Done<SnapshotLoad>) outcome).value();
      return handed.add(load) ? "load " + describe(load) : "reuse";
    }

    private String describe(SnapshotLoad load) {
      String kind = load.snapshot() instanceof TiledSnapshot ? "manifest" : "snapshot";
      return kind + " " + names.get(load.digest());
    }

    private Path file(String name) {
      return site.resolve(made.get(name).path());
    }

    private void lay(Made file, FileTime stamp) throws IOException {
      Path target = site.resolve(file.path());
      Files.createDirectories(target.getParent());
      Files.writeString(target, file.text(), StandardCharsets.UTF_8);
      Files.setLastModifiedTime(target, stamp);
    }

    private static FileTime stamp(String seconds) {
      return FileTime.from(Long.parseLong(seconds), TimeUnit.SECONDS);
    }
  }

  /// The real file of every name the script lays.
  private static Map<String, Made> mint(List<String> events) {
    var manifests = new LinkedHashMap<String, List<String>>();
    var stored = new LinkedHashSet<String>();
    for (String event : events) {
      String[] parts = event.split(" ", -1);
      if (parts[0].equals("snapshot")) {
        stored.add(parts[1]);
      } else if (parts[0].equals("manifest")) {
        manifests.put(parts[1], List.of(parts[3].split(",", -1)));
      }
    }

    // A tile has the box of its place in the manifest that lists it, and a snapshot that no
    // manifest lists is the box at cx 0.
    var places = new HashMap<String, Integer>();
    manifests.values().forEach(tiles -> place(places, tiles));
    var candidates = new HashMap<String, Candidates>();
    for (String name : stored) {
      int ordinal = candidates.size();
      candidates.put(name, new Candidates(group(name), places.getOrDefault(name, 0), ordinal));
    }

    var chosen = new HashMap<String, Integer>();
    var made = new LinkedHashMap<String, Made>();
    for (var manifest : manifests.entrySet()) {
      made.put(
          manifest.getKey(),
          findManifest(manifest.getKey(), manifest.getValue(), candidates, chosen));
    }
    for (String name : stored) {
      Snapshot tile = candidates.get(name).get(chosen.getOrDefault(name, 0));
      made.put(name, Made.of(".ae/snapshots", tile.toBytes()));
    }
    return made;
  }

  private static void place(Map<String, Integer> places, List<String> tiles) {
    for (int at = 0; at < tiles.size(); at++) {
      Integer before = places.put(tiles.get(at), at);
      if (before != null && before != at) {
        throw new IllegalArgumentException(tiles.get(at) + " is listed at two places");
      }
    }
  }

  private static String group(String name) {
    return name.substring(0, GROUP_DIGITS);
  }

  /// A manifest of the tiles, in order, whose digest starts with its name's group. A tile no event
  /// stores is listed by a digest of no file, which is what is changed when there is one, since a
  /// manifest then has nothing else to change. Otherwise the candidates of each tile are tried, the
  /// last tile changing fastest.
  private static Made findManifest(
      String name,
      List<String> tiles,
      Map<String, Candidates> candidates,
      Map<String, Integer> chosen) {
    var radices = new ArrayList<Integer>();
    boolean missing = tiles.stream().anyMatch(tile -> !candidates.containsKey(tile));
    radices.add(missing ? NONCES : 1);
    for (String tile : tiles) {
      boolean fixed = !candidates.containsKey(tile) || chosen.containsKey(tile) || missing;
      radices.add(fixed ? 1 : CANDIDATES_PER_TILE);
    }

    long total = radices.stream().mapToLong(Integer::longValue).reduce(1, Math::multiplyExact);
    for (long attempt = 0; attempt < total; attempt++) {
      int[] digits = digits(attempt, radices);
      Made manifest = manifest(name, tiles, candidates, chosen, digits);
      if (manifest.digest().startsWith(group(name))) {
        for (int at = 0; at < tiles.size(); at++) {
          if (candidates.containsKey(tiles.get(at))) {
            chosen.putIfAbsent(tiles.get(at), digits[at + 1]);
          }
        }
        return manifest;
      }
    }
    throw new IllegalStateException("no manifest with a digest that starts with " + group(name));
  }

  private static int[] digits(long attempt, List<Integer> radices) {
    int[] digits = new int[radices.size()];
    long rest = attempt;
    for (int at = radices.size() - 1; at >= 0; at--) {
      digits[at] = (int) (rest % radices.get(at));
      rest /= radices.get(at);
    }
    return digits;
  }

  private static Made manifest(
      String name,
      List<String> tiles,
      Map<String, Candidates> candidates,
      Map<String, Integer> chosen,
      int[] digits) {
    var listed = new ArrayList<JsonValue>();
    long tick = Long.MAX_VALUE;
    for (int at = 0; at < tiles.size(); at++) {
      String tile = tiles.get(at);
      String digest;
      if (candidates.containsKey(tile)) {
        Snapshot found = candidates.get(tile).get(chosen.getOrDefault(tile, digits[at + 1]));
        digest = StoreReader.digest(found.toBytes());
        tick = Math.min(tick, found.tick());
      } else {
        String text = "no file " + name + " " + tile + " " + digits[0];
        digest = StoreReader.digest(text.getBytes(StandardCharsets.UTF_8));
      }
      listed.add(new JsonObject(Map.of("box", box(at), "digest", new JsonString(digest))));
    }

    byte[] bytes =
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "dimension", new JsonString(DIMENSION),
                    "height", new JsonInteger(16),
                    "min_y", new JsonInteger(0),
                    "tick", new JsonInteger(tick == Long.MAX_VALUE ? 1 : tick),
                    "tiles", new JsonArray(listed))));
    return Made.of(".ae/manifests", bytes);
  }

  private static JsonValue box(int cx) {
    return new JsonObject(
        Map.of(
            "count_x", new JsonInteger(1),
            "count_z", new JsonInteger(1),
            "cx", new JsonInteger(cx),
            "cz", new JsonInteger(0)));
  }

  // One all-air chunk at cx, read at the tick, so that two ticks give two digests.
  private static Snapshot tile(int cx, long tick) {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(cx, 0), List.of(AIR), List.of(new SnapshotChunk.Run(0, 16 * 256)));
    return new Snapshot(DIMENSION, tick, 0, 16, new Snapshot.Area(cx, 0, 1, 1), List.of(chunk));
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

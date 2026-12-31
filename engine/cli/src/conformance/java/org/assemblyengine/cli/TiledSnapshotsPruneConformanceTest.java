package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.PruneRequest;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.store.LockHolder;
import org.assemblyengine.engine.store.prune.SnapshotPruner;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the cases of `engine/conformance/fixtures/tiled-snapshots` that prune, those with a
/// `prune.txt`, through `ae prune snapshots`: the lines it prints, which are the lines of
/// `expected.txt`, its exit status, and for a refusal the finding in `findings.txt`, read from the
/// JSON rendering of the same run and checked against the finding line of the text one. The locks
/// the case says other commands hold are taken by other processes, as a running fetch, plan or
/// prune holds them. Then the site itself: a prune that removes files leaves exactly the others, in
/// every directory of `.ae-world/`. Once the store passes the link check the world lock remains
/// even on a dry run or refusal. It fails when the directory holds no such case.
class TiledSnapshotsPruneConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tiled-snapshots");
  private static final Path POOL = FIXTURES.resolve("pool");
  private static final String STORE = ".ae-world/snapshots";
  private static final List<String> LOCKS = List.of("prune", "fetch", "plan");
  private static final Map<String, String> DIRECTORIES =
      Map.of("snapshot", "snapshots", "manifest", "manifests", "journal", "fetches");

  @TestFactory
  Stream<DynamicTest> everyPruneCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(directory -> Files.isRegularFile(directory.resolve("prune.txt")))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the tiled snapshots fixtures hold no case that prunes");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws Exception {
    Path site = Files.createTempDirectory("tiled-snapshots-prune");
    try {
      CaseFiles.world(site, "minecraft:overworld");
      var layout = WorldLayout.open(site);
      lay(directory, site);
      Map<String, byte[]> before = CaseFiles.read(site);

      var options = new ArrayList<String>();
      var held = new ArrayList<String>();
      for (String line : CaseFiles.lines(directory.resolve("prune.txt"))) {
        String[] words = line.split(" ", -1);
        switch (words[0]) {
          case "keep" -> options.addAll(List.of("--keep", words[1]));
          case "abandon-fetches", "dry-run" -> options.add("--" + words[0]);
          case "lock" -> held.add(words[2]);
          default -> assertEquals("plain", line);
        }
      }

      List<String> expected = CaseFiles.lines(directory.resolve("expected.txt"));
      boolean refused = expected.equals(List.of("refused"));
      var arguments = new ArrayList<String>(List.of("prune", "snapshots"));
      arguments.addAll(options);

      CaseFiles.Run text = running(site, held, arguments);
      assertEquals(refused ? 1 : 0, text.status(), "exit status");
      // World discovery checks fetches before manifests, ahead of the pruner's own link checks.
      if (Files.isSymbolicLink(site.resolve(".ae-world/fetches"))) {
        assertWorldRefusal(directory, layout, held, options, text);
      } else if (refused) {
        assertEquals("", text.err(), "stderr");
        assertRefusal(directory, site, held, options, text);
      } else {
        assertEquals("", text.err(), "stderr");
        assertEquals(expected, text.out().lines().toList(), "stdout");
      }

      Map<String, byte[]> after = new TreeMap<>(before);
      // A linked store is refused before the world lock is taken.
      if (CaseFiles.lines(directory.resolve("site.txt")).stream()
          .noneMatch(line -> line.startsWith("link "))) {
        after.put(WorldHistoryCases.LOCK, new byte[0]);
      }
      if (!refused && !options.contains("--dry-run")) {
        for (String line : expected) {
          if (!line.equals("nothing to remove")) {
            String[] words = line.split(" ", -1);
            after.remove(path(words[1], words[2]));
          }
        }
      }
      CaseFiles.assertSameFiles(after, CaseFiles.read(site));
      for (String lock : LOCKS) {
        assertFalse(
            LockHolder.held(site.resolve(STORE).resolve("." + lock + ".lock")),
            "the " + lock + " lock is released");
      }
    } finally {
      CaseFiles.delete(site);
    }
  }

  /// The fixture names the first link in prune order. World discovery stops at the first managed
  /// parent instead, before pruning can emit a finding or acquire a lock.
  private static void assertWorldRefusal(
      Path directory,
      WorldLayout layout,
      List<String> held,
      List<String> options,
      CaseFiles.Run text)
      throws Exception {
    var request = new PruneRequest(List.of(), options.contains("--abandon-fetches"), false);
    var result = new SnapshotPruner(layout).prune(request);
    var refused = (Outcome.Refused<?>) assertInstanceOf(Outcome.Refused.class, result);
    assertEquals(1, refused.findings().size());
    var finding = assertInstanceOf(Finding.Plain.class, refused.findings().getFirst());
    var place = assertInstanceOf(Place.WholeFile.class, finding.place());
    assertEquals(
        CaseFiles.lines(directory.resolve("findings.txt")).stream()
            .map(line -> line.replace(".ae/", ".ae-world/"))
            .toList(),
        List.of(finding.code().text() + " " + finding.cause().text() + " - " + place.path()));
    assertEquals(
        new CaseFiles.Run(1, "", ".ae-world/fetches Symbolic link in world store.\n"), text);
    var arguments = new ArrayList<String>(List.of("--json", "prune", "snapshots"));
    arguments.addAll(options);
    assertEquals(
        new CaseFiles.Run(
            1,
            "{\"abandon_fetches\":"
                + options.contains("--abandon-fetches")
                + ",\"command\":\"prune snapshots\",\"dry_run\":false,\"event\":\"started\",\"keep\":[]}\n"
                + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\","
                + "\"message\":\"Symbolic link in world store.\",\"path\":\".ae-world/fetches\"}}\n",
            ""),
        running(layout.root(), held, arguments));
  }

  /// A refusal prints its finding line, and its JSON rendering carries the name and the place that
  /// `findings.txt` states.
  private void assertRefusal(
      Path directory, Path site, List<String> held, List<String> options, CaseFiles.Run text)
      throws Exception {
    var json = new ArrayList<String>(List.of("--json", "prune", "snapshots"));
    json.addAll(options);
    CaseFiles.Run run = running(site, held, json);
    assertEquals(1, run.status(), "exit status of the JSON run");

    List<String> events = run.out().lines().toList();
    assertEquals(2, events.size(), "started and refused");
    var findings = new ArrayList<String>();
    var places = new ArrayList<String>();
    for (JsonValue finding :
        ((JsonArray) ((JsonObject) read(events.get(1))).members().get("findings")).elements()) {
      var members = ((JsonObject) finding).members();
      String name = members.containsKey("name") ? string(members.get("name")) : "-";
      String place = members.containsKey("path") ? string(members.get("path")) : "-";
      findings.add(
          string(members.get("code"))
              + " "
              + string(members.get("cause"))
              + " "
              + name
              + " "
              + place);
      places.add(
          string(members.get("code"))
              + " "
              + string(members.get("cause"))
              + (place.equals("-") ? "" : " at " + place)
              + ": ");
    }
    var expected =
        CaseFiles.lines(directory.resolve("findings.txt")).stream()
            .map(line -> line.replace(".ae/", ".ae-world/"))
            .toList();
    assertEquals(expected, findings, "findings");

    List<String> printed = text.out().lines().toList();
    assertEquals(places.size(), printed.size(), "finding lines");
    for (int i = 0; i < printed.size(); i++) {
      assertTrue(printed.get(i).startsWith(places.get(i)), printed.get(i));
    }
  }

  /// Runs the command while other processes hold the locks the case names.
  private static CaseFiles.Run running(Path site, List<String> held, List<String> arguments)
      throws Exception {
    var holders = new ArrayList<LockHolder>();
    try {
      for (String lock : held) {
        Path file = site.resolve(STORE).resolve("." + lock + ".lock");
        holders.add(lock.equals("prune") ? LockHolder.exclusive(file) : LockHolder.shared(file));
      }
      return CaseFiles.run(arguments, site);
    } finally {
      for (LockHolder holder : holders) {
        holder.release();
        holder.close();
      }
    }
  }

  private static JsonValue read(String line) {
    return ((ReadResult.Accepted) CanonicalJson.read(line.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  private static String string(JsonValue value) {
    return ((JsonString) value).value();
  }

  private static String path(String kind, String digest) {
    String directory =
        switch (kind) {
          case "manifest" -> "manifests";
          case "journal" -> "fetches";
          default -> "snapshots";
        };
    return ".ae-world/" + directory + "/" + digest + ".json";
  }

  /// The path, which must be one of the temporary site, so that a name in `site.txt` that climbs
  /// out of it makes no file or directory outside it.
  private static Path inside(Path site, Path path) {
    Path normal = path.normalize();
    assertTrue(normal.startsWith(site.normalize()), path + " is outside the site");
    return normal;
  }

  /// Lays out the store, with its three lock files, and the files `site.txt` names out of the pool,
  /// each under the name the site gives it. A directory the site says is a `link` is made a
  /// symbolic link to a directory of the site's own, which holds the files laid in it.
  private static void lay(Path directory, Path site) throws IOException {
    Path dotAe = site.resolve(".ae-world");
    for (String line : CaseFiles.lines(directory.resolve("site.txt"))) {
      String[] parts = line.split(" ", -1);
      if (parts[0].equals("link")) {
        Path shared = inside(site, site.resolve("shared-" + parts[1]));
        Path link = inside(site, dotAe.resolve(parts[1]));
        Files.createDirectories(shared);
        Files.createSymbolicLink(link, shared);
      }
    }

    Path store = Files.createDirectories(site.resolve(STORE));
    for (String lock : LOCKS) {
      Files.createFile(store.resolve("." + lock + ".lock"));
    }

    for (String line : CaseFiles.lines(directory.resolve("site.txt"))) {
      String[] parts = line.split(" ", -1);
      if (parts[0].equals("link")) {
        continue;
      }
      if (parts[0].equals("plan")) {
        Path target = dotAe.resolve("plans").resolve(parts[1]).resolve("manifest.json");
        Files.createDirectories(target.getParent());
        Files.copy(POOL.resolve("plans").resolve(parts[1]).resolve("manifest.json"), target);
        continue;
      }

      String kind = DIRECTORIES.get(parts[0]);
      String pooled = parts.length > 2 ? parts[2] : parts[1];
      Path target = dotAe.resolve(kind).resolve(parts[1] + ".json");
      Files.createDirectories(target.getParent());
      Files.copy(POOL.resolve(kind).resolve(pooled + ".json"), target);
    }
  }
}

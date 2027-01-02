package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.store.StreamingMod;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs `ae fetch snapshot --region` through the command line: every command line the cases of
/// `engine/conformance/fixtures/tiled-snapshots` that cut regions refuse is a usage error with the
/// cause the case states and no request, and a fetch of three tiles, a fetch resumed and a fetch
/// that ends early write the events and the manifest a person or Studio reads. What the fetch asks
/// for, stores and writes is run against the same cases by the engine's own conformance test.
class TiledFetchCommandConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tiled-snapshots");
  private static final Path POOL = FIXTURES.resolve("pool");
  private static final Path INFO =
      Path.of(
          System.getProperty("assembly.fixtureRoot"), "streamed-fetch", "info", "response.json");
  private static final String KEY = "Zml4dHVyZS1rZXk=";

  // The tiles of the fetch-complete case, in key order, and the manifest that lists them.
  private static final String TILE_0 =
      "96f6a6ced65df5d41cf2eaf1d0dfb5c2eae556c5ef15e4cd4ff933fa258df046";
  private static final String TILE_2 =
      "2a31bb86b10173ddf7d4088ad2faa58ea8dcddce02574a2da30b9ca9775da1a0";
  private static final String TILE_4 =
      "65b10ac2d67b8ca3f9c60ef17c158dcdc1fabc40408fb4e5315d979e9845a58f";
  private static final String MANIFEST =
      "08ce3e6fc5254925f6b6aad98e843da410d6ebeb43bfba56aa64d5b49868827b";
  private static final String JOURNAL =
      "6b3427e403f785e26eb3b822839c31817c369936d3bfbd9751ecd9f16b665018";

  private static final List<String> THREE_REGIONS =
      List.of("--region", "0,0,1,1", "--region", "2,0,1,1", "--region", "4,0,1,1");

  // ---- the command lines that regions refuse

  @TestFactory
  Stream<DynamicTest> everyCommandLineTheRegionCasesRefuse() throws IOException {
    var tests = new ArrayList<DynamicTest>();
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      for (Path directory :
          entries.filter(TiledFetchCommandConformanceTest::regionCase).sorted().toList()) {
        List<String> findings = lines(directory.resolve("findings.txt"));
        List<List<String>> groups = groups(lines(directory.resolve("regions.txt")));
        List<List<String>> answers = groups(lines(directory.resolve("expected.txt")));
        int refused = 0;
        for (int i = 0; i < groups.size(); i++) {
          if (answers.get(i).equals(List.of("refused"))) {
            List<String> group = groups.get(i);
            String finding = findings.get(refused++);
            String name = directory.getFileName() + " " + i;
            tests.add(dynamicTest(name, () -> refuses(group, finding)));
          }
        }
      }
    }

    assertFalse(tests.isEmpty(), "the tiled snapshots fixtures hold no command line refused");
    return tests.stream();
  }

  private static boolean regionCase(Path directory) {
    return Files.exists(directory.resolve("regions.txt"))
        && !Files.exists(directory.resolve("frames.txt"))
        && Files.exists(directory.resolve("findings.txt"));
  }

  private static List<List<String>> groups(List<String> lines) {
    var groups = new ArrayList<List<String>>();
    var current = new ArrayList<String>();
    for (String line : lines) {
      if (line.equals("---")) {
        groups.add(current);
        current = new ArrayList<>();
      } else {
        current.add(line);
      }
    }
    groups.add(current);
    return groups;
  }

  /// A command line made of a group of lines is a usage error with the cause the finding states,
  /// and reaches no server.
  private void refuses(List<String> group, String finding) throws Exception {
    Path site = Files.createTempDirectory("tiled-regions");
    try (var closed = new ClosedPort()) {
      Files.writeString(site.resolve("servers.json"), servers(site, closed.port()));
      String cause = finding.split(" ", -1)[1];

      CaseFiles.Run run = CaseFiles.run(line(group), site);

      assertEquals(2, run.status(), "exit status of " + line(group));
      assertEquals("", run.out());
      assertTrue(run.err().startsWith("error[AE1003]: "), run.err());
      assertEquals("AE1003 " + cause, usage(line(group)));
    } finally {
      CaseFiles.delete(site);
    }
  }

  /// The command line a group of lines of `regions.txt` stands for, in the order of its lines.
  private static List<String> line(List<String> group) {
    var arguments =
        new ArrayList<>(
            List.of("fetch", "snapshot", "--servers", "servers.json", "--server", "main"));
    String dimension = "minecraft:overworld";
    var rest = new ArrayList<String>();
    for (String line : group) {
      String[] words = line.split(" ", 2);
      switch (words[0]) {
        case "dimension" -> dimension = words[1];
        case "region" -> rest.addAll(List.of("--region", words[1]));
        case "option" -> rest.addAll(Arrays.asList(words[1].split(" ", -1)));
        default -> {}
      }
    }

    arguments.addAll(List.of("--dimension", dimension));
    arguments.addAll(rest);
    return arguments;
  }

  // ---- the command lines that are not accepted for other reasons

  @Test
  void resumeWithoutRegionsIsNotAnOptionOfTheSingleBoxForm() throws Exception {
    List<String> line =
        List.of(
            "fetch",
            "snapshot",
            "--servers",
            "servers.json",
            "--server",
            "main",
            "--dimension",
            "minecraft:overworld",
            "--cx",
            "0",
            "--cz",
            "0",
            "--count-x",
            "1",
            "--count-z",
            "1",
            "--resume");

    assertEquals("AE1003 unknown_option", usage(line));
  }

  @Test
  void aBoxThatLacksAnOptionAndNoRegionIsAMissingOption() throws Exception {
    List<String> line =
        List.of(
            "fetch",
            "snapshot",
            "--servers",
            "servers.json",
            "--server",
            "main",
            "--dimension",
            "minecraft:overworld",
            "--cx",
            "0",
            "--cz",
            "0",
            "--count-x",
            "1");

    assertEquals("AE1003 missing_option", usage(line));
  }

  @Test
  void aLineWithoutBoxOrRegionIsAMissingOption() throws Exception {
    List<String> line =
        List.of(
            "fetch",
            "snapshot",
            "--servers",
            "servers.json",
            "--server",
            "main",
            "--dimension",
            "minecraft:overworld");

    assertEquals("AE1003 missing_option", usage(line));
  }

  @Test
  void aRegionWithoutItsValueIsAMissingOption() throws Exception {
    List<String> line =
        List.of(
            "fetch",
            "snapshot",
            "--servers",
            "servers.json",
            "--server",
            "main",
            "--dimension",
            "minecraft:overworld",
            "--region");

    assertEquals("AE1003 missing_option", usage(line));
  }

  @Test
  void aRegionLineThatLacksARequiredOptionIsAMissingOption() throws Exception {
    List<String> line =
        List.of(
            "fetch",
            "snapshot",
            "--servers",
            "servers.json",
            "--dimension",
            "minecraft:overworld",
            "--region",
            "0,0,1,1");

    assertEquals("AE1003 missing_option", usage(line));
  }

  /// The code and cause of the usage error a command line ends with, which sends no request. The
  /// line `--json` prints is the one that states the cause.
  private String usage(List<String> line) throws Exception {
    Path site = Files.createTempDirectory("tiled-usage");
    try (var closed = new ClosedPort()) {
      Files.writeString(site.resolve("servers.json"), servers(site, closed.port()));
      var json = new ArrayList<>(line);
      json.addFirst("--json");
      CaseFiles.Run run = CaseFiles.run(json, site);

      assertEquals(2, run.status());
      return run.err().substring(0, run.err().indexOf(':'));
    } finally {
      CaseFiles.delete(site);
    }
  }

  // ---- the events and files of a fetch

  @Test
  void aFetchOfThreeTilesWritesAProgressEventForEachAndTheManifest() throws Exception {
    fetchThreeTiles(false);
  }

  @Test
  void aSharedFetchStoresTheSameTilesAndManifest() throws Exception {
    fetchThreeTiles(true);
  }

  private static void fetchThreeTiles(boolean shared) throws Exception {
    Path site = Files.createTempDirectory("tiled-events");
    CaseFiles.world(site, "minecraft:the_end");
    if (shared) FetchConformanceTest.addSibling(site);
    try (StreamingMod mod = StreamingMod.start()) {
      scripted(mod, List.of(TILE_0, TILE_2, TILE_4), 3, StreamingMod.Ending.CLOSE);
      Files.writeString(site.resolve("servers.json"), servers(site, mod.port()));

      CaseFiles.Run run =
          CaseFiles.run(fetch("--json", THREE_REGIONS), shared ? site.resolve("amber") : site);

      assertEquals(
          """
          {"command":"fetch snapshot","event":"started","server":"main"}
          {"box":{"count_x":1,"count_z":1,"cx":0,"cz":0},"done":1,"event":"progress","path":".ae/snapshots/%s.json","reused":false,"total":3}
          {"box":{"count_x":1,"count_z":1,"cx":2,"cz":0},"done":2,"event":"progress","path":".ae/snapshots/%s.json","reused":false,"total":3}
          {"box":{"count_x":1,"count_z":1,"cx":4,"cz":0},"done":3,"event":"progress","path":".ae/snapshots/%s.json","reused":false,"total":3}
          {"event":"finished","path":".ae/manifests/%s.json"}
          """
              .formatted(TILE_0, TILE_2, TILE_4, MANIFEST)
              .replace(".ae/", ".ae-world/"),
          run.out());
      assertEquals(0, run.status());
      assertEquals("", run.err());
      assertEquals(
          Files.readString(POOL.resolve("manifests").resolve(MANIFEST + ".json")),
          Files.readString(site.resolve(".ae-world/manifests/" + MANIFEST + ".json")));
      assertFalse(Files.exists(site.resolve(".ae-world/fetches/" + JOURNAL + ".json")));
    } finally {
      CaseFiles.delete(site);
    }
  }

  /// The fetch counts the chunks without blocks from the tiles it holds. A second read of the store
  /// would turn a fetch that has stored its manifest into a refusal that never says where.
  @Test
  void aTileRemovedAfterItWasStoredDoesNotHideWhatTheFetchStored() throws Exception {
    Path site = Files.createTempDirectory("tiled-removed");
    CaseFiles.world(site, "minecraft:the_end");
    try (StreamingMod mod = StreamingMod.start()) {
      scripted(mod, List.of(TILE_0, TILE_2, TILE_4), 3, StreamingMod.Ending.CLOSE);
      Files.writeString(site.resolve("servers.json"), servers(site, mod.port()));
      var out =
          new RemovesAfterTheLastTile(site.resolve(".ae-world/snapshots/" + TILE_0 + ".json"));
      var printed = new PrintStream(out, true, StandardCharsets.UTF_8);

      int status = Ae.run(fetch("--json", THREE_REGIONS), site, printed, printed);

      assertEquals(0, status, out.toString(StandardCharsets.UTF_8));
      assertFalse(Files.exists(site.resolve(".ae-world/snapshots/" + TILE_0 + ".json")));
      assertTrue(
          out.toString(StandardCharsets.UTF_8)
              .endsWith(
                  "{\"event\":\"finished\",\"path\":\".ae-world/manifests/"
                      + MANIFEST
                      + ".json\"}\n"),
          out.toString(StandardCharsets.UTF_8));
    } finally {
      CaseFiles.delete(site);
    }
  }

  /// Removes a file once the progress of the third tile is written.
  private static final class RemovesAfterTheLastTile extends ByteArrayOutputStream {
    private final Path file;

    private RemovesAfterTheLastTile(Path file) {
      this.file = file;
    }

    @Override
    public synchronized void write(byte[] bytes, int offset, int length) {
      super.write(bytes, offset, length);
      if (toString(StandardCharsets.UTF_8).contains("\"done\":3")) {
        try {
          Files.deleteIfExists(file);
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      }
    }
  }

  @Test
  void aTextRunPrintsOnlyTheManifestItStored() throws Exception {
    Path site = Files.createTempDirectory("tiled-text");
    CaseFiles.world(site, "minecraft:the_end");
    try (StreamingMod mod = StreamingMod.start()) {
      scripted(mod, List.of(TILE_0, TILE_2, TILE_4), 3, StreamingMod.Ending.CLOSE);
      Files.writeString(site.resolve("servers.json"), servers(site, mod.port()));

      CaseFiles.Run run = CaseFiles.run(fetch(null, THREE_REGIONS), site);

      assertEquals("stored: .ae-world/manifests/" + MANIFEST + ".json\n", run.out());
      assertEquals(0, run.status());
    } finally {
      CaseFiles.delete(site);
    }
  }

  @Test
  void aResumedFetchTellsOfTheTilesItReusedFirstAndAsksForTheRest() throws Exception {
    Path site = Files.createTempDirectory("tiled-resume");
    CaseFiles.world(site, "minecraft:the_end");
    try (StreamingMod mod = StreamingMod.start()) {
      scripted(mod, List.of(TILE_4), 1, StreamingMod.Ending.CLOSE);
      Files.writeString(site.resolve("servers.json"), servers(site, mod.port()));
      lay(site, "snapshots", TILE_0);
      lay(site, "snapshots", TILE_2);
      lay(site, "fetches", JOURNAL);

      CaseFiles.Run run = CaseFiles.run(fetch("--json", THREE_REGIONS, "--resume"), site);

      assertEquals(
          """
          {"command":"fetch snapshot","event":"started","server":"main"}
          {"box":{"count_x":1,"count_z":1,"cx":0,"cz":0},"done":1,"event":"progress","path":".ae/snapshots/%s.json","reused":true,"total":3}
          {"box":{"count_x":1,"count_z":1,"cx":2,"cz":0},"done":2,"event":"progress","path":".ae/snapshots/%s.json","reused":true,"total":3}
          {"box":{"count_x":1,"count_z":1,"cx":4,"cz":0},"done":3,"event":"progress","path":".ae/snapshots/%s.json","reused":false,"total":3}
          {"event":"finished","path":".ae/manifests/%s.json"}
          """
              .formatted(TILE_0, TILE_2, TILE_4, MANIFEST)
              .replace(".ae/", ".ae-world/"),
          run.out());
      assertEquals(0, run.status());
    } finally {
      CaseFiles.delete(site);
    }
  }

  @Test
  void aFetchThatEndsEarlyRefusesAfterTheProgressItMadeAndLeavesItsJournal() throws Exception {
    Path site = Files.createTempDirectory("tiled-early");
    CaseFiles.world(site, "minecraft:the_end");
    try (StreamingMod mod = StreamingMod.start()) {
      scripted(mod, List.of(TILE_0, TILE_2), -1, StreamingMod.Ending.CLOSE);
      Files.writeString(site.resolve("servers.json"), servers(site, mod.port()));

      CaseFiles.Run run = CaseFiles.run(fetch(null, THREE_REGIONS), site);

      assertEquals(
          "AE6017 unfinished: The stream of the server did not finish as asked: unfinished.\n",
          run.out());
      assertEquals(1, run.status());
      assertTrue(Files.exists(site.resolve(".ae-world/fetches/" + JOURNAL + ".json")));
      assertTrue(Files.exists(site.resolve(".ae-world/snapshots/" + TILE_0 + ".json")));
      assertTrue(Files.exists(site.resolve(".ae-world/snapshots/" + TILE_2 + ".json")));
    } finally {
      CaseFiles.delete(site);
    }
  }

  // ---- helpers

  private static List<String> fetch(String json, List<String> regions, String... more) {
    var line = new ArrayList<String>();
    if (json != null) {
      line.add(json);
    }
    line.addAll(List.of("fetch", "snapshot", "--servers", "servers.json", "--server", "main"));
    line.addAll(List.of("--dimension", "minecraft:the_end"));
    line.addAll(regions);
    line.addAll(Arrays.asList(more));
    return line;
  }

  /// Scripts the mod to answer the info and to stream the tiles of the pool, then an end frame that
  /// counts `frames`, or none when `frames` is negative.
  private static void scripted(
      StreamingMod mod, List<String> tiles, int frames, StreamingMod.Ending ending)
      throws IOException {
    mod.info(200, Files.readAllBytes(INFO));
    var chunks = new ArrayList<byte[]>();
    for (String tile : tiles) {
      chunks.add(
          withLineFeed(Files.readAllBytes(POOL.resolve("snapshots").resolve(tile + ".json"))));
    }
    if (frames >= 0) {
      String end = "{\"end\":{\"frames\":" + frames + ",\"outcome\":\"complete\"}}";
      chunks.add(withLineFeed(end.getBytes(StandardCharsets.UTF_8)));
    }
    mod.stream(200, chunks, ending);
  }

  private static byte[] withLineFeed(byte[] bytes) {
    byte[] line = Arrays.copyOf(bytes, bytes.length + 1);
    line[bytes.length] = '\n';
    return line;
  }

  /// Puts a file of the pool in the site, under its own name.
  private static void lay(Path site, String directory, String name) throws IOException {
    Path target = site.resolve(".ae-world").resolve(directory).resolve(name + ".json");
    Files.createDirectories(target.getParent());
    Files.copy(POOL.resolve(directory).resolve(name + ".json"), target);
  }

  private static String servers(Path site, int port) {
    return "{\"main\": {\"key\": \""
        + KEY
        + "\", \"port\": "
        + port
        + ", \"sandbox\": false, \"sites\": [\""
        + JsonPaths.inString(site.toString())
        + "\"]}}";
  }

  private static List<String> lines(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8).lines().toList();
  }
}

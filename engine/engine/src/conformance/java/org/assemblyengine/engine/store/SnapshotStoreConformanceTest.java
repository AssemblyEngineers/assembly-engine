package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.sync.Servers;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/snapshot-store` against the snapshot store.
///
/// The fixture index gives each case a `breaks` value: `none`, or the id of the requirement the
/// case breaks. The reader takes each case's file and is expected to accept it exactly when the
/// case breaks `none` or the requirement about the store's output path, and otherwise to refuse it
/// at the stage of the requirement the row gives. The store fetches from a server that answers with
/// the case's From answer of the sync protocol fixtures and is expected to write the case's file at
/// its path, or for a case that breaks the output-path requirement any other file, and always the
/// bytes of the answer. A reader of `servers.json` is expected to accept each case that breaks
/// `none`. Every file the reader refuses is also served as an answer, and the store is expected to
/// write nothing for it. A stored file also has the mode that a file created plainly in its
/// directory has, which follows the umask.
///
/// The cases are found by listing the directories and the breaks and from of each by its row in the
/// fixture index, so a new case runs without a change here, and a missing row or an empty directory
/// fails. The `conformance` task declares the fixture tree as an input, so a fixture-only change
/// reruns this class.
class SnapshotStoreConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "snapshot-store");
  private static final Path SYNC =
      Path.of(System.getProperty("assembly.fixtureRoot"), "sync-protocol");
  private static final String INDEX = "README.md";
  private static final String CASES_HEADING = "## Cases";
  private static final String NONE = "none";
  private static final String KEY = "c3RvcmUta2V5LWZvci1maXh0dXJlcw==";

  /// A case as the fixture index lists it.
  private record Listed(String breaks, String from) {}

  /// A case: its name, its directory and its row of the fixture index.
  private record Fixture(String name, Path directory, Listed listed) {
    /// The kind of stored file the case holds, which is none for a case with a `servers.json`.
    List<StoredKind> kinds() {
      return List.of(StoredKind.values()).stream()
          .filter(kind -> Files.isDirectory(directory.resolve(kind.directory())))
          .toList();
    }
  }

  @Test
  void fetchingTheSameAnswerTwiceKeepsTheOneFileItNames() throws IOException {
    // Two fetches of an unchanged answer are the usual case for a registry dump, and the second
    // finds the file of the first in the place it moves its own to.
    byte[] answer = Files.readAllBytes(SYNC.resolve("registry").resolve("response.json"));
    Path site = Files.createTempDirectory("store-case");
    try (var server = new FakeServer(200, answer)) {
      Outcome<String> first = fetch(site, server, StoredKind.REGISTRY);
      Outcome<String> second = fetch(site, server, StoredKind.REGISTRY);

      String stored = ((Outcome.Done<String>) first).value();
      assertEquals(first, second);
      assertEquals(List.of(stored), storedFiles(site));
      assertArrayEquals(answer, Files.readAllBytes(site.resolve(stored)));
    } finally {
      delete(site);
    }
  }

  @Test
  void aWriteThatFailsLeavesNoTemporaryFileBehind() throws IOException {
    // A directory named by the digest, with something in it, is a place the file cannot be moved
    // to.
    byte[] answer = Files.readAllBytes(SYNC.resolve("registry").resolve("response.json"));
    Path site = Files.createTempDirectory("store-case");
    Path blocked = site.resolve(StoredKind.REGISTRY.path(StoreReader.digest(answer)));
    Files.createDirectories(blocked);
    Files.writeString(blocked.resolve("inside"), "x", StandardCharsets.UTF_8);
    try (var server = new FakeServer(200, answer)) {
      assertThrows(EngineIoException.class, () -> fetch(site, server, StoredKind.REGISTRY));

      try (Stream<Path> files = Files.list(site.resolve(StoredKind.REGISTRY.directory()))) {
        List<String> left = files.map(file -> file.getFileName().toString()).toList();
        assertEquals(List.of(blocked.getFileName().toString()), left);
      }
    } finally {
      delete(site);
    }
  }

  // The JVM cannot set the umask, so the stored file's mode is compared with that of a
  // file created plainly in the same directory, which the umask decides. A file made by
  // `Files.createTempFile` would be owner-only and differ under any umask that allows the group
  // or others to read.
  @Test
  void aStoredFileHasTheModeOfAFileCreatedPlainlyInItsDirectory() throws IOException {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    byte[] answer = Files.readAllBytes(SYNC.resolve("registry").resolve("response.json"));
    Path site = Files.createTempDirectory("store-case");
    try (var server = new FakeServer(200, answer)) {
      String stored = ((Outcome.Done<String>) fetch(site, server, StoredKind.REGISTRY)).value();

      Path plain = Files.createFile(site.resolve(stored).resolveSibling("plain"));
      // Under an owner-only umask a plain file looks like a temporary one and shows nothing.
      assumeFalse(
          Files.getPosixFilePermissions(plain)
              .equals(PosixFilePermissions.fromString("rw-------")));
      assertEquals(
          Files.getPosixFilePermissions(plain),
          Files.getPosixFilePermissions(site.resolve(stored)));
    } finally {
      delete(site);
    }
  }

  @TestFactory
  Stream<DynamicTest> readerOnEveryStoredFile() throws IOException {
    return cases()
        .filter(fixture -> !fixture.kinds().isEmpty())
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () -> {
                  StoredKind kind = fixture.kinds().getFirst();
                  Path file = storedFile(fixture, kind);

                  Reading<String> reading =
                      StoreReader.read(
                          kind, file.getFileName().toString(), Files.readAllBytes(file));

                  assertReading(fixture.listed().breaks(), reading);
                }));
  }

  @TestFactory
  Stream<DynamicTest> storeOnEveryAnswer() throws IOException {
    return cases()
        .filter(fixture -> !fixture.listed().from().equals(NONE))
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () -> {
                  StoredKind kind = fixture.kinds().getFirst();
                  byte[] answer =
                      Files.readAllBytes(
                          SYNC.resolve(fixture.listed().from()).resolve("response.json"));
                  Path site = Files.createTempDirectory("store-case");
                  try (var server = new FakeServer(200, answer)) {
                    Outcome<String> outcome = fetch(site, server, kind);

                    String stored = ((Outcome.Done<String>) outcome).value();
                    assertArrayEquals(answer, Files.readAllBytes(site.resolve(stored)));
                    assertEquals(added(kind, stored), storedFiles(site));
                    assertCaseFile(fixture, kind, stored, site);
                    assertRequest(kind, server);
                  } finally {
                    delete(site);
                  }
                }));
  }

  @TestFactory
  Stream<DynamicTest> storeWritesNothingForAnAnswerItsReaderRefuses() throws IOException {
    return cases()
        .filter(fixture -> !fixture.kinds().isEmpty())
        .filter(fixture -> refusedBy(fixture.listed().breaks()))
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () -> {
                  StoredKind kind = fixture.kinds().getFirst();
                  byte[] answer = Files.readAllBytes(storedFile(fixture, kind));
                  Path site = Files.createTempDirectory("store-case");
                  try (var server = new FakeServer(200, answer)) {
                    Outcome<String> outcome = fetch(site, server, kind);

                    assertInstanceOf(Outcome.Refused.class, outcome);
                    assertEquals(List.of(), storedFiles(site));
                  } finally {
                    delete(site);
                  }
                }));
  }

  @TestFactory
  Stream<DynamicTest> serversReaderOnEveryServersFile() throws IOException {
    return cases()
        .filter(fixture -> Files.isRegularFile(fixture.directory().resolve("servers.json")))
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () -> {
                  byte[] bytes = Files.readAllBytes(fixture.directory().resolve("servers.json"));

                  org.assemblyengine.engine.reader.Reading<Servers.Accepted> outcome =
                      Servers.read(bytes);

                  switch (fixture.listed().breaks()) {
                    case NONE ->
                        assertInstanceOf(
                            org.assemblyengine.engine.reader.Reading.Accepted.class, outcome);
                    case "R-STORE-10" ->
                        assertEquals(
                            Cause.NOT_A_VALUE,
                            assertInstanceOf(
                                    org.assemblyengine.engine.reader.Reading.Refused.class, outcome)
                                .refusal()
                                .cause());
                    case "R-STORE-11" ->
                        assertEquals(
                            Cause.INVALID_MEMBERS,
                            assertInstanceOf(
                                    org.assemblyengine.engine.reader.Reading.Refused.class, outcome)
                                .refusal()
                                .cause());
                    default -> throw new AssertionError(fixture.listed().breaks());
                  }
                }));
  }

  private static Outcome<String> fetch(Path site, FakeServer server, StoredKind kind)
      throws IOException {
    String servers =
        "{\"main\": {\"key\": \""
            + KEY
            + "\", \"port\": "
            + server.port()
            + ", \"sandbox\": false, \"sites\": [\""
            + JsonPaths.inString(site.toString())
            + "\"]}}";
    Files.writeString(site.resolve("servers.json"), servers, StandardCharsets.UTF_8);

    var store = new SnapshotStore(site);
    return switch (kind) {
      case SNAPSHOT ->
          store
              .fetchSnapshot(
                  "servers.json", "main", new SnapshotBox("minecraft:overworld", 0, 0, 4, 1))
              .map(FetchedSnapshot::path);
      case REGISTRY -> store.fetchRegistry("servers.json", "main");
    };
  }

  // The case's file is the answer when no requirement is broken, and any other file when the
  // output-path requirement is broken.
  private static void assertCaseFile(Fixture fixture, StoredKind kind, String stored, Path site)
      throws IOException {
    Path expected = storedFile(fixture, kind);
    String expectedPath = kind.path(expected.getFileName().toString().replace(".json", ""));
    byte[] storedBytes = Files.readAllBytes(site.resolve(stored));
    if (fixture.listed().breaks().equals(NONE)) {
      assertEquals(expectedPath, stored);
      assertArrayEquals(Files.readAllBytes(expected), storedBytes);
    } else {
      assertEquals("R-STORE-4", fixture.listed().breaks());
      assertNotEquals(expectedPath, stored);
      assertFalse(Arrays.equals(Files.readAllBytes(expected), storedBytes));
    }
  }

  // The fetch asks for the info first and then for its snapshot or registry, and every request
  // carries the server's key as a bearer token.
  private static void assertRequest(StoredKind kind, FakeServer server) {
    String target =
        switch (kind) {
          case SNAPSHOT ->
              "/v1/snapshot?dimension=minecraft%3Aoverworld&cx=0&cz=0&count_x=4&count_z=1";
          case REGISTRY -> "/v1/registry";
        };

    assertEquals(
        List.of(
            "GET /v1/info\nAuthorization: Bearer " + KEY + "\nAssembly-Protocol: 0.4.0",
            "GET " + target + "\nAuthorization: Bearer " + KEY),
        server.requests());
  }

  private static void assertReading(String breaks, Reading<String> reading) {
    switch (breaks) {
      case NONE, "R-STORE-4" -> assertInstanceOf(Reading.Accepted.class, reading);
      case "R-STORE-3" -> assertCause(Cause.NOT_CANONICAL, reading);
      case "R-STORE-2" -> assertCause(Cause.MISNAMED, reading);
      case "R-STORE-5", "R-STORE-8" -> assertCause(Cause.INVALID_MEMBERS, reading);
      case "R-STORE-6" -> assertCause(Cause.INVALID_CHUNKS, reading);
      default -> throw new AssertionError(breaks);
    }
  }

  private static void assertCause(Cause cause, Reading<String> reading) {
    assertEquals(cause, assertInstanceOf(Reading.Refused.class, reading).refusal().cause());
  }

  // The files whose bytes, and not only whose name, a reader refuses.
  private static boolean refusedBy(String breaks) {
    return List.of("R-STORE-3", "R-STORE-5", "R-STORE-6", "R-STORE-8").contains(breaks);
  }

  private static Path storedFile(Fixture fixture, StoredKind kind) throws IOException {
    try (Stream<Path> files = Files.list(fixture.directory().resolve(kind.directory()))) {
      List<Path> found = files.toList();
      assertEquals(1, found.size(), fixture.name() + " holds one stored file");
      return found.getFirst();
    }
  }

  // The paths of the stored files under a site, relative to it.
  // What a fetch into a site with no store adds: the stored file, and for a snapshot the three
  // empty lock files it makes the store with.
  private static List<String> added(StoredKind kind, String stored) {
    var added = new ArrayList<String>(List.of(stored));
    if (kind == StoredKind.SNAPSHOT) {
      added.addAll(
          List.of(
              ".ae/snapshots/.fetch.lock",
              ".ae/snapshots/.plan.lock",
              ".ae/snapshots/.prune.lock"));
    }
    return added.stream().sorted().toList();
  }

  private static List<String> storedFiles(Path site) throws IOException {
    var found = new ArrayList<String>();
    for (StoredKind kind : StoredKind.values()) {
      Path directory = site.resolve(kind.directory());
      if (Files.isDirectory(directory)) {
        try (Stream<Path> files = Files.list(directory)) {
          files.forEach(file -> found.add(site.relativize(file).toString().replace('\\', '/')));
        }
      }
    }
    return found.stream().sorted().toList();
  }

  private static void delete(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }

  // The case directories in name order, each with its row. A directory with no row, a row with no
  // directory, and too few cases are failures: a run that checked nothing would pass by default.
  private static Stream<Fixture> cases() throws IOException {
    Map<String, Listed> listed = index();
    var fixtures = new ArrayList<Fixture>();
    List<Path> directories;
    try (Stream<Path> children = Files.list(FIXTURES)) {
      directories = children.filter(Files::isDirectory).sorted().toList();
    }

    for (Path directory : directories) {
      String name = directory.getFileName().toString();
      assertNotNull(listed.get(name), name + " has no row in " + INDEX);
      fixtures.add(new Fixture(name, directory, listed.get(name)));
    }

    assertEquals(listed.size(), fixtures.size(), "a row of " + INDEX + " has no directory");
    assertFalse(fixtures.isEmpty(), "there are no cases under " + FIXTURES);
    return fixtures.stream();
  }

  // The rows of the table under `## Cases`: a case, what it breaks and the answer it comes from.
  private static Map<String, Listed> index() throws IOException {
    List<String> lines = Files.readAllLines(FIXTURES.resolve(INDEX), StandardCharsets.UTF_8);
    var listed = new TreeMap<String, Listed>();
    boolean inCases = false;
    for (String line : lines) {
      if (line.startsWith("## ")) {
        inCases = line.equals(CASES_HEADING);
      } else if (inCases && line.startsWith("| `")) {
        String[] cells = line.split("\\|", -1);
        listed.put(plain(cells[1]), new Listed(plain(cells[2]), plain(cells[3])));
      }
    }

    assertFalse(listed.isEmpty(), INDEX + " lists no cases");
    return listed;
  }

  // A cell's text, without the code span the index writes a case or a requirement in; `none` is
  // written plain.
  private static String plain(String cell) {
    String text = cell.strip();
    if (text.startsWith("`") && text.endsWith("`")) {
      return text.substring(1, text.length() - 1);
    }
    assertEquals(NONE, text, "not a code span: " + cell);
    return text;
  }
}

package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what `ae` prints with nothing after it: always on standard error with status 2, and in a
/// world the one step that comes next.
class StartScreenTest {
  private static final String STORED = "0".repeat(64) + ".json";
  private static final String GENERAL =
      """
      All commands:     ae --help
      First steps:      https://assemblyengine.org/
      """;

  @TempDir Path temporary;
  private Path folder;

  @BeforeEach
  void resolveTheFolder() throws IOException {
    // `servers.json` names a world by the path `ae` finds it at, with no link in it.
    folder = temporary.toRealPath();
  }

  @Test
  void aFolderWithNoWorldNamesTheCommandThatMakesOne() throws IOException {
    assertEquals(
        """
        There is no world in this folder.

        Create one:       ae world create --help
        """
            + GENERAL,
        start(folder));
    assertEquals(List.of(), files());
  }

  @Test
  void aWorldWithoutAServerConnectsOneFirst() throws IOException {
    world();
    assertNext("Connect a server: https://assemblyengine.org/", folder);

    store("snapshots");
    assertNext("Connect a server: https://assemblyengine.org/", folder);
  }

  @Test
  void aServersFileThatDoesNotServeTheWorldIsNoServer() throws IOException {
    world();
    for (String servers : List.of("not json", "{}", servers("/srv/elsewhere"))) {
      Files.writeString(folder.resolve("servers.json"), servers);
      assertNext("Connect a server: https://assemblyengine.org/", folder);
    }
  }

  @Test
  void aConnectedWorldFetchesWhatIsMissingAndThenPlans() throws IOException {
    world();
    Files.writeString(folder.resolve("servers.json"), servers(folder.toString()));
    assertNext("Fetch a snapshot: ae fetch snapshot --help", folder);

    // A file with another name is not a stored snapshot.
    Path stray = Files.createDirectories(folder.resolve(".ae-world/snapshots")).resolve("x.json");
    Files.writeString(stray, "{}");
    assertNext("Fetch a snapshot: ae fetch snapshot --help", folder);

    store("snapshots");
    assertNext("Fetch registry:   ae fetch registry --help", folder);

    store("registry");
    assertNext("Make a plan:      ae plan --assembly bay --help", folder);
  }

  @Test
  void aWorldWithBothStoredFilesPlansWithoutAServer() throws IOException {
    world();
    store("snapshots");
    store("registry");

    assertNext("Make a plan:      ae plan --assembly bay --help", folder);
    assertNext("Make a plan:      ae plan --assembly bay --help", folder.resolve("bay"));
  }

  @Test
  void aWorldThatCannotBeOpenedSaysWhyAndOffersNoNewOne() throws IOException {
    world();
    Files.writeString(folder.resolve("world.ae"), "world hall {");
    List<String> before = files();

    String printed = start(folder);

    String first = "There is a world here that `ae` cannot open.\n";
    assertEquals(first, printed.substring(0, Math.min(first.length(), printed.length())));
    String reason = printed.substring(first.length(), printed.length() - GENERAL.length());
    assertEquals(reason.strip() + "\n\n", reason);
    assertEquals(GENERAL, printed.substring(printed.length() - GENERAL.length()));
    assertEquals(before, files());
  }

  @Test
  void aWorldWhoseHeaderCannotBeReadSaysItCannotBeOpened() throws IOException {
    world();
    assertEquals(
        "There is a world here that `ae` cannot open.\n. Could not open the world.\n\n" + GENERAL,
        startDenied(folder.resolve("world.ae")));
  }

  @Test
  void whatCannotBeReadInAnOpenedWorldCountsAsMissing() throws IOException {
    world();
    Path file = folder.resolve("servers.json");
    Files.writeString(file, servers(folder.toString()));
    store("snapshots");
    store("registry");
    String opened = "This is the world `hall`, with the assembly `bay`.\n\n";

    assertEquals(
        opened + "Fetch a snapshot: ae fetch snapshot --help\n" + GENERAL,
        startDenied(folder.resolve(".ae-world/snapshots")));
    assertEquals(
        opened + "Fetch registry:   ae fetch registry --help\n" + GENERAL,
        startDenied(folder.resolve(".ae-world/registry")));

    Files.delete(folder.resolve(".ae-world/registry").resolve(STORED));
    assertEquals(
        opened + "Connect a server: https://assemblyengine.org/\n" + GENERAL, startDenied(file));
  }

  /// Runs `ae` alone while nobody may read the path, which can be read again afterward so that the
  /// folder can be removed.
  private String startDenied(Path path) throws IOException {
    Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
    Files.setPosixFilePermissions(path, Set.of());
    try {
      return start(folder);
    } finally {
      Files.setPosixFilePermissions(path, permissions);
    }
  }

  @Test
  void anOptionWithNoCommandIsStillRefused() {
    assertEquals(
        "AE1003 missing_command: The command line is not accepted: missing_command.\n",
        run(List.of("--json"), folder));
    String plain = run(List.of("--short"), folder);
    assertEquals("error[AE1003]: `ae --short` needs a command after it.\n", plain);
  }

  private void assertNext(String row, Path directory) throws IOException {
    List<String> before = files();
    assertEquals(
        "This is the world `hall`, with the assembly `bay`.\n\n" + row + "\n" + GENERAL,
        start(directory));
    assertEquals(before, files());
  }

  /// Runs `ae` alone in the directory and returns what it wrote.
  private static String start(Path directory) {
    return run(List.of(), directory);
  }

  /// Runs `ae`, which writes only to standard error and exits with status 2, and returns the text.
  private static String run(List<String> line, Path directory) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            line,
            directory,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
    assertEquals(ExitCode.USAGE.status(), status);
    assertEquals("", out.toString(StandardCharsets.UTF_8));
    return err.toString(StandardCharsets.UTF_8);
  }

  private void world() throws IOException {
    Files.createDirectories(folder.resolve("bay"));
    Files.createDirectories(folder.resolve(".ae-world"));
    Files.writeString(folder.resolve("world.ae"), "world hall { language = 1 format = 2 }\n");
    Files.writeString(
        folder.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\""
            + " bounds = { min = [0, 0, 0] max = [1, 1, 1] } }\n");
    Files.writeString(
        folder.resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
  }

  /// A stored file is known by its name, so its content is never read here.
  private void store(String kind) throws IOException {
    Path directory = Files.createDirectories(folder.resolve(".ae-world").resolve(kind));
    Files.writeString(directory.resolve(STORED), "not read");
  }

  private static String servers(String site) {
    return "{\"main\":{\"key\":\"key\",\"port\":25580,\"sandbox\":false,\"sites\":[\""
        + site
        + "\"]}}";
  }

  private List<String> files() throws IOException {
    try (Stream<Path> all = Files.walk(folder)) {
      return all.filter(Files::isRegularFile).map(Path::toString).sorted().toList();
    }
  }
}

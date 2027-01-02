package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.assemblyengine.engine.apply.JsonPaths;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/query` through the `ae` command: `ae info`
/// against a fake sync mod and `ae query` over the stored files a case lays in its site, with the
/// help of both. A case is the sections of one `case.txt`, and the test holds standard output,
/// standard error, the exit status and, for `ae info`, the one request the mod received, to what
/// the case states; the files of the site to what they were before the run; and, for `ae query`,
/// the run to no connection to any address and to no file of the site it was not given, which a
/// decoy `servers.json` that would answer, a design file and a lock that do not parse would show.
/// It enumerates the directory, so a new case is run without being listed, and it fails when the
/// directory holds none.
class QueryConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "query");
  private static final String POOL = "pool";
  private static final Path SITE_SNAPSHOTS = Path.of(".ae-world", "snapshots");
  private static final Path SITE_MANIFESTS = Path.of(".ae-world", "manifests");

  // What a query must neither read nor change: a servers.json whose server would answer on a port
  // nothing listens on, which a run that reached a server would show by a connection, and a design
  // file and a lock that a run that compiled the site would fail on.
  private static final Map<String, byte[]> DECOYS =
      Map.of(
          "servers.json",
              bytes(
                  "{\"decoy\": {\"port\": 1, \"key\": \"k\", \"sandbox\": true, \"sites\":"
                      + " [\"{site}\"]}}\n"),
          "bay/broken.ae", bytes("broken part {\n  uses = [\"decoy.component\"]\n"),
          "world.lock", bytes("decoy.component sha256:00\n"));

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(entry -> !entry.getFileName().toString().equals(POOL))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the query fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  /// Where the command runs and where it finds the server configuration.
  private enum Directory {
    WORLD,
    FRESH,
    EMPTY_WITH_EXTERNAL_SERVERS
  }

  /// Reuse the same expectations for info with and without published headers.
  private void run(Path directory) throws IOException {
    Map<String, String> sections = sections(CaseFiles.text(directory.resolve("case.txt")));
    List<String> arguments = lines(sections.get("command"));
    run(sections, arguments, Directory.WORLD);
    if (arguments.contains("info") && sections.containsKey("servers")) {
      run(sections, arguments, Directory.FRESH);
      if (arguments.contains("--json") && sections.get("exit").strip().equals("0")) {
        run(sections, arguments, Directory.EMPTY_WITH_EXTERNAL_SERVERS);
      }
    }
  }

  /// Each run gets its own root and fake mod to isolate requests and file changes.
  private void run(Map<String, String> sections, List<String> arguments, Directory directory)
      throws IOException {
    boolean info = arguments.contains("info");
    Path parent = Files.createTempDirectory("query-case");
    Path work = Files.createDirectory(parent.resolve("hall"));
    int status =
        sections.containsKey("status") ? Integer.parseInt(sections.get("status").strip()) : 200;
    byte[] answer = answer(sections);
    try (var server = new FakeServer(200, new byte[0], status, answer);
        var closed = new ClosedPort()) {
      Map<String, String> placeholders =
          Map.of(
              "{port}",
              Integer.toString(server.port()),
              "{closed}",
              Integer.toString(closed.port()),
              "{site}",
              JsonPaths.inString(work.toString()),
              "{version}",
              ToolVersion.current());
      String dimension =
          lines(sections.getOrDefault("site", "")).contains("snapshot 5af2")
              ? "minecraft:the_end"
              : "minecraft:overworld";
      var expectedFiles = new TreeMap<String, byte[]>();
      if (directory == Directory.WORLD) expectedFiles.putAll(CaseFiles.world(work, dimension));
      layOut(sections, placeholders, work, expectedFiles);
      if (directory == Directory.EMPTY_WITH_EXTERNAL_SERVERS) {
        Path file = Files.move(work.resolve("servers.json"), parent.resolve("servers.json"));
        arguments =
            arguments.stream()
                .map(arg -> arg.equals("servers.json") ? file.toString() : arg)
                .toList();
      }
      if (!info) {
        decoys(placeholders, work, expectedFiles);
      }

      var watch = new Watch();
      CaseFiles.Run run = watched(watch, arguments, work);

      // The help of `ae` is the business of the contracts of every command: the case holds only
      // the lines of this contract's commands.
      if (!sections.containsKey("line")) {
        assertEquals(
            expand(sections.getOrDefault("stdout", ""), placeholders).replace(".ae/", ".ae-world/"),
            run.out(),
            "stdout");
      }
      assertEquals(expand(sections.getOrDefault("stderr", ""), placeholders), run.err(), "stderr");
      assertEquals(Integer.parseInt(sections.get("exit").strip()), run.status(), "exit status");
      for (String line : lines(sections.getOrDefault("line", ""))) {
        assertTrue(
            run.out().contains(line + "\n"),
            "the help of ae holds the line " + line + ":\n" + run.out());
      }

      // An info asks the mod once, with its key. A query, and every run that stops before the
      // request, sends none, to the mod or to any other address.
      assertEquals(
          expand(sections.getOrDefault("request", ""), placeholders).stripTrailing(),
          String.join("\n", server.requests()),
          "requests the mod received");
      if (info) {
        assertTrue(
            watch.requests.stream().allMatch(uri -> uri.getHost().equals("127.0.0.1")),
            "addresses reached: " + watch.requests);
      } else {
        assertTrue(watch.requests.isEmpty(), "addresses reached: " + watch.requests);
      }
      Path checked = directory == Directory.EMPTY_WITH_EXTERNAL_SERVERS ? parent : work;
      CaseFiles.assertSameFiles(expectedFiles, CaseFiles.read(checked));
    } finally {
      CaseFiles.delete(parent);
    }
  }

  // Lays the site: the stored files of the `site` section from the pool, and the `servers.json` of
  // the `servers` section. The files laid are the files the run must leave.
  private void layOut(
      Map<String, String> sections,
      Map<String, String> placeholders,
      Path work,
      Map<String, byte[]> expectedFiles)
      throws IOException {
    for (String line : lines(sections.getOrDefault("site", ""))) {
      String[] parts = line.split(" ", 2);
      boolean manifest = parts[0].equals("manifest");
      Path pool = FIXTURES.resolve(POOL).resolve(manifest ? "manifests" : "snapshots");
      Path from = poolFile(pool, parts[1]);
      Path to = (manifest ? SITE_MANIFESTS : SITE_SNAPSHOTS).resolve(from.getFileName());
      byte[] bytes = Files.readAllBytes(from);
      Files.createDirectories(work.resolve(to).getParent());
      Files.write(work.resolve(to), bytes);
      expectedFiles.put(to.toString().replace('\\', '/'), bytes);
    }

    // A site that holds a store holds its three lock files, as a fetch made it, so that a run that
    // takes a lock of the store would create none here.
    if (Files.isDirectory(work.resolve(SITE_SNAPSHOTS))) {
      for (String lock : List.of(".fetch.lock", ".plan.lock", ".prune.lock")) {
        expectedFiles.put(".ae-world/snapshots/" + lock, new byte[0]);
      }
    }
    for (Map.Entry<String, byte[]> file : new TreeMap<>(expectedFiles).entrySet()) {
      if (file.getValue().length == 0) {
        Path lock = work.resolve(file.getKey());
        Files.createDirectories(lock.getParent());
        Files.write(lock, file.getValue());
      }
    }

    if (sections.containsKey("servers")) {
      byte[] servers =
          expand(sections.get("servers"), placeholders).getBytes(StandardCharsets.UTF_8);
      Files.write(work.resolve("servers.json"), servers);
      expectedFiles.put("servers.json", servers);
    }
  }

  private void decoys(
      Map<String, String> placeholders, Path work, Map<String, byte[]> expectedFiles)
      throws IOException {
    for (Map.Entry<String, byte[]> decoy : DECOYS.entrySet()) {
      byte[] bytes =
          expand(new String(decoy.getValue(), StandardCharsets.UTF_8), placeholders)
              .getBytes(StandardCharsets.UTF_8);
      Files.write(work.resolve(decoy.getKey()), bytes);
      expectedFiles.put(decoy.getKey(), bytes);
    }
  }

  // The one file of a pool directory whose name starts with the prefix.
  private static Path poolFile(Path pool, String prefix) throws IOException {
    try (Stream<Path> files = Files.list(pool)) {
      List<Path> found =
          files.filter(file -> file.getFileName().toString().startsWith(prefix)).toList();
      assertEquals(1, found.size(), "the files of " + pool + " that start with " + prefix);
      return found.getFirst();
    }
  }

  // The body of the mod's answer: the `answer` section without its last line feed, or none.
  private static byte[] answer(Map<String, String> sections) {
    String answer = sections.getOrDefault("answer", "");
    String body = answer.isEmpty() ? "" : answer.substring(0, answer.length() - 1);
    return body.getBytes(StandardCharsets.UTF_8);
  }

  // The sections of a case file: each starts at a line `== name` and holds the lines up to the
  // next,
  // each with its line feed.
  static Map<String, String> sections(String text) {
    var sections = new TreeMap<String, String>();
    String name = null;
    var body = new StringBuilder();
    for (String line : text.split("(?<=\n)", -1)) {
      if (line.startsWith("== ")) {
        if (name != null) {
          sections.put(name, body.toString());
        }
        name = line.substring(3).strip();
        body.setLength(0);
      } else {
        body.append(line);
      }
    }
    if (name != null) {
      sections.put(name, body.toString());
    }
    return sections;
  }

  private static List<String> lines(String text) {
    var lines = new ArrayList<String>();
    text.lines().forEach(lines::add);
    return lines;
  }

  private static String expand(String text, Map<String, String> placeholders) {
    String result = text;
    for (Map.Entry<String, String> placeholder : placeholders.entrySet()) {
      result = result.replace(placeholder.getKey(), placeholder.getValue());
    }
    return result;
  }

  // Runs the command with a proxy selector that records the address of every connection the run
  // opens, since a connection of any kind asks the selector for a route first.
  private static CaseFiles.Run watched(Watch watch, List<String> arguments, Path work) {
    ProxySelector before = ProxySelector.getDefault();
    ProxySelector.setDefault(watch);
    try {
      return CaseFiles.run(arguments, work);
    } finally {
      ProxySelector.setDefault(before);
    }
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /// A proxy selector that goes direct and remembers where each connection was meant to go.
  private static final class Watch extends ProxySelector {
    private final List<URI> requests = new CopyOnWriteArrayList<>();

    @Override
    public List<Proxy> select(URI uri) {
      requests.add(uri);
      return List.of(Proxy.NO_PROXY);
    }

    @Override
    public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
  }
}

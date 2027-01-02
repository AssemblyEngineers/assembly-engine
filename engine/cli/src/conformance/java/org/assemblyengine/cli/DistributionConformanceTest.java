package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/distribution` through the `ae` command against a
/// fake host that serves the case's files: standard output, standard error, the exit status, the
/// finding lines of a text run, the requests the host received, in order, and every file the run
/// leaves in the site. It enumerates the directory, so a new case runs without being listed, and it
/// fails when the directory holds none.
///
/// A run may leave the lock file of the site's components and the directory that holds it, and a
/// run that is refused or fails may leave a jar whose bytes have the fingerprint of its path, and a
/// library's directory whose files have the fingerprint of its path. It leaves no other file or
/// directory. The read timeout is shortened for every case, so a host that never answers ends a
/// case in seconds.
class DistributionConformanceTest {
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "distribution");
  private static final String BASE = "base";
  private static final String COMPONENTS_LOCK = ".ae-world/components.lock";
  private static final String JARS = ".ae-world/components/";
  private static final String LIBRARIES = ".ae-world/libraries/";
  private static final Pattern LIBRARY_FILE =
      Pattern.compile(Pattern.quote(LIBRARIES) + "([0-9a-f]{64})/(.+)");
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(2);
  private static final Pattern ADDRESS_PATH =
      Pattern.compile("\"index\"\\s*:\\s*\"https?://[^/\"]+(/[^\"]*)\"");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(directory -> !directory.getFileName().toString().equals(BASE))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the distribution fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  /// The files of a case laid over the base: a file of the case replaces the base's file of that
  /// path.
  private static Map<String, byte[]> layered(Path directory, String name) throws IOException {
    var files = new TreeMap<String, byte[]>();
    if (Files.isDirectory(CASES.resolve(BASE).resolve(name))) {
      files.putAll(CaseFiles.read(CASES.resolve(BASE).resolve(name)));
    }
    if (Files.isDirectory(directory.resolve(name))) {
      files.putAll(CaseFiles.read(directory.resolve(name)));
    }
    return files;
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("distribution-site");
    Path config = Files.createTempDirectory("distribution-config");
    try (var closed = new ClosedPort()) {
      Map<String, byte[]> site = new TreeMap<>(CaseFiles.world(work, "minecraft:overworld"));
      site.putAll(site(directory));
      write(work, site, Map.of());
      Map<String, String> placeholders = new TreeMap<>();
      placeholders.put("{closed}", Integer.toString(closed.port()));
      // The command prints this path as it was typed, in plain text and in JSON. Windows accepts
      // forward slashes, and they read the same in both.
      placeholders.put("{config}", config.toString().replace('\\', '/'));

      Map<String, byte[]> configFiles = layered(directory, "config");
      Map<String, byte[]> served = layered(directory, "served");
      String prefix = addressPath(configFiles.get("distribution.json"));
      var behavior = behavior(directory, served, work);
      try (var host = new DistributionHost(prefix, behavior)) {
        placeholders.put("{port}", Integer.toString(host.port()));
        write(config, configFiles, placeholders);

        List<String> arguments = new ArrayList<>();
        for (String argument : CaseFiles.lines(directory.resolve("command.txt"))) {
          arguments.add(expand(worldPath(argument), placeholders));
        }
        CaseFiles.Run run = CaseFiles.run(arguments, work, READ_TIMEOUT);

        assertOutputs(directory, run, placeholders);
        assertEquals(
            CaseFiles.text(directory.resolve("requests.txt")).stripTrailing(),
            String.join("\n", host.requests()),
            "requests the host received");
        assertSite(directory, changed(directory, site), served, work, run.status());
      }
    } finally {
      CaseFiles.delete(work);
      CaseFiles.delete(config);
    }
  }

  /// The site the run starts in: the base site, the case's files over it, and not the paths the
  /// case removes.
  private static Map<String, byte[]> site(Path directory) throws IOException {
    Map<String, byte[]> site = layered(directory, "site");
    for (String removed : DistributionHost.paths(directory.resolve("site-removed.txt"))) {
      site.remove(removed);
    }
    var world = new TreeMap<String, byte[]>();
    site.forEach((path, bytes) -> world.put(worldPath(path), bytes));
    return world;
  }

  private static String worldPath(String path) {
    return path.replace("ae.lock is not accepted", "The lock file is not accepted")
        .replace("ae.lock", "world.lock")
        .replace(".ae/", ".ae-world/");
  }

  /// The site as it is once the host has changed the files the case has it change.
  private static Map<String, byte[]> changed(Path directory, Map<String, byte[]> site)
      throws IOException {
    var changed = new TreeMap<>(site);
    for (String line : DistributionHost.paths(directory.resolve("during.txt"))) {
      String file = line.split(" ", 2)[1];
      changed.put(worldPath(file), Files.readAllBytes(directory.resolve("during").resolve(file)));
    }
    return changed;
  }

  /// What the host does besides serving, as the case's files state it. A file the run changes when
  /// a path is requested is replaced in the site directory at that moment.
  private static DistributionHost.Behavior behavior(
      Path directory, Map<String, byte[]> served, Path work) throws IOException {
    var files = new TreeMap<>(served);
    DistributionHost.paths(directory.resolve("removed.txt")).forEach(files::remove);

    var during = new TreeMap<String, Runnable>();
    for (String line : DistributionHost.paths(directory.resolve("during.txt"))) {
      String[] parts = line.split(" ", 2);
      byte[] replacement = Files.readAllBytes(directory.resolve("during").resolve(parts[1]));
      during.put(
          parts[0],
          () -> {
            try {
              Files.write(work.resolve(worldPath(parts[1])), replacement);
            } catch (IOException e) {
              throw new IllegalStateException(e);
            }
          });
    }
    return new DistributionHost.Behavior(
        files,
        DistributionHost.statuses(directory.resolve("statuses.txt")),
        DistributionHost.paths(directory.resolve("hangs.txt")),
        DistributionHost.paths(directory.resolve("endless.txt")),
        DistributionHost.counts(directory.resolve("closes.txt")),
        during);
  }

  /// The path of the address in a distribution file, where the host serves the files, or `/`.
  private static String addressPath(byte[] distribution) {
    Matcher address = ADDRESS_PATH.matcher(new String(distribution, StandardCharsets.UTF_8));
    return address.find() ? address.group(1) : "/";
  }

  private static void write(Path root, Map<String, byte[]> files, Map<String, String> placeholders)
      throws IOException {
    for (Map.Entry<String, byte[]> file : files.entrySet()) {
      Path target = root.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      byte[] bytes =
          placeholders.isEmpty() || !file.getKey().endsWith(".json")
              ? file.getValue()
              : expand(new String(file.getValue(), StandardCharsets.UTF_8), placeholders)
                  .getBytes(StandardCharsets.UTF_8);
      Files.write(target, bytes);
    }
  }

  private static String expand(String text, Map<String, String> placeholders) {
    String result = text;
    for (Map.Entry<String, String> placeholder : placeholders.entrySet()) {
      result = result.replace(placeholder.getKey(), placeholder.getValue());
    }
    return result;
  }

  private static void assertOutputs(
      Path directory, CaseFiles.Run run, Map<String, String> placeholders) throws IOException {
    assertEquals(
        expand(worldPath(CaseFiles.text(directory.resolve("stdout.txt"))), placeholders),
        run.out(),
        "standard output");
    assertEquals(
        expand(worldPath(CaseFiles.text(directory.resolve("stderr.txt"))), placeholders),
        run.err(),
        "standard error");
    assertEquals(
        Integer.parseInt(CaseFiles.text(directory.resolve("exit.txt")).strip()),
        run.status(),
        "exit status");

    Path findings = directory.resolve("findings.txt");
    if (Files.exists(findings)) {
      List<String> expected = new ArrayList<>();
      for (String line : CaseFiles.lines(findings)) {
        expected.add(expand(worldPath(line), placeholders));
      }
      assertEquals(expected, CaseFiles.printedFindings(run.stated()), "findings");
    }
  }

  /// Every file the run leaves in the site: the files it started with, the files `written.txt`
  /// names with the bytes the case gives them, the components lock file and, for a run that did not
  /// finish, the jars whose bytes have the fingerprint of their path.
  private static void assertSite(
      Path directory,
      Map<String, byte[]> started,
      Map<String, byte[]> served,
      Path work,
      int status)
      throws IOException {
    Map<String, byte[]> expected = new TreeMap<>(started);
    Set<String> named = DistributionHost.paths(directory.resolve("written.txt"));
    Map<String, byte[]> known = jarsByDigest(started, served);
    for (String path : named) {
      expected.put(worldPath(path), writtenBytes(directory, worldPath(path), known));
    }

    Map<String, byte[]> actual = new TreeMap<>(CaseFiles.read(work));
    byte[] lockFile = actual.remove(COMPONENTS_LOCK);
    if (lockFile != null) {
      assertEquals(0, lockFile.length, "the components lock file is empty");
    }
    if (status != 0) {
      leftJars(actual, expected);
      leftLibraries(actual, expected);
    }
    CaseFiles.assertSameFiles(expected, actual);

    assertDirectories(started, actual, work);
  }

  /// The bytes a case gives a file its run writes: those of `lock.txt`, those under `libraries/`
  /// for a file of a library, and for a jar the known one of its digest.
  private static byte[] writtenBytes(Path directory, String path, Map<String, byte[]> jars)
      throws IOException {
    if (path.equals("world.lock")) {
      return Files.readAllBytes(directory.resolve("lock.txt"));
    }
    if (path.startsWith(LIBRARIES)) {
      return Files.readAllBytes(directory.resolve(path.substring(".ae-world/".length())));
    }
    return jars.get(path.substring(JARS.length(), path.length() - ".jar".length()));
  }

  /// The jars the case gives the run, by the digest of their bytes: those the host serves and those
  /// the site holds.
  private static Map<String, byte[]> jarsByDigest(
      Map<String, byte[]> started, Map<String, byte[]> served) {
    var jars = new TreeMap<String, byte[]>();
    Stream.concat(started.values().stream(), served.values().stream())
        .forEach(bytes -> jars.put(Fingerprint.of(bytes).digits(), bytes));
    return jars;
  }

  /// Takes into the expected files a jar a refused or failed run left whose bytes have the
  /// fingerprint of its path.
  private static void leftJars(Map<String, byte[]> actual, Map<String, byte[]> expected) {
    for (Map.Entry<String, byte[]> file : actual.entrySet()) {
      String path = file.getKey();
      boolean jar = path.startsWith(JARS) && path.endsWith(".jar");
      if (jar && path.equals(JARS + Fingerprint.of(file.getValue()).digits() + ".jar")) {
        expected.putIfAbsent(path, file.getValue());
      }
    }
  }

  /// Takes into the expected files those of a library's directory a refused or failed run left,
  /// when together they have the fingerprint of the directory's path.
  private static void leftLibraries(Map<String, byte[]> actual, Map<String, byte[]> expected) {
    var directories = new TreeMap<String, SortedMap<String, byte[]>>();
    for (Map.Entry<String, byte[]> file : actual.entrySet()) {
      Matcher library = LIBRARY_FILE.matcher(file.getKey());
      if (library.matches()) {
        directories
            .computeIfAbsent(library.group(1), directory -> new TreeMap<>(CodePointOrder.INSTANCE))
            .put(library.group(2), file.getValue());
      }
    }

    directories.forEach((digest, files) -> {
      if (digest.equals(fingerprint(files).digits())) {
        files.forEach(
            (path, bytes) -> expected.putIfAbsent(LIBRARIES + digest + "/" + path, bytes));
      }
    });
  }

  /// The fingerprint of a library's directory: that of the list of each path and the fingerprint of
  /// its bytes.
  private static Fingerprint fingerprint(SortedMap<String, byte[]> files) {
    List<JsonValue> pairs = new ArrayList<>();
    files.forEach((path, bytes) ->
        pairs.add(
            new JsonArray(
                List.of(new JsonString(path), new JsonString(Fingerprint.of(bytes).text())))));
    return Fingerprint.of(new JsonArray(pairs));
  }

  /// A directory the run leaves is one that holds a file of the site.
  private static void assertDirectories(
      Map<String, byte[]> started, Map<String, byte[]> actual, Path work) throws IOException {
    Set<String> allowed = new TreeSet<>();
    for (String path :
        Stream.concat(started.keySet().stream(), actual.keySet().stream()).toList()) {
      for (Path parent = Path.of(path).getParent(); parent != null; parent = parent.getParent()) {
        allowed.add(parent.toString().replace('\\', '/'));
      }
    }
    allowed.add(".ae-world");

    try (Stream<Path> walk = Files.walk(work)) {
      for (Path path : walk.filter(Files::isDirectory).toList()) {
        String relative = work.relativize(path).toString().replace('\\', '/');
        assertTrue(relative.isEmpty() || allowed.contains(relative), "stray directory " + relative);
      }
    }
  }
}

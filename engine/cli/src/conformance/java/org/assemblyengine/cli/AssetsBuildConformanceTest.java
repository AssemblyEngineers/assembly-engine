package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/assets-build` through the `ae` command: a case
/// is a command line in a copy of the base inputs with the case's own files laid over them, and the
/// standard output, standard error, exit status, finding lines and, for a run that finishes, the
/// archive it wrote are held to the case. Every file outside the `--out` path must be as the run
/// found it, and a run that refuses or fails must leave `--out` as it was too, which also fails a
/// scratch file left in its folder. A case that needs a case-insensitive file system, symbolic
/// links or a process that is not root is skipped on a machine that lacks it, and the rest run.
class AssetsBuildConformanceTest {
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "assets-build");
  private static final Path BASE = CASES.resolve("base").resolve("inputs");
  private static final String ZEROS = "zeros:";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(directory -> Files.isRegularFile(directory.resolve("case.txt")))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the asset archive build fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Map<String, String> sections = sections(CaseFiles.text(directory.resolve("case.txt")));
    for (String need : lines(sections.getOrDefault("needs", ""))) {
      assumeTrue(Machine.has(need), "this machine lacks: " + need);
    }

    Path work = Files.createTempDirectory("assets-build-case");
    List<Path> restricted = List.of();
    try {
      restricted = AssetsBuildInputs.lay(BASE, directory.resolve("inputs"), work);
      Map<String, String> before = snapshot(work);
      List<String> arguments = lines(sections.get("command"));

      CaseFiles.Run run = CaseFiles.run(arguments, work);

      assertOutputs(sections, arguments, run);
      assertFiles(sections, arguments, work, before, run.status());
    } finally {
      AssetsBuildInputs.restore(restricted);
      CaseFiles.delete(work);
    }
  }

  // A section starts at a line `== name` and holds the lines up to the next such line, each with
  // its line feed.
  private static Map<String, String> sections(String text) {
    var sections = new LinkedHashMap<String, String>();
    String name = null;
    var body = new StringBuilder();

    for (String line : Pattern.compile("(?<=\n)").splitAsStream(text).toList()) {
      if (line.startsWith("== ")) {
        if (name != null) {
          sections.put(name, body.toString());
        }
        name = line.substring("== ".length()).strip();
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

  // The lines of a section without their line feeds, so an empty line in the middle is an empty
  // argument.
  private static List<String> lines(String section) {
    if (section == null || section.isEmpty()) {
      return List.of();
    }
    return List.of(section.substring(0, section.length() - 1).split("\n", -1));
  }

  private static void assertOutputs(
      Map<String, String> sections, List<String> arguments, CaseFiles.Run run) {
    assertEquals(Integer.parseInt(sections.get("exit").strip()), run.status(), "exit status");
    if (sections.containsKey("line")) {
      String wanted = lines(sections.get("line")).getFirst();
      assertTrue(run.out().lines().anyMatch(wanted::equals), "the help holds the line");
      return;
    }

    assertEquals(sections.getOrDefault("stdout", ""), run.out(), "stdout");
    assertEquals(sections.getOrDefault("stderr", ""), run.err(), "stderr");
    if (sections.containsKey("findings")) {
      assertFalse(
          arguments.getFirst().equals("--json"), "a --json case states its findings in its stdout");
      assertEquals(
          lines(sections.get("findings")), CaseFiles.printedFindings(run.stated()), "findings");
    }
  }

  private void assertFiles(
      Map<String, String> sections,
      List<String> arguments,
      Path work,
      Map<String, String> before,
      int status)
      throws IOException {
    Map<String, String> after = snapshot(work);
    if (!sections.containsKey("archive")) {
      assertEquals(before, after, "a run that writes no archive changes no file");
      return;
    }
    assertEquals(0, status, "a run that writes an archive finishes");

    String out = arguments.get(arguments.indexOf("--out") + 1);
    Path archive = work.resolve(out);
    Map<String, String> expected = new TreeMap<>(before);
    expected.remove(work.relativize(archive.normalize()).toString());
    after.remove(work.relativize(archive.normalize()).toString());
    assertEquals(expected, after, "a run that finishes changes no file but --out");
    assertArchive(sections.get("archive"), archive);
  }

  // The first line is the fingerprint of the archive's bytes. Then one line for each entry in
  // order: its name, a space, and its text, or `zeros:` and the count of its zero bytes.
  private static void assertArchive(String expected, Path archive) throws IOException {
    List<String> lines = lines(expected);
    assertEquals(lines.getFirst(), fingerprint(archive), "the fingerprint of the archive");

    var names = new ArrayList<String>();
    var contents = new ArrayList<String>();
    try (var zip = new ZipFile(archive.toFile())) {
      for (ZipEntry entry : Collections.list(zip.entries())) {
        assertEquals(ZipEntry.STORED, entry.getMethod(), entry.getName() + " is stored");
        names.add(entry.getName());
        contents.add(content(zip, entry, lines.subList(1, lines.size())));
      }
    }

    var wanted = new ArrayList<String>();
    var wantedNames = new ArrayList<String>();
    for (String line : lines.subList(1, lines.size())) {
      int space = line.indexOf(' ');
      wantedNames.add(line.substring(0, space));
      wanted.add(line.substring(space + 1));
    }
    assertEquals(wantedNames, names, "the entries of the archive, in order");
    assertEquals(wanted, contents, "the contents of the entries");
  }

  // The text of an entry, or `zeros:` and its count when it holds only zero bytes and the case
  // states it so, read without holding more than a block.
  private static String content(ZipFile zip, ZipEntry entry, List<String> wanted)
      throws IOException {
    boolean zeros =
        wanted.stream().anyMatch(line -> line.startsWith(entry.getName() + " " + ZEROS));
    try (InputStream bytes = zip.getInputStream(entry)) {
      if (!zeros) {
        return new String(bytes.readAllBytes(), StandardCharsets.UTF_8);
      }

      long count = 0;
      byte[] block = new byte[1 << 16];
      for (int read = bytes.read(block); read >= 0; read = bytes.read(block)) {
        for (int i = 0; i < read; i++) {
          assertEquals(0, block[i], "a zero byte of " + entry.getName());
        }
        count += read;
      }
      return ZEROS + count;
    }
  }

  private static String fingerprint(Path file) throws IOException {
    try (InputStream bytes = Files.newInputStream(file)) {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] block = new byte[1 << 16];
      for (int read = bytes.read(block); read >= 0; read = bytes.read(block)) {
        digest.update(block, 0, read);
      }
      return "sha256:" + HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every Java platform has SHA-256", e);
    }
  }

  // Every path of the working directory with what it holds: a folder, a link and its target, a
  // file and the digest of its bytes, or a path the process cannot read or list.
  private static Map<String, String> snapshot(Path work) throws IOException {
    var found = new TreeMap<String, String>();
    walk(work, work, found);
    return found;
  }

  private static void walk(Path root, Path path, Map<String, String> found) throws IOException {
    String name = root.relativize(path).toString();
    if (Files.isSymbolicLink(path)) {
      found.put(name, "link to " + Files.readSymbolicLink(path));
    } else if (Files.isDirectory(path)) {
      found.put(name, "folder " + permissions(path));
      if (Files.isReadable(path)) {
        try (Stream<Path> children = Files.list(path)) {
          for (Path child : children.sorted().toList()) {
            walk(root, child, found);
          }
        }
      }
    } else if (Files.isReadable(path)) {
      found.put(name, "file " + fingerprint(path));
    } else {
      found.put(name, "unreadable file");
    }
  }

  // Windows has no such permissions, so there is nothing of them a build could change.
  private static String permissions(Path folder) throws IOException {
    return hasPermissions(folder)
        ? PosixFilePermissions.toString(Files.getPosixFilePermissions(folder))
        : "";
  }

  private static boolean hasPermissions(Path path) {
    return path.getFileSystem().supportedFileAttributeViews().contains("posix");
  }

  /// What the machine the test runs on can do.
  private static final class Machine {
    private static final String CASE_INSENSITIVE = "case-insensitive file system";
    private static final String LINKS = "symbolic links";
    private static final String NOT_ROOT = "not running as root";

    private Machine() {}

    static boolean has(String need) throws IOException {
      return switch (need) {
        case CASE_INSENSITIVE -> foldsCase();
        case LINKS -> makesLinks();
        case NOT_ROOT -> isRefusedWhatModeRefuses();
        default -> throw new IllegalArgumentException("an unknown need: " + need);
      };
    }

    private static boolean foldsCase() throws IOException {
      Path folder = Files.createTempDirectory("assets-build-probe");
      try {
        Path file = Files.createFile(folder.resolve("probe"));
        return Files.exists(folder.resolve("PROBE"), LinkOption.NOFOLLOW_LINKS)
            && Files.isSameFile(file, folder.resolve("PROBE"));
      } finally {
        CaseFiles.delete(folder);
      }
    }

    private static boolean makesLinks() throws IOException {
      Path folder = Files.createTempDirectory("assets-build-probe");
      try {
        Files.createSymbolicLink(folder.resolve("link"), folder);
        return true;
      } catch (UnsupportedOperationException | IOException e) {
        return false;
      } finally {
        CaseFiles.delete(folder);
      }
    }

    // A process that is root reads a file whose mode refuses everyone, and Windows has no mode.
    private static boolean isRefusedWhatModeRefuses() throws IOException {
      Path folder = Files.createTempDirectory("assets-build-probe");
      try {
        if (!hasPermissions(folder)) return false;
        Path file = Files.createFile(folder.resolve("locked"));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
        return !Files.isReadable(file);
      } finally {
        // Deleting a file needs rights to its folder only, so the mode can stay.
        CaseFiles.delete(folder);
      }
    }
  }
}

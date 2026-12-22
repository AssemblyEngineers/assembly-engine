package org.assemblyengine.engine.language;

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
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of the language fixtures through the engine: the findings of `SiteCheck.inspect`
/// against the element kinds of the case's `kinds.txt`, the roles of its `roles.txt` and the
/// libraries of its `libraries.txt`, the canonical form of every file, and that formatting a
/// canonical file changes nothing. It enumerates the fixture directory, so a new case is run
/// without being listed, and it fails when the directory holds none. It covers the language's
/// stages, binding rules, canonical form and `owns` blocks. How an adopted cell lands in a plan is
/// covered by the plan directory fixtures, and `PlanHashTest` in `cli` shows that canonical form
/// does not depend on the locale or the clock.
class LanguageConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "language");
  private static final String HEX = ".hex";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the language fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Path site = Files.createTempDirectory("language-case");
    try {
      materialize(directory.resolve("site"), site);
      Kinds kinds = kinds(directory);
      List<String> libraries = List.copyOf(kinds.libraries().keySet());
      Map<String, byte[]> files = read(site, libraries);
      List<String> actual =
          TestSites.check(files, kinds, path -> SiteDirectory.isDataFile(site, libraries, path))
              .stream()
              .map(this::entry)
              .toList();

      assertEquals(expectedFindings(directory), actual, "findings");
      assertRefusals(files, actual);
      if (Files.isDirectory(directory.resolve("canonical"))) {
        assertCanonical(directory.resolve("canonical"), files);
      } else {
        assertFalse(isValid(directory), "a valid case has a canonical form");
      }
    } finally {
      delete(site);
    }
  }

  // The components the case's `kinds.txt` locks and the element kinds they register, with the
  // roles of its `roles.txt` and the libraries of its `libraries.txt`, each none without its file.
  private Kinds kinds(Path directory) throws IOException {
    Path file = directory.resolve("kinds.txt");
    var components = new TreeMap<String, Map<String, Map<String, Kinds.Declared>>>();
    List<String> lines =
        Files.isRegularFile(file) ? Files.readAllLines(file, StandardCharsets.UTF_8) : List.of();

    for (String line : lines) {
      List<String> fields = List.of(line.split(" "));
      Map<String, Map<String, Kinds.Declared>> kinds =
          components.computeIfAbsent(fields.getFirst(), _ -> new TreeMap<>());
      if (fields.size() == 1) {
        continue;
      }

      var members = new TreeMap<String, Kinds.Declared>();
      // The marker of a part kind, whose elements hold an `on` and a `slot`.
      int from = 2;
      if (fields.size() > 2 && fields.get(2).equals("part")) {
        members.put("on", Kinds.Declared.required(Kinds.Type.ELEMENT));
        members.put("slot", Kinds.Declared.required(Kinds.Type.SLOT));
        from = 3;
      }

      for (String member : fields.subList(from, fields.size())) {
        int colon = member.indexOf(':');
        String type = member.substring(colon + 1).toUpperCase(Locale.ROOT);
        members.put(member.substring(0, colon), Kinds.Declared.required(Kinds.Type.valueOf(type)));
      }
      kinds.put(fields.get(1), members);
    }
    var libraries = new TreeMap<String, List<String>>();
    var libraryIds = new TreeMap<String, String>();
    libraries(directory, libraries, libraryIds);
    return new Kinds(components, roles(directory), libraries, Map.of(), libraryIds);
  }

  // The directory of each library the case's `libraries.txt` gives, relative to the site, with
  // the components its `uses` lists, and that directory by the library's id, or none without the
  // file.
  private void libraries(
      Path directory, Map<String, List<String>> libraries, Map<String, String> libraryIds)
      throws IOException {
    Path file = directory.resolve("libraries.txt");
    if (Files.isRegularFile(file)) {
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        List<String> fields = List.of(line.split(" "));
        String path = ".ae/libraries/" + fields.get(1);
        libraries.put(path, fields.subList(2, fields.size()));
        libraryIds.put(fields.getFirst(), path);
      }
    }
  }

  // The roles the case's `roles.txt` gives each component, or none without the file.
  private Map<String, Set<String>> roles(Path directory) throws IOException {
    Path file = directory.resolve("roles.txt");
    var roles = new TreeMap<String, Set<String>>();
    if (Files.isRegularFile(file)) {
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        int space = line.indexOf(' ');
        roles
            .computeIfAbsent(line.substring(0, space), _ -> new TreeSet<>())
            .add(line.substring(space + 1));
      }
    }
    return roles;
  }

  // Writes the case's site to a directory, turning each hex file into the file it stands for.
  private void materialize(Path from, Path to) throws IOException {
    List<Path> files;
    try (Stream<Path> walk = Files.walk(from)) {
      files = walk.filter(Files::isRegularFile).sorted().toList();
    }

    for (Path file : files) {
      String relative = from.relativize(file).toString().replace('\\', '/');
      byte[] bytes = Files.readAllBytes(file);
      if (relative.endsWith(HEX)) {
        relative = relative.substring(0, relative.length() - HEX.length());
        String digits = new String(bytes, StandardCharsets.US_ASCII).replaceAll("\\s", "");
        bytes = HexFormat.of().parseHex(digits);
      }

      Path target = to.resolve(relative);
      Files.createDirectories(target.getParent());
      Files.write(target, bytes);
    }
  }

  private Map<String, byte[]> read(Path site, List<String> libraries) throws IOException {
    var files = new LinkedHashMap<String, byte[]>();
    for (String path : SiteDirectory.list(site, libraries)) {
      files.put(path, SiteDirectory.read(site, path));
    }
    return files;
  }

  private List<String> expectedFindings(Path directory) throws IOException {
    if (isValid(directory)) {
      return List.of();
    }
    return Files.readAllLines(directory.resolve("findings.txt"), StandardCharsets.UTF_8);
  }

  private boolean isValid(Path directory) throws IOException {
    List<String> lines = Files.readAllLines(directory.resolve("case.txt"), StandardCharsets.UTF_8);
    return lines.getFirst().equals("valid");
  }

  // A fixture line: code, cause, path, line:column or a dash, and for AE2003 the member.
  private String entry(Finding finding) {
    String path;
    String place;
    switch (finding.place()) {
      case Place.Position position -> {
        path = position.path();
        place = position.line() + ":" + position.column();
      }
      case Place.WholeFile file -> {
        path = file.path();
        place = "-";
      }
      case Place.None _ -> {
        path = "-";
        place = "-";
      }
    }

    String member =
        finding instanceof Finding.Named named && finding.code() == Code.MEMBER
            ? " " + named.name()
            : "";
    return finding.code().text() + " " + finding.cause().text() + " " + path + " " + place + member;
  }

  // Formatting refuses exactly the files the syntax stage has findings for, with the same findings.
  private void assertRefusals(Map<String, byte[]> files, List<String> actual) {
    var refused = new ArrayList<String>();
    for (Map.Entry<String, byte[]> file : files.entrySet()) {
      if (Formatter.format(file.getKey(), file.getValue())
          instanceof Outcome.Refused<CanonicalText> r) {
        r.findings().stream().map(this::entry).forEach(refused::add);
      }
    }

    List<String> syntax = actual.stream().filter(line -> line.startsWith("AE1")).toList();
    assertEquals(
        syntax.stream().sorted().toList(),
        refused.stream().sorted().toList(),
        "findings of the files formatting refuses");
  }

  private void assertCanonical(Path canonical, Map<String, byte[]> files) throws IOException {
    List<String> expected = new ArrayList<>();
    try (Stream<Path> walk = Files.walk(canonical)) {
      walk.filter(Files::isRegularFile)
          .forEach(file -> expected.add(canonical.relativize(file).toString().replace('\\', '/')));
    }

    assertEquals(expected.stream().sorted().toList(), files.keySet().stream().sorted().toList());

    for (Map.Entry<String, byte[]> file : files.entrySet()) {
      byte[] want = Files.readAllBytes(canonical.resolve(file.getKey()));
      Outcome<CanonicalText> outcome = Formatter.format(file.getKey(), file.getValue());
      var formatted =
          (CanonicalText) assertInstanceOf(Outcome.Done.class, outcome, file.getKey()).value();
      assertEquals(new String(want, StandardCharsets.UTF_8), formatted.text(), file.getKey());

      // The canonical form of a file in canonical form is the file itself.
      var again =
          (CanonicalText)
              assertInstanceOf(Outcome.Done.class, Formatter.format(file.getKey(), want)).value();
      assertTrue(Arrays.equals(want, again.bytes()), file.getKey() + " is stable");
    }
  }

  private void delete(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }
}

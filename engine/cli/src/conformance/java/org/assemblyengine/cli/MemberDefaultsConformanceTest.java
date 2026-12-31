package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Runs the `member-defaults` cases on a component whose kinds give an element member, a kit member
/// and a raw data file member a default.
class MemberDefaultsConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("member-defaults");
  private static final Path STORED = FIXTURES.resolve("lowering/base/site/.ae");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String COMPONENT = "fixture.fallback";
  private static final String PLAIN_KIT = "data/kits/plain.aekit";
  private static final String PLAIN_NOTES = "data/notes/plain.txt";
  private static final List<String> ENGINE =
      List.of(
          "engine/Entry",
          "engine/Entry$Style",
          "engine/Entry$Post",
          "engine/Entry$Ring",
          "engine/Placed",
          "engine/Placed$Deck",
          "engine/Placed$Pier",
          "engine/Placed$Rail",
          "engine/Placed$Chair");

  @TempDir Path site;
  private Path made;

  @Test
  void aPlanFollowsTheDefaultsOfTheElementAndOfTheDataFiles() throws Exception {
    lay(withStyles(library()), ENGINE);

    assertEquals(expected("plan/cells.txt"), planned());
  }

  @Test
  void aSolverIsGivenTheSameDefaultsAsTheLowerer() throws Exception {
    laySolvable();
    for (String element : List.of("bare", "own", "written")) {
      assertEquals(expected("solve/" + element + ".txt"), solved(element), element);
    }

    // The two say what differs, which is only what the design wrote.
    assertEquals(
        expected("solve/written.txt").replace("written true true", "written false false"),
        expected("solve/bare.txt"));
  }

  @Test
  void aSolveRecordsEachDefaultItsSolverLookedUp() throws Exception {
    laySolvable();
    Path job = jobOf("bare", "report");
    String solution =
        new String(Files.readAllBytes(job.resolve("solution")), StandardCharsets.ISO_8859_1);

    for (String row :
        List.of(
            "[[\"plain_style\",\"width\"],\"INTEGER\",1]",
            "[[\"bare\",\"kit\"],\"DATA_FILE\",\"fixture.fallback:kits/plain.aekit\"]",
            "[[\"bare\",\"notes\"],\"DATA_FILE\",\"fixture.fallback:notes/plain.txt\"]",
            "[[\"bare\",\"style\"],\"ELEMENT\",\"plain_style\"]")) {
      assertTrue(solution.contains(row), solution);
    }
  }

  @Test
  void aSolveThatReadADefaultOfItsDefaultStyleIsCurrentOnceAccepted() throws Exception {
    laySolvable();
    acceptAll();

    assertEquals(List.of(), pending());
  }

  @Test
  void anEditOfTheDefaultFileOfAStyleReachesThePostsThroughItsDigest() throws Exception {
    laySolvable();
    acceptAll();

    var files = library();
    files.put("data/finishes/plain.txt", "gloss\n".getBytes(StandardCharsets.UTF_8));
    lock(files);

    // No post names the file, and the style's own digest does not cover it.
    assertEquals(
        List.of("AE3005 stale bare", "AE3005 stale own", "AE3005 stale written"), pending());
  }

  @Test
  void aFailedElementSilencesTheDeckItCarriesByDefaultAsOneItNames() throws Exception {
    for (String design : List.of("left-out", "written", "alone")) {
      clear();
      lay(library(), ENGINE);
      design("spans/" + design + "/posts.ae");

      assertFindings("spans/" + design + "/findings.txt");
    }
  }

  @Test
  void aPartKindUsesItsDefaultElement() throws Exception {
    lay(withStyles(library()), ENGINE);
    design("parts/posts.ae");

    assertEquals(expected("parts/cells.txt"), planned());
  }

  @Test
  void aListOfPendingSolvesPutsAPostAfterItsDefaultStyle() throws Exception {
    laySolvable();
    acceptAll();
    rewrite("styles.ae", "height = 2", "height = 3");

    var run = CaseFiles.run(stored("solve", "--stale"), site);

    assertEquals(0, run.status(), run::printed);
    // By name alone `bare` would come first.
    assertEquals(
        List.of("plain_style", "bare", "written"),
        run.out()
            .lines()
            .filter(line -> line.startsWith("solved: "))
            .map(line ->
                SolveStaleConformanceTest.local(
                    line.substring("solved: ".length(), line.indexOf(','))))
            .toList(),
        run::printed);
  }

  @Test
  void theDefaultStyleCanBeSolvedWhileThePostsThatLeaveItOutAreStale() throws Exception {
    laySolvable();
    acceptAll();
    var files = library();
    files.put(PLAIN_NOTES, "other stone\n".getBytes(StandardCharsets.UTF_8));
    lock(files);

    // Admitted only because the two stale posts read this style.
    done("plain_style", "survey");
  }

  @Test
  void writingADefaultOutChangesNoSolve() throws Exception {
    laySolvable();
    acceptAll();
    assertEquals(List.of(), pending());

    rewrite(
        "posts.ae",
        "max = [2, 0, 2]\n  }\n",
        """
        max = [2, 0, 2]
          }
          style = plain_style
          kit = "fixture.fallback:kits/plain.aekit"
          notes = "fixture.fallback:notes/plain.txt"
        """);
    assertEquals(List.of(), pending());
  }

  @Test
  void anEditOfTheDefaultElementLeavesOtherElementsCurrent() throws Exception {
    laySolvable();
    acceptAll();

    rewrite("styles.ae", "height = 2", "height = 3");
    // A post waits for its style before its own solve is looked at.
    assertEquals(
        List.of("AE3003 dependency bare", "AE3003 dependency written", "AE3005 stale plain_style"),
        pending());

    accept("plain_style", "survey");
    assertEquals(List.of("AE3005 stale bare", "AE3005 stale written"), pending());
  }

  @Test
  void anEditOfADefaultFileLeavesOtherElementsCurrent() throws Exception {
    for (var edit :
        Map.of(PLAIN_NOTES, "other stone\n", PLAIN_KIT, kit("dirt", "tall")).entrySet()) {
      clear();
      laySolvable();
      acceptAll();

      var files = library();
      files.put(edit.getKey(), edit.getValue().getBytes(StandardCharsets.UTF_8));
      lock(files);

      assertEquals(List.of("AE3005 stale bare", "AE3005 stale written"), pending(), edit.getKey());
    }
  }

  @Test
  void aDefaultFileIsADataFileOfThePlan() throws Exception {
    lay(withStyles(library()), ENGINE);
    // No other element names the two files of the library.
    Files.writeString(
        site.resolve("bay/posts.ae"), "post bare { at = { min = [2, 0, 2] max = [2, 0, 2] } }\n");

    planned();

    var files = new ArrayList<String>();
    for (JsonNode file : manifest().path("data_files")) {
      files.add(file.asString().replaceAll("[0-9a-f]{64}", "<digest>"));
    }
    assertEquals(
        List.of(
            ".ae-world/libraries/<digest>/data/finishes/plain.txt",
            ".ae-world/libraries/<digest>/data/kits/plain.aekit",
            ".ae-world/libraries/<digest>/data/notes/plain.txt"),
        files);
  }

  @Test
  void aLoopThroughADefaultIsACycle() throws Exception {
    lay(library(), ENGINE);
    design("cycle/posts.ae");

    assertFindings("cycle/findings.txt");
  }

  @Test
  void aSiteWithoutTheLibraryNamesEachDefaultItLacks() throws Exception {
    lay(Map.of(), ENGINE);
    lacking();

    assertFindings("missing/unlocked/findings.txt");
  }

  @Test
  void aLibraryWithoutTheFilesIsMissingThem() throws Exception {
    var files = library();
    files.remove(PLAIN_KIT);
    files.remove(PLAIN_NOTES);
    lay(files, ENGINE);
    lacking();

    assertFindings("missing/absent/findings.txt");
  }

  /// Takes away the styles and puts in the designs that show what is then missing.
  private void lacking() throws IOException {
    Files.delete(site.resolve("bay/styles.ae"));
    design("missing/posts.ae");
  }

  /// Puts one of the case's designs in the place of the posts.
  private void design(String file) throws IOException {
    Files.copy(
        CASES.resolve(file), site.resolve("bay/posts.ae"), StandardCopyOption.REPLACE_EXISTING);
  }

  @Test
  void aDefaultKitWithAFindingIsAFindingOfEachElementThatUsesIt() throws Exception {
    var files = library();
    files.put(PLAIN_KIT, kit("no_such_block", "tall").getBytes(StandardCharsets.UTF_8));
    lay(withStyles(files), ENGINE);
    // Two members of the gate share the default kit, and the gate has one finding.
    Files.writeString(
        site.resolve("bay/posts.ae"), "\ngate gates {}\n", java.nio.file.StandardOpenOption.APPEND);

    assertFindings("missing/unreadable/findings.txt");
  }

  @Test
  void anElementThatReliedOnTheOldNameOfARenamedOneMissesItsDefault() throws Exception {
    laySolvable();
    rewrite("styles.ae", "style plain_style", "style matte_style");

    assertFindings("renamed/findings.txt");
  }

  @Test
  void aDefaultNoMemberCanHaveIsRefused() throws Exception {
    lay(Map.of(), List.of("refused/Entry"), "fixture.fallback.refused.Entry", false);

    assertFindings("refused/findings.txt");
  }

  /// Compares the printed findings of a plan with a case's file, in which `<digest>` stands for the
  /// digits of the jar or the library, which the compiler and the case's files decide.
  private void assertFindings(String file) throws Exception {
    var originals = CaseFiles.read(site);
    var machine = CaseFiles.machineCopy(stored("plan"), site);
    assertEquals("", machine.err());
    var run = CaseFiles.run(stored("plan"), site);
    assertEquals(machine.status(), run.status(), run::printed);
    assertEquals("", run.err());
    String findings = TerminalAssertions.originalFindings(machine.out());
    String wanted =
        expected(file)
            .replace(" at posts.ae:", " at bay/posts.ae:")
            .replace(" at styles.ae:", " at bay/styles.ae:")
            .replace(" at .ae/", " at .ae-world/")
            .replace("span of main_deck", "span of bay.main_deck");
    for (String local : List.of("first", "loop", "left", "plain_style", "tall_style")) {
      wanted = wanted.replace(": " + local + " ", ": bay." + local + " ");
    }
    assertEquals(wanted, findings.replaceAll("[0-9a-f]{64}", "<digest>"), run::printed);
    var event = JSON.readTree(machine.out().lines().toList().getLast());
    String result = event.has("path") ? "planned: " + event.get("path").asString() + "\n" : "";
    assertEquals(
        TerminalAssertions.expanded(findings, machine.out(), originals) + result,
        run.out(),
        run::printed);
  }

  /// The site with the default element among its own designs, so that it can be solved and edited.
  private void laySolvable() throws IOException {
    lay(library(), ENGINE);
  }

  private void lay(Map<String, byte[]> libraryFiles, List<String> engine) throws IOException {
    lay(libraryFiles, engine, "fixture.fallback.engine.Entry", true);
  }

  /// Makes the site: the case's files, without the styles where the library declares them, the
  /// stored snapshot and registry of the lowering cases, the component's jar and the lock.
  private void lay(
      Map<String, byte[]> libraryFiles, List<String> engine, String entry, boolean authored)
      throws IOException {
    copy(CASES.resolve("site"), site.resolve("bay"));
    Files.delete(site.resolve("bay/site.ae"));
    WorkerListFixtures.world(site, "min = [0,-8,0] max = [47,15,15]", "\"fixture.fallback\"");
    if (libraryFiles.containsKey("styles.ae")) {
      Files.delete(site.resolve("bay/styles.ae"));
    }
    copy(STORED, site.resolve(".ae-world"));
    install(engine, entry, authored);
    lock(libraryFiles);
  }

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> files = Files.walk(from)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        Path copy = to.resolve(from.relativize(file).toString());
        Files.createDirectories(Objects.requireNonNull(copy.getParent()));
        Files.copy(file, copy);
      }
    }
  }

  private void clear() throws IOException {
    try (Stream<Path> files = Files.walk(site)) {
      for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
        if (!file.equals(site)) Files.delete(file);
      }
    }
  }

  /// The files of the locked library by path, without the styles.
  private static Map<String, byte[]> library() throws IOException {
    Path root = CASES.resolve("library");
    var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    try (Stream<Path> walked = Files.walk(root)) {
      for (Path file : walked.filter(Files::isRegularFile).toList()) {
        files.put(root.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
      }
    }
    return files;
  }

  private static Map<String, byte[]> withStyles(Map<String, byte[]> files) throws IOException {
    files.put("styles.ae", Files.readAllBytes(CASES.resolve("site/styles.ae")));
    return files;
  }

  private static String kit(String block, String section) {
    return """
    kit plain {
      version = 1
      roles = {
        stone = "minecraft:%s"
      }
      legend = { s = stone }
    }

    section %s {
      bay = 1
      at = [0, 0]
      rows = [
        "s"
      ]
    }
    """
        .formatted(block, section);
  }

  private byte[] jar;

  private void install(List<String> engine, String entry, boolean authored) throws IOException {
    var entries = new ArrayList<>(entries(engine));
    String authoring = "";
    if (authored) {
      entries.add(
          new FixtureZip.Entry(
              "META-INF/assembly/authoring.jar",
              new FixtureZip.Bytes(FixtureZip.write(entries(List.of("authoring/Entry"))))));
      authoring =
          """
          ,"authoring":{"api":"0.2.4","entry":"fixture.fallback.authoring.Entry","exports":[]}\
          """;
    }
    var descriptor =
        """
        {"id":"%s","api":"0.5.24","entry":"%s","requires":[],"exports":[]%s}
        """
            .formatted(COMPONENT, entry, authoring);
    entries.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    jar = FixtureZip.write(entries);
    Path components = Files.createDirectories(site.resolve(".ae-world/components"));
    Files.write(components.resolve(Fingerprint.of(jar).digits() + ".jar"), jar);
  }

  /// Stores the library under the fingerprint of its files and locks it, or locks none.
  private void lock(Map<String, byte[]> files) throws IOException {
    String libraries = "{}";
    if (!files.isEmpty()) {
      var pairs = new ArrayList<JsonValue>();
      files.forEach((path, bytes) ->
          pairs.add(
              new JsonArray(
                  List.of(new JsonString(path), new JsonString(Fingerprint.of(bytes).text())))));
      Fingerprint print = Fingerprint.of(new JsonArray(pairs));
      Path directory = site.resolve(".ae-world/libraries").resolve(print.digits());
      for (var file : files.entrySet()) {
        Path stored = directory.resolve(file.getKey());
        Files.createDirectories(Objects.requireNonNull(stored.getParent()));
        Files.write(stored, file.getValue());
      }
      libraries = "{\"%s\":\"%s\"}".formatted(COMPONENT, print.text());
    }
    Files.writeString(
        site.resolve("world.lock"),
        """
        {"components":{"%s":"%s"},"libraries":%s}
        """
            .formatted(COMPONENT, Fingerprint.of(jar).text(), libraries));
  }

  private static List<FixtureZip.Entry> entries(List<String> classes) throws IOException {
    var entries = new ArrayList<FixtureZip.Entry>();
    for (String name : classes) {
      String path = "fixture/fallback/" + name + ".class";
      try (var input =
          Objects.requireNonNull(
              MemberDefaultsConformanceTest.class.getResourceAsStream("/" + path))) {
        entries.add(new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes())));
      }
    }
    return entries;
  }

  private static String expected(String file) throws IOException {
    return Files.readString(CASES.resolve(file));
  }

  private static String digits(String store) throws IOException {
    try (Stream<Path> files = Files.list(STORED.resolve(store))) {
      String name = files.findFirst().orElseThrow().getFileName().toString();
      return name.substring(0, name.length() - ".json".length());
    }
  }

  private static List<String> stored(String... command) throws IOException {
    var arguments = new ArrayList<>(List.of(command));
    arguments.addAll(List.of("--assembly", "bay"));
    arguments.addAll(List.of("--snapshot", digits("snapshots"), "--registry", digits("registry")));
    return arguments;
  }

  private void rewrite(String file, String from, String to) throws IOException {
    String text = Files.readString(site.resolve("bay").resolve(file));
    assertTrue(text.contains(from), text);
    Files.writeString(site.resolve("bay").resolve(file), text.replace(from, to));
  }

  /// Solves one element and gives the job's directory.
  private Path jobOf(String element, String solver) throws Exception {
    return site.resolve(".ae-world/jobs").resolve(done(element, solver).path("job").asString());
  }

  /// The report the solver gave of one post, which follows the four digests it read.
  private String solved(String element) throws Exception {
    byte[] solution = Files.readAllBytes(jobOf(element, "report").resolve("solution"));
    ByteBuffer payload = Engine.solvedPayload(solution, "answer");
    payload.position(4 * 32);
    return StandardCharsets.UTF_8.decode(payload).toString();
  }

  private JsonNode done(String element, String solver) throws Exception {
    var arguments =
        new ArrayList<>(
            stored("--json", "solve", element, "--component", COMPONENT, "--solver", solver));
    var run = CaseFiles.run(arguments, site);
    assertEquals(0, run.status(), run::printed);
    JsonNode result = JSON.readTree(run.out().lines().toList().getLast()).path("result");
    assertEquals("done", result.path("outcome").asString(), run::printed);
    return result;
  }

  /// Solves one element and puts the solved file in the design, as a review does.
  private void accept(String element, String solver) throws Exception {
    WorldSolverFixture.accept(site, done(element, solver));
  }

  /// Gives every element with a solver a current solved file.
  private void acceptAll() throws Exception {
    for (String element : List.of("plain_style", "tall_style")) accept(element, "survey");
    for (String element : List.of("bare", "own", "written")) accept(element, "report");
  }

  /// The findings of a plan that waits for a solve or has a stale one, as code, cause and name.
  private List<String> pending() throws Exception {
    var run = CaseFiles.run(stored("--json", "plan"), site);
    JsonNode last = JSON.readTree(run.out().lines().toList().getLast());
    var found = new ArrayList<String>();
    for (JsonNode finding : last.path("findings")) {
      // A style sets no cells, which is a warning of every plan of these sites.
      if (finding.path("code").asString().equals("AE5007")) continue;
      found.add(
          finding.path("code").asString()
              + " "
              + finding.path("cause").asString()
              + " "
              + finding.path("name").asString().replace("bay.", ""));
    }
    found.sort(CodePointOrder.INSTANCE);
    return found;
  }

  /// The manifest of the plan last made.
  private JsonNode manifest() throws IOException {
    return JSON.readTree(Files.readAllBytes(made.resolve("manifest.json")));
  }

  /// The cells of a plan of the site, one line each with its element, place and block.
  private String planned() throws Exception {
    var outcome =
        WorldSolverFixture.jobs(site)
            .engine()
            .plan(new DigestPrefix(digits("snapshots")), new DigestPrefix(digits("registry")));
    if (!(outcome instanceof Outcome.Done(var plan))) {
      throw new AssertionError(outcome);
    }
    made = site.resolve(plan.path());
    var lines = new ArrayList<String>();
    try (var files = Files.list(made.resolve("cells"))) {
      for (Path file : files.sorted().toList()) {
        for (JsonNode cell : JSON.readTree(Files.readAllBytes(file))) {
          var at = cell.path("at");
          lines.add(
              SolveStaleConformanceTest.local(cell.path("owner").path("element").asString())
                  + " "
                  + at.get(0).asLong()
                  + " "
                  + at.get(1).asLong()
                  + " "
                  + at.get(2).asLong()
                  + " "
                  + cell.path("to").path("block").asString());
        }
      }
    }
    lines.sort(CodePointOrder.INSTANCE);
    return String.join("\n", lines) + "\n";
  }
}

package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorInputs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Solves the walls of the `solver-kits` cases in the worker, whose solver builds each wall from
/// its kit as the lowerer does, and compares what the solver was told with the case's files and
/// with the cells of a plan of the same site.
class SolverKitConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("solver-kits");
  private static final Path STORED = FIXTURES.resolve("lowering/base/site/.ae");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String COMPONENT = "fixture.kitsolve";
  // The block pack of the lowering fixtures that describes how the stairs of the kits follow their
  // neighbors, whose jar each case holds.
  private static final String PACK =
      "sha256:1e1c0e8fc9cf7abea648dfda882663e0b977792906cc93a492bc057e1d5ba0af";
  private static final List<String> AUTHORING = List.of("authoring/Entry");
  private static final List<String> ENGINE =
      List.of(
          "engine/Entry",
          "engine/Entry$Probe",
          "engine/Entry$SurfaceCheck",
          "engine/Entry$Wall",
          "shared/Walls",
          "shared/Walls$Painter");

  @TempDir Path site;

  private static final String LIBRARY = "fixture.walls:kits/wall.aekit";
  private static final String LOCAL = "kits/copy.aekit";

  @Test
  void preservesTheExactEnvelopeWithoutAReferenceQuestion() throws Exception {
    lay("kit-solve-library");
    accept("eastward", "plain");
    var context =
        "{\"bounds\":[[0,-8,0],[47,15,15]],\"groups\":[],\"member\":\"answer\"}"
            .getBytes(StandardCharsets.UTF_8);
    var expected = ByteBuffer.allocate(13 + context.length + 5);
    expected.put("AEJOBDAT".getBytes(StandardCharsets.UTF_8));
    expected.put((byte) 1).putInt(context.length).put(context);
    expected.put("walls".getBytes(StandardCharsets.UTF_8));
    assertArrayEquals(
        expected.array(), Files.readAllBytes(site.resolve("bay/data/solved/eastward.answer")));
    assertEquals(List.of(), stale(digits("registry")));
  }

  @Test
  void refusesAnEditThatChangesTheReferenceJustRead() throws Exception {
    lay("kit-solve-library");
    copyKit();
    Path source = site.resolve("bay/walls.ae");
    String original = Files.readString(source);
    var run = CaseFiles.run(arguments("eastward", "rename"), site);
    assertNotEquals(0, run.status(), run::printed);
    assertTrue(
        run.printed().contains("the solved file would be stale in the edited design"),
        run::printed);
    assertEquals(original, Files.readString(source));
    assertFalse(Files.exists(site.resolve("bay/data/solved/eastward.answer")));
  }

  @Test
  void repeatsALibraryKitAcrossDesignFiles() throws Exception {
    repeat(LIBRARY, LOCAL, "copy");
  }

  @Test
  void repeatsASiteKitAcrossDesignFiles() throws Exception {
    repeat(LOCAL, LIBRARY, "copy");
  }

  @Test
  void guardedAcceptanceRechecksTheReference() throws Exception {
    repeat(LOCAL, LIBRARY, "guarded");
  }

  /// Changes the reference without changing the file contents after accepting both solves.
  private void repeat(String original, String other, String solver) throws Exception {
    lay("kit-solve-library");
    Path source = site.resolve("bay/walls.ae");
    String walls = Files.readString(source);
    String first = walls.substring(0, walls.indexOf("\n\n") + 1).replace(LIBRARY, original);
    Files.writeString(source, first);
    copyKit();
    var offer = done("eastward", solver);
    var changes = offer.path("edit").path("documentChanges");
    if (solver.equals("guarded")) {
      assertEquals("solveGuard", changes.get(changes.size() - 1).path("kind").asString());
      var parsed = (ReadResult.Accepted) CanonicalJson.readValue(JSON.writeValueAsBytes(offer));
      var review = new SolveReviewRequest(List.of((JsonObject) parsed.value()), Map.of());
      var inputs =
          new EditorInputs(
              Optional.of(new DigestPrefix(digits("snapshots"))),
              Optional.of(new DigestPrefix(digits("registry"))));
      SolveAcceptance.check(WorldSolverFixture.jobs(site), inputs, review);
      Files.writeString(source, first.replace(original, other));
      assertThrows(
          IllegalArgumentException.class,
          () -> SolveAcceptance.check(WorldSolverFixture.jobs(site), inputs, review));
      Files.writeString(source, first);
    } else {
      assertEquals(4, changes.size());
    }
    StaleAcceptance.WorldReview.read(site, List.of(new StaleAcceptance.Offer("eastward", offer)))
        .commit();
    assertEquals(first, Files.readString(source));
    assertTrue(
        Files.readString(site.resolve("bay/more/walls.ae")).contains("kit = \"" + original + "\""));
    assertEquals(List.of(List.of("kit", original)), references("eastward"));
    assertSecondWall();

    // Both names still resolve to exactly the same bytes.
    Files.writeString(source, first.replace(original, other));
    assertEquals(List.of("eastward"), stale(digits("registry")));
  }

  private void copyKit() throws IOException {
    try (var files = Files.walk(site.resolve(".ae-world/libraries"))) {
      var kit = files.filter(path -> path.endsWith("kits/wall.aekit")).findFirst().orElseThrow();
      Files.copy(kit, Files.createDirectories(site.resolve("bay/data/kits")).resolve("copy.aekit"));
    }
  }

  @Test
  void repeatsTheDefaultAndRecordsTheAbsentKit() throws Exception {
    lay("kit-solve-library");
    Path source = site.resolve("bay/walls.ae");
    String sample = "sample first { from = { min = [1, 0, 2] max = [1, 0, 2] } }\n";
    Files.writeString(source, sample);
    var offer = done("first", "sample");
    StaleAcceptance.WorldReview.read(site, List.of(new StaleAcceptance.Offer("first", offer)))
        .commit();
    assertTrue(
        Files.readString(site.resolve("bay/more/walls.ae")).contains("kit = \"" + LIBRARY + "\""));
    assertEquals(List.of(List.of("extra", ""), List.of("kit", LIBRARY)), references("first"));
    assertSecondWall();

    String explicit = sample.replace("from", "kit = \"" + LIBRARY + "\" from");
    Files.writeString(source, explicit);
    assertEquals(List.of(), stale(digits("registry")));
    Files.writeString(source, explicit.replace("from", "extra = \"" + LIBRARY + "\" from"));
    assertEquals(List.of("first"), stale(digits("registry")));
  }

  /// The new wall stands six blocks farther along z than the first wall.
  private void assertSecondWall() throws Exception {
    var expected =
        expected("kit-solve-library", "eastward.txt")
            .lines()
            .map(line -> {
              var cell = line.split(" ", 4);
              int z = Integer.parseInt(cell[2]) + 6;
              return cell[0] + " " + cell[1] + " " + z + " " + cell[3];
            })
            .toList();
    assertEquals(expected, solved("second").lines().toList());
    accept("second", "cells");
    assertEquals(List.of(), stale(digits("registry")));
  }

  /// Reads the context by its framing, independently of the engine's replay.
  private List<List<String>> references(String element) throws IOException {
    var bytes = Files.readAllBytes(site.resolve("bay/data/solved/" + element + ".answer"));
    int length = ByteBuffer.wrap(bytes).getInt(9);
    var context = JSON.readTree(new String(bytes, 13, length, StandardCharsets.UTF_8));
    var rows = new ArrayList<List<String>>();
    for (var row : context.path("kitReferences")) {
      rows.add(List.of(row.get(0).asString(), row.get(1).isNull() ? "" : row.get(1).asString()));
    }
    return rows;
  }

  @Test
  void theSolverAndTheLowererGetOneKit() throws Exception {
    lay("kit-solve-walls");
    Map<String, String> told = new TreeMap<>();
    for (String element : List.of("climbing", "eastward", "plunge", "southward", "vaned")) {
      told.put(element, solved(element));
      assertEquals(expected("kit-solve-walls", element + ".txt"), told.get(element), element);
    }

    Map<String, String> planned = planned();
    for (var wall : told.entrySet()) {
      assertEquals(planned.get(wall.getKey()), wall.getValue(), wall.getKey());
    }
    // Walls that run other ways and climb other ways have other blocks, or this proves little.
    assertNotEquals(told.get("climbing"), told.get("plunge"));
  }

  @Test
  void theSolverAndTheLowererReadTheKitOfALockedLibrary() throws Exception {
    lay("kit-solve-library");
    Map<String, String> told = new TreeMap<>();
    for (String element : List.of("eastward", "southward")) {
      told.put(element, solved(element));
      assertEquals(expected("kit-solve-library", element + ".txt"), told.get(element), element);
    }

    assertEquals(told, planned());
  }

  @Test
  void aSolverCatchesTheRefusalOfABlockItsKitCannotTurn() throws Exception {
    lay("kit-solve-unturnable");

    assertEquals(expected("kit-solve-unturnable", "vaned.txt"), solved("vaned"));
  }

  @Test
  void anEngineLowererChecksDeclaredSurfaces() throws Exception {
    lay("kit-solve-record");
    Path kit = site.resolve("bay/data/kits/wall.aekit");
    Files.writeString(kit, withSurface(Files.readString(kit)));
    Files.writeString(
        site.resolve("bay/walls.ae"),
        """
        surface_check check {
          kit = "kits/wall.aekit"
        }
        """);
    assertInstanceOf(
        Outcome.Done.class,
        WorldSolverFixture.jobs(site)
            .engine()
            .plan(new DigestPrefix(digits("snapshots")), new DigestPrefix(digits("registry"))));
  }

  @Test
  void aSurfaceQuestionGoesStaleWhenTheAnswerChangesEitherWay() throws Exception {
    lay("kit-solve-record");
    Path kit = site.resolve("bay/data/kits/wall.aekit");
    String original = Files.readString(kit);
    accept("own", "has_surface");
    assertEquals(List.of(), stale(digits("registry")));
    Files.writeString(kit, withSurface(original));
    assertEquals(List.of("own"), stale(digits("registry")));
    Files.delete(site.resolve("bay/data/solved/own.answer"));
    accept("own", "has_surface");
    assertEquals(List.of(), stale(digits("registry")));
    Files.writeString(kit, original);
    assertEquals(List.of("own"), stale(digits("registry")));
  }

  private static String withSurface(String kit) {
    return kit.replace(
        "version = 1",
        "version = 2\n  surfaces = { stone = [ { block = \"fixture:vane\" height = 1/2 } ] }");
  }

  @Test
  void aSurfaceRecordsOnlyItsAskedForVariants() throws Exception {
    lay("kit-solve-record");
    Path kit = site.resolve("bay/data/kits/wall.aekit");
    String version2 =
        Files.readString(kit)
            .replace(
                "version = 1",
                """
                version = 2
                  surfaces = {
                    stone = [
                      { block = "fixture:vane" height = 1/2 },
                      { block = "fixture:dial" height = 1/9223372036854775807 }
                    ]
                  }\
                """);
    Files.writeString(kit, version2);
    accept("own", "height");
    accept("south", "plain");
    assertEquals(
        "-1/85070591730234615838173535747377725442",
        StandardCharsets.UTF_8
            .decode(
                Engine.solvedPayload(
                    Files.readAllBytes(site.resolve("bay/data/solved/own.answer")), "answer"))
            .toString());
    assertEquals(List.of(), stale(digits("registry")));
    String revised =
        revised("fixture:vane", states -> states.putObject("default").put("facing", "south"));
    assertEquals(List.of("own"), stale(revised));
    Files.writeString(kit, version2.replace("1/2", "1/3"));
    assertEquals(List.of("own"), stale(digits("registry")));
    Files.writeString(kit, version2);
    Path copy = kit.resolveSibling("copy.aekit");
    Files.copy(kit, copy);
    Path design = site.resolve("bay/walls.ae");
    String source = Files.readString(design);
    Files.writeString(design, source.replace("kits/wall.aekit", "kits/copy.aekit"));
    assertEquals(List.of("own"), stale(digits("registry")));
  }

  @Test
  void aCaughtMissingSurfaceBecomesStaleWhenAdded() throws Exception {
    lay("kit-solve-record");
    accept("own", "fallback");
    assertEquals(List.of(), stale(digits("registry")));
    Path kit = site.resolve("bay/data/kits/wall.aekit");
    Files.writeString(kit, withSurface(Files.readString(kit)));
    assertEquals(List.of("own"), stale(digits("registry")));
  }

  @Test
  void aWholeSurfaceOfAVersionOneKitDependsOnItsBytes() throws Exception {
    lay("kit-solve-record");
    accept("south", "whole");
    assertEquals(List.of(), stale(digits("registry")));
    Path kit = site.resolve("bay/data/kits/wall.aekit");
    Files.writeString(kit, Files.readString(kit) + "\n");
    assertEquals(List.of("south"), stale(digits("registry")));
  }

  @Test
  void aSolveGoesStaleWithTheRegistryOfABlockItsKitTurned() throws Exception {
    lay("kit-solve-record");
    accept("own", "turns");
    accept("near", "beside");
    assertEquals(List.of(), stale(digits("registry")));

    // No kit of the site names this block, so no solve read it.
    String unrelated =
        revised("fixture:vane", states -> states.putObject("default").put("facing", "south"));
    assertEquals(List.of(), stale(unrelated));

    String turned =
        revised(
            "minecraft:oak_stairs",
            states -> ((ObjectNode) states.path("default")).put("waterlogged", "true"));
    assertEquals(List.of("near", "own"), stale(turned));
  }

  @Test
  void aSolveRecordsTheBlockOfARefusalItsSolverCaught() throws Exception {
    lay("kit-solve-unturnable");
    accept("vaned", "cells");
    assertEquals(List.of(), stale(digits("registry")));

    // The dump can now turn the block the kit refused to.
    String turnable =
        revised(
            "fixture:vane",
            states -> {
              var facing = ((ObjectNode) states.path("properties")).putArray("facing");
              for (String side : List.of("north", "east", "south", "west")) {
                facing.add(side);
              }
            });
    assertEquals(List.of("vaned"), stale(turnable));
  }

  @Test
  void noSolverStartsOverAKitWithAFinding() throws Exception {
    lay("kit-solve-broken");

    var run = CaseFiles.run(arguments("eastward", "cells"), site);

    assertNotEquals(0, run.status(), run::printed);
    assertEquals(
        Files.readAllLines(CASES.resolve("kit-solve-broken/findings.txt")).stream()
            .map(line -> line.replace(" data/", " bay/data/").replace(" walls.ae", " bay/walls.ae"))
            .toList(),
        refusedFindings(run),
        run::printed);
    assertFalse(Files.exists(site.resolve(".ae-world/jobs")), "no job was made");
  }

  @Test
  void noSolverStartsOverAKitWhoseStairsNoPackDescribes() throws Exception {
    lay("kit-solve-walls");
    // Without the pack of the stairs, nothing predicts the shape of the stairs the kits name.
    Path lock = site.resolve("world.lock");
    String pack = "\"fixture.follows\":\"" + PACK + "\",";
    Files.writeString(lock, Files.readString(lock).replace(pack, ""));

    var run = CaseFiles.run(arguments("eastward", "cells"), site);

    assertNotEquals(0, run.status(), run::printed);
    assertTrue(
        refusedFindings(run).stream()
            .anyMatch(finding -> finding.startsWith("AE2601 undescribed_state bay/data/kits/")),
        run::printed);
    assertTrue(run.printed().contains("minecraft:oak_stairs"), run::printed);
    assertFalse(Files.exists(site.resolve(".ae-world/jobs")), "no job was made");
  }

  /// A refused kit starts no solver. Check its text against its machine findings, including the
  /// original path, point, code and cause that the stored case lists.
  private List<String> refusedFindings(CaseFiles.Run run) throws IOException {
    var command = new java.util.ArrayList<>(arguments("eastward", "cells"));
    command.addFirst("--json");
    var machine = CaseFiles.run(command, site);
    assertEquals(run.status(), machine.status());
    String original = TerminalAssertions.originalFindings(machine.out());
    assertEquals(
        TerminalAssertions.expanded(original, machine.out(), CaseFiles.read(site)), run.out());
    return CaseFiles.printedFindings(original);
  }

  private static List<String> arguments(String element, String solver) throws IOException {
    return List.of(
        "solve",
        "--assembly",
        "bay",
        element,
        "--component",
        COMPONENT,
        "--solver",
        solver,
        "--snapshot",
        digits("snapshots"),
        "--registry",
        digits("registry"));
  }

  /// The digits of the one file the shared store holds of a kind.
  private static String digits(String store) throws IOException {
    try (Stream<Path> files = Files.list(STORED.resolve(store))) {
      String name = files.findFirst().orElseThrow().getFileName().toString();
      return name.substring(0, name.length() - ".json".length());
    }
  }

  private static String expected(String name, String file) throws IOException {
    return Files.readString(CASES.resolve(name).resolve(file));
  }

  /// The payload the solver `cells` gave for one element.
  private String solved(String element) throws Exception {
    Path job =
        site.resolve(".ae-world/jobs").resolve(done(element, "cells").path("job").asString());
    byte[] solution = Files.readAllBytes(job.resolve("solution"));
    return StandardCharsets.UTF_8.decode(Engine.solvedPayload(solution, "answer")).toString();
  }

  /// The result of a solve of one element that ran to its end.
  private JsonNode done(String element, String solver) throws Exception {
    var args = new ArrayList<>(List.of("--json"));
    args.addAll(arguments(element, solver));
    var run = CaseFiles.run(args, site);
    assertEquals(0, run.status(), run::printed);
    JsonNode result = JSON.readTree(run.out().lines().toList().getLast()).path("result");
    assertEquals("done", result.path("outcome").asString(), run::printed);
    return result;
  }

  /// Solves one element and puts the solved file in the design, as a review does.
  private void accept(String element, String solver) throws Exception {
    var offer = new StaleAcceptance.Offer(element, done(element, solver));
    StaleAcceptance.WorldReview.read(site, List.of(offer)).commit();
  }

  /// The elements a plan under a registry dump finds with a stale solved file, by name.
  private List<String> stale(String registry) throws Exception {
    var run =
        CaseFiles.run(
            List.of(
                "--json",
                "plan",
                "--assembly",
                "bay",
                "--snapshot",
                digits("snapshots"),
                "--registry",
                registry),
            site);
    JsonNode last = JSON.readTree(run.out().lines().toList().getLast());
    var names = new TreeSet<String>();
    for (JsonNode finding : last.path("findings")) {
      if (finding.path("cause").asString().equals("stale")) {
        names.add(SolveStaleConformanceTest.local(finding.path("name").asString()));
      }
    }
    return List.copyOf(names);
  }

  /// Stores the registry dump with the states of one block changed, and gives its digits.
  private String revised(String block, Consumer<ObjectNode> change) throws IOException {
    Path stored = site.resolve(".ae-world/registry");
    JsonNode dump = JSON.readTree(Files.readAllBytes(stored.resolve(digits("registry") + ".json")));
    change.accept((ObjectNode) dump.path("blocks").path(block).path("states"));
    var read =
        assertInstanceOf(
            ReadResult.Accepted.class, CanonicalJson.readValue(JSON.writeValueAsBytes(dump)));
    byte[] bytes = CanonicalJson.write(read.value());
    String digits = Fingerprint.of(bytes).digits();
    Files.write(stored.resolve(digits + ".json"), bytes);
    return digits;
  }

  /// The cells a plan of the site gives each element, written as the solver writes them.
  private Map<String, String> planned() throws Exception {
    var outcome =
        WorldSolverFixture.jobs(site)
            .engine()
            .plan(new DigestPrefix(digits("snapshots")), new DigestPrefix(digits("registry")));
    if (!(outcome instanceof Outcome.Done(var plan))) {
      throw new AssertionError(outcome);
    }
    var cells = new ArrayList<JsonNode>();
    try (var files = Files.list(site.resolve(plan.path()).resolve("cells"))) {
      for (Path file : files.sorted().toList()) {
        JSON.readTree(Files.readAllBytes(file)).forEach(cells::add);
      }
    }
    cells.sort(
        Comparator.comparingLong((JsonNode cell) -> cell.path("at").get(1).asLong())
            .thenComparingLong(cell -> cell.path("at").get(2).asLong())
            .thenComparingLong(cell -> cell.path("at").get(0).asLong()));
    var planned = new TreeMap<String, String>();
    for (JsonNode cell : cells) {
      planned.merge(
          SolveStaleConformanceTest.local(cell.path("owner").path("element").asString()),
          line(cell),
          String::concat);
    }
    return planned;
  }

  private static String line(JsonNode cell) {
    var at = cell.path("at");
    var properties = new TreeMap<String, String>();
    for (var property : cell.path("to").path("properties").properties()) {
      properties.put(property.getKey(), property.getValue().asString());
    }
    var line = new StringBuilder();
    line.append(at.get(0).asLong()).append(' ').append(at.get(1).asLong()).append(' ');
    line.append(at.get(2).asLong()).append(' ').append(cell.path("to").path("block").asString());
    properties.forEach((name, value) -> line.append(' ').append(name).append('=').append(value));
    return line.append('\n').toString();
  }

  /// Makes the site of a case: its files, the stored snapshot and registry of the lowering cases,
  /// and the component's jar with its lock.
  private void lay(String name) throws IOException {
    var store = site.resolve(".ae-world");
    var assembly = Files.createDirectories(site.resolve("bay"));
    Files.createDirectories(store);
    Files.writeString(
        store.resolve("format.json"), "{\"features\":[],\"format\":2,\"world\":\"yard\"}");
    Files.writeString(
        site.resolve("world.ae"),
        "world yard { language = 1 format = 2 uses = [\"" + COMPONENT + "\"] }");
    var header = expected(name, "site.ae");
    Files.writeString(
        assembly.resolve("assembly.ae"),
        "assembly bay {\n"
            + header.substring(header.indexOf("  dimension"), header.indexOf("  uses"))
            + "}\n");
    for (Path root : List.of(CASES.resolve(name), STORED)) {
      Path target = root.equals(STORED) ? store : assembly;
      try (Stream<Path> files = Files.walk(root)) {
        for (Path file : files.filter(Files::isRegularFile).toList()) {
          Path relative = root.relativize(file);
          if (relative.equals(Path.of("site.ae"))) continue;
          Path copy =
              relative.startsWith(".ae")
                  ? store.resolve(relative.subpath(1, relative.getNameCount()))
                  : target.resolve(relative);
          Files.createDirectories(Objects.requireNonNull(copy.getParent()));
          Files.copy(file, copy);
        }
      }
    }
    install();
  }

  private void install() throws IOException {
    byte[] authoring = FixtureZip.write(entries(AUTHORING));
    var descriptor =
        """
        {"id":"fixture.kitsolve","api":"0.5.30","entry":"fixture.kitsolve.engine.Entry",
         "requires":[],"exports":[],"authoring":{"api":"0.2.17",
         "entry":"fixture.kitsolve.authoring.Entry","exports":[]}}
        """;
    var entries = new ArrayList<>(entries(ENGINE));
    entries.add(
        new FixtureZip.Entry("META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)));
    entries.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(entries);
    Fingerprint print = Fingerprint.of(jar);
    Path components = Files.createDirectories(site.resolve(".ae-world/components"));
    Files.write(components.resolve(print.digits() + ".jar"), jar);
    // A case with a library names it here, since the component's digest is known only now.
    Path locked = site.resolve("bay/libraries.json");
    String libraries = Files.exists(locked) ? Files.readString(locked).strip() : "{}";
    Files.writeString(
        site.resolve("world.lock"),
        """
        {"components":{"fixture.follows":"%s","%s":"%s"},"libraries":%s}
        """
            .formatted(PACK, COMPONENT, print.text(), libraries));
  }

  private static List<FixtureZip.Entry> entries(List<String> classes) throws IOException {
    var entries = new ArrayList<FixtureZip.Entry>();
    for (String name : classes) {
      String path = "fixture/kitsolve/" + name + ".class";
      try (var input =
          Objects.requireNonNull(SolverKitConformanceTest.class.getResourceAsStream("/" + path))) {
        entries.add(new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes())));
      }
    }
    return entries;
  }
}

package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.store.StoredNames;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that a digest read changes no plan: over the component of the `digest-solved-file` fixture,
/// whose lowerer compares the digest of its element with a data file, a plan holds the same id each
/// time, lists the same data files, and has the id its design's bytes give, whatever the digest
/// says.
class DigestPlanTest {
  private static final int EXPECTED_JAR_COUNT = 1;
  private static final int ORIGIN = 0;
  private static final int MINIMUM_BUILD_Y = -8;
  private static final int MAXIMUM_BUILD_X = 47;
  private static final int MAXIMUM_BUILD_Y = 15;
  private static final int MAXIMUM_BUILD_Z = 15;
  private static final int ALPHA_MIN_X = 8;
  private static final int ALPHA_MAX_X = 9;
  private static final int UNIT = 1;
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path BASE = FIXTURES.resolve("lowering/base/site");
  private static final Path COMPONENT = FIXTURES.resolve("components/digest-solved-file");
  // The digest of a route whose members that are no data file are `width = 4`.
  private static final String WIDTH_FOUR =
      "fe7518db2721c740deca06e73f2d3b4073ce259b09672ba55280f19d438905bd";
  private static final String DESIGN = "route r {\n  width = 4\n  solved = \"r.bin\"\n}\n";

  @TempDir Path site;

  private void write(String path, String content) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
  }

  private void copy(Path from, Path to) throws IOException {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        Path target = to.resolve(from.relativize(file).toString());
        Files.createDirectories(target.getParent());
        Files.write(target, Files.readAllBytes(file));
      }
    }
  }

  // The stored world of the lowering fixtures' base site, the component of the case and a route
  // whose file holds the digest of its members.
  private void lay(String design) throws IOException {
    copy(BASE.resolve(".ae/snapshots"), site.resolve(".ae/snapshots"));
    copy(BASE.resolve(".ae/registry"), site.resolve(".ae/registry"));
    copy(COMPONENT.resolve(".ae/components"), site.resolve(".ae/components"));
    Files.copy(COMPONENT.resolve("ae.lock"), site.resolve("ae.lock"));
    write(
        "site.ae",
        """
        site yard {
          language = 1
          dimension = "minecraft:overworld"
          bounds = {
            min = [0, -8, 0]
            max = [47, 15, 15]
          }
          uses = ["fixture.solved"]
        }
        """);
    write("route.ae", design);
    Files.createDirectories(site.resolve("data"));
    Files.write(site.resolve("data/r.bin"), HexFormat.of().parseHex(WIDTH_FOUR));
  }

  private DigestPrefix stored(String directory) throws IOException {
    return StoredNames.selector(site.resolve(directory));
  }

  private Outcome<Planned> plan() throws Exception {
    return new Planner(site, BUILD).plan(stored(".ae/snapshots"), stored(".ae/registry"));
  }

  private String planned() throws Exception {
    Outcome<Planned> outcome = plan();
    return ((Planned) assertInstanceOf(Outcome.Done.class, outcome, outcome.toString()).value())
        .planId();
  }

  private PlanReading.Accepted accepted(String planId) throws Exception {
    return switch (PlanReader.read(site, planId)) {
      case org.assemblyengine.engine.reader.Reading.Accepted(var value) -> value;
      case org.assemblyengine.engine.reader.Reading.Refused(var refusal) ->
          throw new AssertionError(refusal);
    };
  }

  @Test
  void editorCapturesDataAndDigestsForBothSourceAndWorldCompiles() throws Exception {
    lay(
        DESIGN
            + """
            protection zeta { box = { min = [0, 0, 0] max = [1, 1, 1] } }
            protection alpha { box = { min = [8, 0, 0] max = [9, 1, 1] } }
            """);
    var engine = new Engine(site);
    var source = engine.compileForEditor(EditorInputs.NONE, Map.of()).bound().orElseThrow();
    var withWorld =
        engine
            .compileForEditor(
                new EditorInputs(
                    Optional.of(stored(".ae/snapshots")), Optional.of(stored(".ae/registry"))),
                Map.of())
            .bound()
            .orElseThrow();
    var jars = source.registeredLoad().orElseThrow().jars().orElseThrow();
    assertEquals(EXPECTED_JAR_COUNT, jars.size());
    var jar = jars.entrySet().iterator().next();
    byte[] originalJar = Files.readAllBytes(site.resolve(jar.getKey()));
    Files.write(site.resolve(jar.getKey()), new byte[] {7, 8, 9});
    var registry =
        assertInstanceOf(
            EditorResult.RegistrySelection.Selected.class,
            withWorld
                .authoring()
                .orElseThrow()
                .constraints()
                .orElseThrow()
                .registry()
                .orElseThrow());
    byte[] originalRegistry = Files.readAllBytes(site.resolve(registry.path()));
    Files.write(site.resolve(registry.path()), new byte[] {1, 2, 3});
    Files.write(site.resolve("data/r.bin"), new byte[] {4, 5, 6});

    for (var bound : List.of(source, withWorld)) {
      assertArrayEquals(
          originalJar,
          bound.registeredLoad().orElseThrow().jars().orElseThrow().get(jar.getKey()).bytes());
      var captured = bound.authoring().orElseThrow();
      assertArrayEquals(
          HexFormat.of().parseHex(WIDTH_FOUR), captured.data().get("data/r.bin").bytes());
      assertEquals("data/r.bin", captured.files().get("r").get("solved"));
      assertArrayEquals(HexFormat.of().parseHex(WIDTH_FOUR), captured.own().get("r").bytes());
      assertEquals(32, captured.named().get("r").bytes().length);
      var constraints = captured.constraints().orElseThrow();
      assertEquals(
          new EditorResult.Box(
              ORIGIN, MINIMUM_BUILD_Y, ORIGIN, MAXIMUM_BUILD_X, MAXIMUM_BUILD_Y, MAXIMUM_BUILD_Z),
          constraints.bounds());
      assertEquals(
          new EditorResult.Box(ALPHA_MIN_X, ORIGIN, ORIGIN, ALPHA_MAX_X, UNIT, UNIT),
          constraints.protections().get("alpha"));
      assertEquals(
          new EditorResult.Box(ORIGIN, ORIGIN, ORIGIN, UNIT, UNIT, UNIT),
          constraints.protections().get("zeta"));
    }
    assertArrayEquals(
        source.authoring().orElseThrow().named().get("r").bytes(),
        withWorld.authoring().orElseThrow().named().get("r").bytes());
    assertInstanceOf(
        EditorResult.WorldSelection.Absent.class,
        source.authoring().orElseThrow().constraints().orElseThrow().world().orElseThrow());
    assertInstanceOf(
        EditorResult.RegistrySelection.Absent.class,
        source.authoring().orElseThrow().constraints().orElseThrow().registry().orElseThrow());
    assertArrayEquals(originalRegistry, registry.bytes().bytes());
    var selected =
        assertInstanceOf(
            EditorResult.WorldSelection.Selected.class,
            withWorld.authoring().orElseThrow().constraints().orElseThrow().world().orElseThrow());
    assertArrayEquals(
        Files.readAllBytes(site.resolve(selected.path())),
        selected.files().get(selected.path()).bytes());
  }

  @Test
  void aPlanOfAnElementThatReadsItsDigestHasTheSameIdEachTimeAndTheManifestOfAnyOtherPlan()
      throws Exception {
    lay(DESIGN);

    String first = planned();
    String second = planned();

    assertEquals(first, second);
    // The digest adds no file to the manifest: the one file a member names is the one it lists.
    assertEquals(List.of("data/r.bin"), accepted(first).dataFiles());
    assertFalse(
        Files.readString(site.resolve(".ae/plans/" + first + "/manifest.json")).contains("digest"));
  }

  @Test
  void aCommentChangesThePlanIdAndNoDigestSoTheElementStillLowers() throws Exception {
    lay(DESIGN);
    String first = planned();

    write("route.ae", "# solved on the first of the month\n" + DESIGN);
    String commented = planned();

    // The model hash covers the comment and so the plan id; the digest covers neither.
    assertNotEquals(first, commented);
  }

  @Test
  void aChangedMemberRefusesTheElementWithTheReasonOfItsLowerer() throws Exception {
    lay(DESIGN.replace("width = 4", "width = 5"));

    Outcome<Planned> outcome = plan();

    Planned planned =
        (Planned) assertInstanceOf(Outcome.Done.class, outcome, outcome.toString()).value();
    assertEquals(1, planned.findings().size());
    var finding = assertInstanceOf(Finding.Named.class, planned.findings().getFirst());
    assertEquals("AE3003", finding.code().text());
    assertEquals("refused", finding.cause().text());
    assertEquals("r", finding.name());
    assertEquals("the file was solved for other members", finding.reason());
  }
}

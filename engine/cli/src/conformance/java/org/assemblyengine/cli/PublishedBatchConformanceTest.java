package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.HashCounts;
import org.assemblyengine.engine.solve.ReplayCounts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Exercise the actual registration, child solver, proposed prefix and guarded acceptance.
class PublishedBatchConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  @TempDir Path site;

  @BeforeEach
  void install() throws IOException {
    var store = PendingSolveSite.installWorld(site, "\"test.spark\"");
    Files.writeString(
        store.resolve("format.json"),
        "{\"features\":[\"published_values\"],\"format\":2,\"world\":\"town\"}");
    var jar = sparkJar();
    var key = Fingerprint.of(jar);
    Files.write(
        Files.createDirectories(store.resolve("components")).resolve(key.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{\"test.spark\":\"" + key.text() + "\"},\"libraries\":{}}");
  }

  private static byte[] sparkJar() throws IOException {
    String descriptor =
        "{\"id\":\"test.spark\",\"api\":\"0.5.35\",\"requires\":[],\"exports\":[],"
            + "\"entry\":\"fixture.published.engine.Entry\",\"authoring\":{\"api\":\"0.2.22\","
            + "\"entry\":\"fixture.published.authoring.Entry\",\"exports\":[]}}";
    var authoring =
        FixtureZip.write(
            List.of(PendingSolveSite.classEntry("fixture/published/authoring/Entry.class")));
    return FixtureZip.write(
        List.of(
            PendingSolveSite.classEntry("fixture/published/engine/Entry.class"),
            new FixtureZip.Entry(
                "component.json",
                new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))),
            new FixtureZip.Entry(
                "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring))));
  }

  @Test
  void addingAComponentCannotEnablePublications(@TempDir Path world) throws IOException {
    Path format = PendingSolveSite.installWorld(world, "\"test.spark\"").resolve("format.json");
    String ordinary = Files.readString(format);
    Path lock = world.resolve("world.lock");
    Files.writeString(lock, "{\"components\":{},\"libraries\":{}}");
    var jar = sparkJar();
    Files.write(world.resolve("spark.jar"), jar);

    var add = List.of("component", "add", "--file", "spark.jar");
    var result = CaseFiles.run(add, world);
    assertEquals(0, result.status(), result.printed());
    String installed = Files.readString(lock);
    assertEquals(
        Fingerprint.of(jar).text(),
        JSON.readTree(installed).path("components").path("test.spark").asString());
    assertEquals(ordinary, Files.readString(format));
    var before = CaseFiles.read(world);
    for (var option : List.of(List.of("--preview"), List.of("--confirm", "0".repeat(64)))) {
      var command = new ArrayList<>(List.of("--json"));
      command.addAll(add);
      command.add("--replace");
      command.addAll(option);
      var refusal = CaseFiles.run(command, world);
      assertEquals(2, refusal.status(), refusal.printed());
      assertTrue(refusal.printed().contains("unknown_option"), refusal::printed);
      CaseFiles.assertSameFiles(before, CaseFiles.read(world));
    }

    Files.writeString(world.resolve("bay/units.ae"), "unit a { revision = 1 }\n");
    var inputs = StaleRun.inputs(world);
    var plan =
        CaseFiles.run(
            List.of(
                "--json",
                "plan",
                "--assembly",
                "bay",
                "--snapshot",
                inputs.snapshot().orElseThrow().digits(),
                "--registry",
                inputs.registry().orElseThrow().digits()),
            world);
    assertEquals(1, plan.status(), plan.printed());
    assertTrue(plan.printed().contains("invalid_value_declaration"), plan::printed);
    var solve = solveRun(world, "a");
    assertEquals(1, solve.status(), solve.printed());
    assertTrue(solve.printed().contains("invalid_value_declaration"), solve::printed);
    assertEquals(ordinary, Files.readString(format));
    assertEquals(installed, Files.readString(lock));
  }

  @Test
  void refusesDirectoryAtAnAbsentDestinationAfterReplay() throws Exception {
    var offers = readerBatch();
    var jobs = JobPaths.world(WorldLayout.open(site));
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                ScopedValue.where(
                        SolveAcceptance.BEFORE_FINAL_CHECK,
                        () -> {
                          try {
                            Files.createDirectory(site.resolve("bay/data/solved/b.result"));
                          } catch (IOException error) {
                            throw new UncheckedIOException(error);
                          }
                        })
                    .call(() -> SolveAcceptance.check(jobs, StaleRun.inputs(site), offers)));
    assertTrue(failure.getMessage().contains("changed solved destination"), failure::getMessage);
  }

  @Test
  void verifiesEachSuccessiveWriteToTheSameStoreFile() throws Exception {
    Files.writeString(
        site.resolve("bay/units.ae"),
        """
        unit a { revision = 11 }
        unit b { revision = 12 sources = [a] }
        """);
    var offers = review("a", "b");
    var jobs = JobPaths.world(WorldLayout.open(site));
    var hashes = new ArrayList<byte[]>();
    HashCounts.observe(
        hashes::add, () -> SolveAcceptance.check(jobs, StaleRun.inputs(site), offers));
    for (byte revision : new byte[] {11, 12}) {
      assertEquals(
          1, hashes.stream().filter(bytes -> Arrays.equals(bytes, new byte[] {revision})).count());
    }
    var first = jobs.directory(SolveGuard.id(offers.offers().getFirst()));
    Files.write(first.resolve(CompanionDirectory.NAME).resolve("shared"), new byte[] {12});
    assertThrows(
        IllegalArgumentException.class,
        () -> SolveAcceptance.check(jobs, StaleRun.inputs(site), offers));
  }

  @Test
  void refusesChangedFirstBlockAnswersAfterReplay() throws Exception {
    var built = BuilderSite.installWorld(site.resolveSibling(site.getFileName() + "-built"));
    built.design("lamps first { box = { min = [3, 64, 0] max = [3, 64, 0] } }");
    built.build(built.snapshot(List.of()));
    var snapshot = StaleRun.inputs(site).snapshot().orElseThrow().digits();
    Files.delete(site.resolve(".ae-world/snapshots/" + snapshot + ".json"));
    new BuilderSite(site)
        .snapshot(
            List.of(
                new BuilderSite.Placed(
                    3, 64, 0, "minecraft:oak_log", java.util.Map.of("axis", "y"))));
    Files.writeString(site.resolve("bay/units.ae"), "unit first { revision = 13 }\n");
    var offers = review("first");
    var jobs = JobPaths.world(WorldLayout.open(site));
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                ScopedValue.where(
                        SolveAcceptance.BEFORE_FINAL_CHECK,
                        () -> {
                          try {
                            SolveGuardConformanceTest.restoreOwnership(built.root(), site);
                          } catch (IOException error) {
                            throw new UncheckedIOException(error);
                          }
                        })
                    .call(() -> SolveAcceptance.check(jobs, StaleRun.inputs(site), offers)));
    assertTrue(failure.getMessage().contains("changed"), failure::getMessage);
  }

  @Test
  void verifiesTheLiveRegistryOncePerOfferAndAcceptanceEvenWithCachedHashes() throws Exception {
    var library = installLibrary();
    Files.writeString(site.resolve("bay/units.ae"), "unit a { revision = 1 }\n");
    var checks = new AtomicInteger();
    var observed = ScopedValue.where(SolveAcceptance.COMPONENT_CHECK, checks::incrementAndGet);
    var offers = observed.call(() -> review("a"));
    assertEquals(1, checks.get());

    var jobs = JobPaths.world(WorldLayout.open(site));
    var hashes = new ArrayList<byte[]>();
    observed.call(() ->
        HashCounts.observe(
            hashes::add, () -> SolveAcceptance.check(jobs, StaleRun.inputs(site), offers)));
    assertEquals(2, checks.get());
    assertEquals(1, hashes.stream().filter(bytes -> Arrays.equals(bytes, library)).count());
  }

  @Test
  void hashesEachInputAndAnswersEachMatchingQuestionOncePerAcceptance() throws Exception {
    var library = installLibrary();
    var store = Files.createDirectories(site.resolve("bay/data/stores/test.spark"));
    var committed = new byte[] {33, 44, 55};
    Files.write(store.resolve("shared"), committed);
    var offers = readerBatch(8);
    var producer = Files.readAllBytes(site.resolve("bay/data/solved/a.result"));
    var publication = Engine.solvedValues(producer).orElseThrow().publications().getFirst();
    var projection = CanonicalJson.write(publication.projection());
    var design = Files.readAllBytes(site.resolve("bay/units.ae"));
    var jobs = JobPaths.world(WorldLayout.open(site));
    var staged =
        SolveEvidence.artifact(
            jobs, SolveGuard.id(offers.offers().getFirst()), List.of("solution"));
    var observations = Engine.solvedValues(staged).orElseThrow().observations();
    assertEquals(3, observations.size());
    for (int attempt = 0; attempt < 2; attempt++) {
      var questions = new ArrayList<JsonArray>();
      var hashes = new ArrayList<byte[]>();
      var streamed = new ArrayList<Fingerprint>();
      var sorts = new AtomicInteger();
      var approved =
          HashCounts.observe(
              hashes::add,
              streamed::add,
              () ->
                  ReplayCounts.observe(
                      questions::add,
                      sorts::incrementAndGet,
                      () -> SolveAcceptance.check(jobs, StaleRun.inputs(site), offers)));
      assertEquals(SolveGuard.claimed(offers.offers().getFirst()), approved);
      assertEquals(observations.keySet(), java.util.Set.copyOf(questions));
      assertEquals(4, questions.size());
      assertEquals(
          2,
          questions.stream()
              .filter(q -> q.elements().getFirst().equals(new JsonString("members")))
              .count());
      assertEquals(1, sorts.get());
      assertTrue(streamed.isEmpty());
      for (var input :
          List.of(
              producer,
              projection,
              design,
              staged,
              committed,
              library,
              Files.readAllBytes(site.resolve("world.lock")))) {
        assertEquals(1, hashes.stream().filter(bytes -> Arrays.equals(bytes, input)).count());
      }
    }
  }

  /// Install a locked library with a separate file whose bytes are independent of its descriptor.
  private byte[] installLibrary() throws IOException {
    byte[] descriptor = "{\"uses\":[]}".getBytes(StandardCharsets.UTF_8);
    byte[] data = {61, 62, 63};
    var manifest =
        new JsonArray(
            List.of(
                new JsonArray(
                    List.of(
                        new JsonString("library.json"),
                        new JsonString(Fingerprint.of(descriptor).text()))),
                new JsonArray(
                    List.of(
                        new JsonString("notes.txt"),
                        new JsonString(Fingerprint.of(data).text())))));
    var key = Fingerprint.of(manifest);
    var directory =
        Files.createDirectories(site.resolve(".ae-world/libraries").resolve(key.digits()));
    Files.write(directory.resolve("library.json"), descriptor);
    Files.write(directory.resolve("notes.txt"), data);
    var lock = site.resolve("world.lock");
    Files.writeString(
        lock,
        Files.readString(lock)
            .replace("\"libraries\":{}", "\"libraries\":{\"test.data\":\"" + key.text() + "\"}"));
    return data;
  }

  @Test
  void refusesAChangedProducerAfterReplayEvenWithTheSamePublication() throws Exception {
    var offers = readerBatch();
    var jobs = JobPaths.world(WorldLayout.open(site));
    var source = site.resolve("bay/data/solved/a.result");
    var changed = Files.readAllBytes(source);
    var original = Engine.solvedValues(changed).orElseThrow();
    changed[changed.length - 1] = 2;
    assertEquals(original.encode(), Engine.solvedValues(changed).orElseThrow().encode());
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                ScopedValue.where(
                        SolveAcceptance.BEFORE_FINAL_CHECK,
                        () -> {
                          try {
                            Files.write(source, changed);
                          } catch (IOException error) {
                            throw new UncheckedIOException(error);
                          }
                        })
                    .call(() -> SolveAcceptance.check(jobs, StaleRun.inputs(site), offers)));
    assertTrue(failure.getMessage().contains("changed inputs during acceptance"));
    assertTrue(Files.notExists(site.resolve("bay/data/solved/b.result")));
  }

  /// The reader is checked at its own prefix, again after the next job and in the final graph.
  private SolveReviewRequest readerBatch() throws Exception {
    return readerBatch(1);
  }

  /// Two readers share the same candidate group and have different exclusions.
  private SolveReviewRequest readerBatch(int revision) throws Exception {
    var design = site.resolve("bay/units.ae");
    Files.writeString(design, "unit a { revision = 1 }\n");
    accept("a");
    Files.writeString(
        design,
        """
        unit a { revision = 1 }
        unit b { revision = %d sources = [a] }
        unit c { revision = %d }
        """
            .formatted(revision, revision));
    return review("b", "c");
  }

  /// Read the actual guarded request for the ordered batch.
  private SolveReviewRequest review(String... expected) throws Exception {
    var request = JSON.createObjectNode();
    request.putObject("open");
    var results = request.putArray("offers");
    batch(expected).forEach(offer -> results.add(offer.result()));
    return SolveReviewRequest.read(
        new Engine(WorldLayout.open(site)),
        new ByteArrayInputStream(request.toString().getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void failedProducerCannotReviveTheCommittedAnswerOrLeaveAPartialReview() throws Exception {
    var design = site.resolve("bay/units.ae");
    Files.writeString(design, "unit a { revision = 1 }\n");
    accept("a");
    var source = site.resolve("bay/data/solved/a.result");
    var saved = Files.readAllBytes(source);
    Files.writeString(
        design,
        """
        unit a { revision = 10 }
        unit b { revision = 1 sources = [a] }
        """);
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(ExitCode.REFUSED, run.exit(), run.out());
    var terminal = JSON.readTree(run.out().lines().toList().getLast());
    assertEquals("refused", terminal.path("event").asString(), terminal::toString);
    assertTrue(terminal.path("review").isEmpty());
    assertArrayEquals(saved, Files.readAllBytes(source));
    assertTrue(Files.notExists(site.resolve("bay/data/solved/b.result")));
  }

  @Test
  void retriesAfterBothSourcesAndKeepsAnEqualReader() throws Exception {
    var design = site.resolve("bay/units.ae");
    String first =
        """
        unit a { revision = 1 sources = [y, z] }
        unit y { revision = 1 }
        unit z { revision = 1 }
        """;
    Files.writeString(design, first);
    accept("y", "z", "a");
    var reader = site.resolve("bay/data/solved/a.result");
    var before = Files.readAllBytes(reader);
    assertEquals(2, Engine.solvedValues(before).orElseThrow().sources().size());
    Files.writeString(
        design,
        first.replace("unit y { revision = 1", "unit y { revision = 2")
            + "unit b { revision = 1 sources = [a] }\n");
    accept("y", "b");
    assertArrayEquals(before, Files.readAllBytes(reader));
    assertTrue(
        Engine.solvedValues(Files.readAllBytes(site.resolve("bay/data/solved/b.result")))
            .isPresent());
  }

  @Test
  void anotherSessionsOfferLeavesTheCommittedValueInForce() throws Exception {
    Files.writeString(
        site.resolve("bay/units.ae"),
        "unit a { revision = 7 }\nunit b { revision = 1 sources = [a] }\n");
    accept("a", "b");
    var replacement = single("a");
    var reader = single("b");
    var original = StaleAcceptance.WorldReview.read(site, List.of(reader));
    original.commit();
    assertTrue(
        Engine.solvedValues(Files.readAllBytes(site.resolve("bay/data/solved/b.result")))
            .isPresent());
    var waitingReader = single("b");
    var prior =
        Engine.solvedValues(Files.readAllBytes(site.resolve("bay/data/solved/a.result")))
            .orElseThrow()
            .publications()
            .getFirst()
            .fingerprint();
    StaleAcceptance.WorldReview.read(site, List.of(replacement)).commit();
    var changed =
        Engine.solvedValues(Files.readAllBytes(site.resolve("bay/data/solved/a.result")))
            .orElseThrow()
            .publications()
            .getFirst()
            .fingerprint();
    assertTrue(!prior.equals(changed));
    var refused =
        SolveGuardConformanceTest.check(
            site, List.of(waitingReader.result()), JSON.createObjectNode(), false);
    assertEquals("refused", refused.path("event").asString());
  }

  @Test
  void namesTheEditedElementAndItsInvalidatedSource() throws Exception {
    Files.writeString(
        site.resolve("bay/units.ae"),
        "unit a { revision = 8 }\nunit b { revision = 9 sources = [a] }\n");
    StaleAcceptance.WorldReview.read(site, List.of(single("a"))).commit();
    var reply = solve("b");
    assertTrue(reply.toString().contains("bay.c"), reply::toString);
    assertTrue(reply.toString().contains("bay.a"), reply::toString);
    assertTrue(reply.toString().contains("not supported yet"), reply::toString);
  }

  /// Each invocation has its own worker and review against the committed world.
  private StaleAcceptance.Offer single(String element) throws IOException {
    var terminal = solve(element);
    assertEquals("finished", terminal.path("event").asString(), terminal::toString);
    return new StaleAcceptance.Offer(element, terminal.path("result"));
  }

  /// Select the same stored inputs as the local batch fixture.
  private JsonNode solve(String element) throws IOException {
    return JSON.readTree(solveRun(site, element).out().lines().toList().getLast());
  }

  private static CaseFiles.Run solveRun(Path world, String element) throws IOException {
    var inputs = StaleRun.inputs(world);
    return CaseFiles.run(
        List.of(
            "--json",
            "solve",
            element,
            "--component",
            "test.spark",
            "--solver",
            "set",
            "--assembly",
            "bay",
            "--snapshot",
            inputs.snapshot().orElseThrow().digits(),
            "--registry",
            inputs.registry().orElseThrow().digits()),
        world);
  }

  @Test
  void detectsAMixedCycleBeforeOfferingAnyFile() throws Exception {
    Files.writeString(
        site.resolve("bay/units.ae"),
        "unit a { revision = 1 sources = [b] }\nunit b { revision = 1 input = a }\n");
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(ExitCode.REFUSED, run.exit(), run.out());
    assertTrue(run.out().contains("bay.a, bay.b"), run.out());
    assertTrue(Files.notExists(site.resolve("bay/data/solved/a.result")));
  }

  /// Validate the complete guarded result before applying its staged files in the fixture.
  private void accept(String... expected) throws Exception {
    StaleAcceptance.WorldReview.read(site, batch(expected)).commit();
  }

  /// Take the complete ordered offers before the host starts acceptance.
  private List<StaleAcceptance.Offer> batch(String... expected) throws Exception {
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(ExitCode.FINISHED, run.exit(), run.out() + run.err());
    JsonNode terminal = JSON.readTree(run.out().lines().toList().getLast());
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (var result : terminal.path("review")) {
      var uri = result.path("edit").path("documentChanges").get(0).path("newUri").asString();
      var file = Path.of(URI.create(uri)).getFileName().toString();
      offers.add(new StaleAcceptance.Offer(file.substring(0, file.indexOf('.')), result));
    }
    assertEquals(List.of(expected), offers.stream().map(StaleAcceptance.Offer::element).toList());
    return offers;
  }
}

package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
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
    String descriptor =
        "{\"id\":\"test.spark\",\"api\":\"0.5.28\",\"requires\":[],\"exports\":[],"
            + "\"entry\":\"fixture.published.engine.Entry\",\"authoring\":{\"api\":\"0.2.19\","
            + "\"entry\":\"fixture.published.authoring.Entry\",\"exports\":[]}}";
    var authoring =
        FixtureZip.write(
            List.of(PendingSolveSite.classEntry("fixture/published/authoring/Entry.class")));
    var jar =
        FixtureZip.write(
            List.of(
                PendingSolveSite.classEntry("fixture/published/engine/Entry.class"),
                new FixtureZip.Entry(
                    "component.json",
                    new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))),
                new FixtureZip.Entry(
                    "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring))));
    var key = Fingerprint.of(jar);
    Files.write(
        Files.createDirectories(store.resolve("components")).resolve(key.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{\"test.spark\":\"" + key.text() + "\"},\"libraries\":{}}");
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
    var inputs = StaleRun.inputs(site);
    var run =
        CaseFiles.run(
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
            site);
    return JSON.readTree(run.out().lines().toList().getLast());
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
    StaleAcceptance.WorldReview.read(site, offers).commit();
  }
}

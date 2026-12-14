package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.canonical.json.Fingerprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Exercises saved earthworks through the stale solve command and its worker on a stored snapshot.
class NearbyAreaSolveConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String COMPONENT = "fixture.nearbyareas";
  @TempDir Path site;

  @Test
  void distantMotionStaysCurrentButSingleCellContactStopsAtTheSecondArea() throws Exception {
    install();
    peer(8);
    accept(solve(ExitCode.FINISHED), List.of("cut", "peer"));
    Path answer = site.resolve("data/solved/cut.answer");
    byte[] retained = Files.readAllBytes(answer);

    peer(7);
    accept(solve(ExitCode.FINISHED), List.of("peer"));
    assertArrayEquals(retained, Files.readAllBytes(answer));

    peer(5);
    var contact = solve(ExitCode.REFUSED);
    assertEquals(List.of("cut"), jobs(contact));
    var result = contact.getLast().path("result");
    assertEquals("stopped", result.path("outcome").asString());
    var stops = result.path("report").path("stops");
    assertEquals(1, stops.size());
    assertEquals(
        JSON.readTree(
            """
            {"reason":"Area 2 overlaps an area in peer. Details: Work area overlaps peer.areas[0].box.",
             "box":{"min":[5,65,1],"max":[5,65,1]},
             "subject":{"element":"cut","member":"areas","row":1,"field":"box"}}
            """),
        stops.get(0));
    assertArrayEquals(retained, Files.readAllBytes(answer));
  }

  private void install() throws IOException {
    byte[] authoring = FixtureZip.write(List.of(entry("authoring")));
    var descriptor =
        """
        {"id":"fixture.nearbyareas","api":"0.5.15","entry":"fixture.nearbyareas.engine.Entry",
         "requires":[],"exports":[],"authoring":{"api":"0.2.3",
         "entry":"fixture.nearbyareas.authoring.Entry","exports":[]}}
        """;
    byte[] jar =
        FixtureZip.write(
            List.of(
                entry("engine"),
                new FixtureZip.Entry(
                    "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)),
                new FixtureZip.Entry(
                    "component.json",
                    new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8)))));
    Fingerprint print = Fingerprint.of(jar);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(print.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        """
        {"components":{"%s":"%s"},"libraries":{}}
        """
            .formatted(COMPONENT, print.text()));
    PendingSolveSite.installStored(site);
    Files.writeString(
        site.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 64, 0] max = [15, 79, 15] }
          uses = ["fixture.nearbyareas"]
        }
        """);
    Files.writeString(
        site.resolve("cut.ae"),
        """
        earthwork cut {
          areas = [
            { box = { min = [0, 64, 0] max = [1, 65, 1] } },
            { box = { min = [4, 64, 0] max = [5, 65, 1] } }
          ]
        }
        """);
  }

  private static FixtureZip.Entry entry(String part) throws IOException {
    String path = "fixture/nearbyareas/" + part + "/Entry.class";
    try (var input =
        Objects.requireNonNull(
            NearbyAreaSolveConformanceTest.class.getResourceAsStream("/" + path))) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }

  private void peer(int x) throws IOException {
    Files.writeString(
        site.resolve("peer.ae"),
        """
        earthwork peer { areas = [{ box = { min = [%d, 65, 1] max = [%d, 66, 2] } }] }
        """
            .formatted(x, x + 1));
  }

  private List<JsonNode> solve(ExitCode expected) throws Exception {
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals("", run.err());
    assertEquals(expected, run.exit(), run.out());
    return run.out().lines().map(JSON::readTree).toList();
  }

  private static List<String> jobs(List<JsonNode> events) {
    return events.stream()
        .filter(event -> event.path("event").asString().equals("job"))
        .map(event -> event.path("element").asString())
        .toList();
  }

  private void accept(List<JsonNode> events, List<String> elements) throws IOException {
    assertEquals(elements, jobs(events));
    var review = events.getLast().path("review");
    assertEquals(elements.size(), review.size());
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (int index = 0; index < review.size(); index++) {
      offers.add(new StaleAcceptance.Offer(elements.get(index), review.get(index)));
    }
    assertTrue(StaleAcceptance.refusal(site, offers).isEmpty());
    StaleAcceptance.commit(offers);
  }
}

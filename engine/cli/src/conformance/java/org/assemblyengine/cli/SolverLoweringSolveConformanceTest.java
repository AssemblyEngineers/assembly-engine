package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Lowers a keyed sweep on a curved path from a solver in the worker, then plans the same element
/// and compares what the solver was told with the plan's cell files (`R-FORMS-1`, `R-FORMS-3`).
class SolverLoweringSolveConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String COMPONENT = "fixture.loweredsweep";
  private static final List<String> AUTHORING = List.of("authoring/Entry");
  private static final List<String> ENGINE = List.of("engine/Entry", "engine/Post", "shared/Arch");

  @TempDir Path site;

  @Test
  void theSolverSeesTheCellsAndSlotPointsOfThePlan() throws Exception {
    install();
    List<String> told = solved();
    var plan = plan();

    assertEquals(plan.arch(), kept(told, "cell"));
    assertEquals(plan.posts(), kept(told, "point"));

    // The sweep has to vary, turn a brace and turn its slot, or the comparison proves little.
    assertTrue(
        kept(told, "cell").stream().map(line -> line.split(" ", -1)[2]).distinct().count() > 4);
    assertTrue(facings(told, "cell").size() > 1, "the braces face more than one way");
    assertTrue(facings(told, "point").size() > 1, "the slot faces more than one way");
  }

  /// The lines the solver saved, sorted since a plan's cell files have an order of their own.
  private List<String> solved() throws Exception {
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals("", run.err());
    assertEquals(ExitCode.FINISHED, run.exit(), run.out());
    List<JsonNode> events = run.out().lines().map(JSON::readTree).toList();
    var review = events.getLast().path("review");
    assertEquals(1, review.size(), run.out());
    var offers = List.of(new StaleAcceptance.Offer("arch", review.get(0)));
    assertTrue(StaleAcceptance.refusal(site, offers).isEmpty());
    StaleAcceptance.commit(offers);

    byte[] answer = Files.readAllBytes(site.resolve("data/solved/arch.answer"));
    return StandardCharsets.UTF_8
        .decode(Engine.solvedPayload(answer, "answer"))
        .toString()
        .lines()
        .toList();
  }

  /// The cells of the arch in a plan, and the points its posts were stamped at.
  private record Planned(List<String> arch, List<String> posts) {}

  /// Plans the arch alone for its cells, since a post may take a cell from it, and with the post
  /// for the slot's points.
  private Planned plan() throws Exception {
    var arch =
        planned("arch").stream()
            .map(cell -> "cell " + at(cell) + " " + state(cell.path("to")))
            .sorted()
            .toList();
    Files.writeString(site.resolve("post.ae"), "post posts { on = arch slot = rail }\n");
    var posts =
        planned("posts").stream()
            .map(cell ->
                "point "
                    + at(cell)
                    + " "
                    + cell.path("to").path("properties").path("facing").asString())
            .sorted()
            .toList();
    return new Planned(arch, posts);
  }

  private List<JsonNode> planned(String element) throws Exception {
    var inputs = StaleRun.inputs(site);
    var outcome =
        new Engine(site).plan(inputs.snapshot().orElseThrow(), inputs.registry().orElseThrow());
    if (!(outcome instanceof Outcome.Done(var plan))) throw new AssertionError(outcome);
    var cells = new ArrayList<JsonNode>();
    try (var files = Files.list(site.resolve(plan.path()).resolve("cells"))) {
      for (Path file : files.sorted().toList()) {
        for (JsonNode cell : JSON.readTree(Files.readAllBytes(file))) {
          if (cell.path("owner").path("element").asString().equals(element)) cells.add(cell);
        }
      }
    }
    assertFalse(cells.isEmpty(), "the plan has cells of " + element);
    return cells;
  }

  private static String at(JsonNode cell) {
    var at = cell.path("at");
    return at.get(0).asLong() + " " + at.get(1).asLong() + " " + at.get(2).asLong();
  }

  private static String state(JsonNode state) {
    var properties = new TreeMap<String, String>();
    for (Map.Entry<String, JsonNode> property : state.path("properties").properties()) {
      properties.put(property.getKey(), property.getValue().asString());
    }
    var text = new StringBuilder(state.path("block").asString());
    properties.forEach((name, value) -> text.append(' ').append(name).append('=').append(value));
    return text.toString();
  }

  private static List<String> kept(List<String> told, String word) {
    return told.stream().filter(line -> line.startsWith(word + " ")).sorted().toList();
  }

  private static Set<String> facings(List<String> told, String word) {
    var facings = new java.util.TreeSet<String>();
    for (String line : kept(told, word)) {
      for (String side : List.of("north", "east", "south", "west")) {
        if (line.endsWith(" " + side) || line.contains("facing=" + side)) facings.add(side);
      }
    }
    return facings;
  }

  private void install() throws IOException {
    byte[] authoring = FixtureZip.write(entries(AUTHORING));
    var descriptor =
        """
        {"id":"fixture.loweredsweep","api":"0.5.23","entry":"fixture.loweredsweep.engine.Entry",
         "requires":[],"exports":[],"authoring":{"api":"0.2.4",
         "entry":"fixture.loweredsweep.authoring.Entry","exports":[]}}
        """;
    var entries = new ArrayList<>(entries(ENGINE));
    entries.add(
        new FixtureZip.Entry("META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)));
    entries.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(entries);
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
          uses = ["fixture.loweredsweep"]
        }
        """);
    Files.writeString(site.resolve("arch.ae"), "arch arch {}\n");
    // A plan refuses blocks nothing holds up, and the snapshot has no ground under the arch.
    Files.writeString(
        site.resolve("leg.ae"),
        """
        cells leg {
          box = { min = [2, 64, 12] max = [2, 65, 12] }
          block = "minecraft:stone"
        }
        """);
  }

  private static List<FixtureZip.Entry> entries(List<String> classes) throws IOException {
    var entries = new ArrayList<FixtureZip.Entry>();
    for (String name : classes) {
      String path = "fixture/loweredsweep/" + name + ".class";
      try (var input =
          Objects.requireNonNull(
              SolverLoweringSolveConformanceTest.class.getResourceAsStream("/" + path))) {
        entries.add(new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes())));
      }
    }
    return entries;
  }
}

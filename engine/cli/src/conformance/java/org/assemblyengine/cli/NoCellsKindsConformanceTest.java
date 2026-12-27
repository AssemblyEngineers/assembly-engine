package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Runs every no-cells case through a locked component, a stored capture and the actual planner.
class NoCellsKindsConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path CASES = PendingSolveSite.FIXTURES.resolve("no-cells-kinds/cases.txt");
  @TempDir Path temp;

  /// The site to prepare and the complete result of planning it.
  private record Case(
      String name,
      String kind,
      String preparation,
      String x,
      String outcome,
      List<String> findings,
      List<String> writes) {
    static Case read(String row) {
      String[] fields = row.split("\\|", -1);
      assertEquals(8, fields.length, row);
      assertTrue(fields[1].startsWith("R-NOCELLS-"), row);
      return new Case(
          fields[0],
          fields[2],
          fields[3],
          fields[4],
          fields[5],
          entries(fields[6]),
          entries(fields[7]));
    }

    private static List<String> entries(String field) {
      return field.equals("-") ? List.of() : List.of(field.split(",", -1));
    }
  }

  @TestFactory
  Stream<DynamicTest> cases() throws IOException {
    var rows = Files.readAllLines(CASES);
    assertFalse(rows.isEmpty());
    return rows.stream().map(Case::read).map(each -> dynamicTest(each.name(), () -> check(each)));
  }

  private void check(Case each) throws Exception {
    Path site = Files.createDirectory(temp.resolve(each.name())).toRealPath();
    install(site);
    String target =
        each.kind().equals("check")
            ? "check track { x = " + each.x() + " }\n"
            : each.kind()
                + " track { source = base }\n"
                + "follower copy { guide = track x = "
                + each.x()
                + " }\n";
    Files.writeString(site.resolve("design.ae"), "datum base { value = 1 }\n" + target);
    switch (each.preparation()) {
      case "accepted" -> accept(site);
      case "changed" -> {
        accept(site);
        Files.writeString(site.resolve("design.ae"), "datum base { value = 2 }\n" + target);
      }
      case "-", "absent" -> {}
      default -> throw new AssertionError(each.preparation());
    }

    var inputs = StaleRun.inputs(site);
    var run =
        CaseFiles.run(
            List.of(
                "--json",
                "plan",
                "--snapshot",
                inputs.snapshot().orElseThrow().digits(),
                "--registry",
                inputs.registry().orElseThrow().digits()),
            site);
    var result = JSON.readTree(run.out().lines().toList().getLast());
    var findings = result.required("findings");
    assertEquals(
        each.findings(),
        findings.valueStream().map(NoCellsKindsConformanceTest::finding).toList(),
        run.printed());
    if (each.outcome().equals("pending")) {
      assertEquals(ExitCode.REFUSED.status(), run.status(), run.printed());
      assertEquals("needs_solve", result.path("reason").asString());
      assertTrue(
          findings.valueStream().allMatch(f -> f.path("standing").asString().equals("pending")));
      assertFalse(Files.exists(site.resolve(".ae/plans")));
      assertEquals(List.of(), each.writes());
      return;
    }
    assertEquals(ExitCode.FINISHED.status(), run.status(), run.printed());
    assertEquals("finished", result.path("event").asString());
    Path plan = site.resolve(result.path("path").asString());
    var manifest = JSON.readTree(Files.readAllBytes(plan.resolve("manifest.json")));
    assertEquals(
        each.outcome(), manifest.required("blocking").asBoolean() ? "blocked" : "published");
    assertEquals(each.writes(), writes(plan));
    if (each.outcome().equals("blocked")) {
      String reason =
          each.x().equals("-1")
              ? "Invalid position."
              : "A kind declared to set no cells returned forms.";
      assertTrue(findings.get(0).path("message").asString().endsWith(reason), run.printed());
    }
  }

  private static String finding(JsonNode finding) {
    return finding.required("name").asString()
        + " "
        + finding.required("code").asString()
        + " "
        + finding.required("cause").asString();
  }

  private static List<String> writes(Path plan) throws IOException {
    var writes = new ArrayList<String>();
    try (var paths = Files.walk(plan)) {
      for (Path file :
          paths
              .filter(p -> p.startsWith(plan.resolve("cells")) && Files.isRegularFile(p))
              .sorted()
              .toList()) {
        for (JsonNode cell : JSON.readTree(Files.readAllBytes(file))) {
          var at = cell.required("at");
          writes.add(
              cell.path("owner").path("element").asString()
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
    return writes;
  }

  /// The first run writes an answer. A second run starts no job and leaves its bytes intact.
  private static void accept(Path site) throws Exception {
    var offered = solve(site, List.of("track"));
    var offers = List.of(new StaleAcceptance.Offer("track", offered.get(0)));
    assertTrue(StaleAcceptance.refusal(site, offers).isEmpty());
    StaleAcceptance.commit(offers);
    Path file = site.resolve("data/solved/track.answer");
    byte[] accepted = Files.readAllBytes(file);
    assertEquals(32, Engine.solvedPayload(accepted, "answer").remaining());
    solve(site, List.of());
    assertArrayEquals(accepted, Files.readAllBytes(file));
  }

  private static JsonNode solve(Path site, List<String> starts) throws Exception {
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(ExitCode.FINISHED, run.exit(), run.out() + run.err());
    var events = run.out().lines().map(JSON::readTree).toList();
    assertEquals(
        starts,
        events.stream()
            .filter(event -> event.path("event").asString().equals("job"))
            .map(event -> event.path("element").asString())
            .toList(),
        run.out());
    var review = events.getLast().required("review");
    assertEquals(starts.size(), review.size(), run.out());
    return review;
  }

  private static void install(Path site) throws IOException {
    byte[] authoring = FixtureZip.write(List.of(entry("authoring/Entry")));
    var descriptor =
        """
        {"id":"fixture.nocells","api":"0.5.28","entry":"fixture.nocells.engine.Entry",
         "requires":[],"exports":[],"authoring":{"api":"0.2.1",
         "entry":"fixture.nocells.authoring.Entry","exports":[]}}
        """;
    byte[] jar =
        FixtureZip.write(
            List.of(
                entry("engine/Entry"),
                entry("engine/Entry$Guide"),
                entry("engine/Entry$Writer"),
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
        {"components":{"fixture.nocells":"%s"},"libraries":{}}
        """
            .formatted(print.text()));
    PendingSolveSite.installStored(site);
    Files.writeString(
        site.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 64, 0] max = [15, 79, 15] }
          uses = ["fixture.nocells"]
        }
        """);
  }

  private static FixtureZip.Entry entry(String name) throws IOException {
    String path = "fixture/nocells/" + name + ".class";
    try (var input =
        Objects.requireNonNull(NoCellsKindsConformanceTest.class.getResourceAsStream("/" + path))) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }
}

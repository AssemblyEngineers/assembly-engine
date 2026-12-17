package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Loads a component with ordinary and part lowerers that inspect their position members.
class PositionsComponentTest {
  private static final String DIGEST =
      "376deca16a190c6b648360af19ee25e5b2b63ea129802e3836b85cc40b449b66";
  private static final String SITE =
      "site test { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\"fixture.positions\"] }";
  private static final String DESIGN =
      "route host { points = [[1,-2,3], [4,5,6], [1,-2,3], [7,8,9]] }\n"
          + "fitting part { on = host slot = s points = [[1,-2,3], [4,5,6], [1,-2,3], [7,8,9]] }";

  @TempDir Path directory;

  @Test
  void bothLoadedLowerersReceiveTypedOrderedPositions() throws Exception {
    Path components = Files.createDirectories(directory.resolve(".ae/components"));
    try (var input = getClass().getResourceAsStream("/positions/positions.jar")) {
      assertNotNull(input, "generated positions component");
      Files.copy(input, components.resolve(DIGEST + ".jar"));
    }
    Files.writeString(
        directory.resolve("ae.lock"),
        "{\"components\":{\"fixture.positions\":\"sha256:" + DIGEST + "\"},\"libraries\":{}}");
    var load = ComponentRegistry.load(directory);
    Loaded loaded = (Loaded) assertInstanceOf(Outcome.Done.class, load, load.toString()).value();
    Map<String, byte[]> sources =
        Map.of(
            "site.ae",
            SITE.getBytes(StandardCharsets.UTF_8),
            "design.ae",
            DESIGN.getBytes(StandardCharsets.UTF_8));
    Site site =
        (Site)
            assertInstanceOf(Outcome.Done.class, TestSites.compile(sources, loaded.kinds()))
                .value();

    for (Registration registration : loaded.registrations()) {
      Site.Extension extension =
          site.extensions().stream()
              .filter(element -> element.kind().equals(registration.name()))
              .findFirst()
              .orElseThrow();
      var element = TestBlocks.ofRule(extension, registration.members(), Map.of());
      assertEquals(
          List.of(
              new Position(1, -2, 3),
              new Position(4, 5, 6),
              new Position(1, -2, 3),
              new Position(7, 8, 9)),
          element.positions(new Name("points")));
      if (registration.isPartKind()) {
        assertEquals(Map.of(), registration.parts(element));
      } else {
        assertEquals(java.util.List.of(), registration.lower(element));
      }
    }
    assertEquals(2, loaded.registrations().size());
  }

  @Test
  void plannerUsesTheLoadedLowererAndPublishesItsEmptyPlan() throws Exception {
    Path base =
        Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site", ".ae");
    for (String store : java.util.List.of("snapshots", "registry")) {
      try (Stream<Path> files = Files.list(base.resolve(store))) {
        Path target = Files.createDirectories(directory.resolve(".ae").resolve(store));
        for (Path file : files.toList()) {
          Files.copy(file, target.resolve(file.getFileName()));
        }
      }
    }
    Path components = Files.createDirectories(directory.resolve(".ae/components"));
    try (var input = getClass().getResourceAsStream("/positions/positions.jar")) {
      assertNotNull(input, "generated positions component");
      Files.copy(input, components.resolve(DIGEST + ".jar"));
    }
    Files.writeString(
        directory.resolve("ae.lock"),
        "{\"components\":{\"fixture.positions\":\"sha256:" + DIGEST + "\"},\"libraries\":{}}");
    Files.writeString(directory.resolve("site.ae"), SITE);
    Files.writeString(directory.resolve("design.ae"), DESIGN.lines().findFirst().orElseThrow());

    var outcome =
        new Planner(directory, Fingerprint.of(new byte[0]).text())
            .plan(stored("snapshots"), stored("registry"));
    Planned planned =
        (Planned) assertInstanceOf(Outcome.Done.class, outcome, outcome.toString()).value();
    assertEquals(
        java.util.List.of(Cause.SETS_NO_CELLS),
        planned.findings().stream().map(f -> f.cause()).toList());
    var reading = PlanReader.read(directory, planned.planId());
    PlanReading.Accepted plan =
        (PlanReading.Accepted) assertInstanceOf(Reading.Accepted.class, reading).value();
    assertFalse(plan.blocking());
    assertEquals(Map.of(), plan.cells().owners());
  }

  private DigestPrefix stored(String name) throws Exception {
    return StoredNames.selector(directory.resolve(".ae").resolve(name));
  }
}

package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how often the planner passes an element to its rules when it makes the cells of a site more
/// than once, over the extension rule fixtures' component. The component's rule `count` of the kind
/// `tally` returns the number of calls it has had in the load.
class ExtensionRulesPlanTest {
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String TALLY =
      """
      tally %s {
        at = {
          min = [%d, 0, 6]
          max = [%d, 0, 6]
        }
      }
      """;

  @TempDir Path site;

  private void lay(Path from, String under) throws IOException {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        Path target = site.resolve(under).resolve(from.relativize(file).toString());
        Files.createDirectories(target.getParent());
        Files.write(target, Files.readAllBytes(file));
      }
    }
  }

  private void write(String path, String content) throws IOException {
    Files.writeString(site.resolve(path), content, StandardCharsets.UTF_8);
  }

  private DigestPrefix stored(String directory) throws IOException {
    return StoredNames.selector(site.resolve(directory));
  }

  private List<String> planned() throws Exception {
    var outcome = new Planner(site, BUILD).plan(stored(".ae/snapshots"), stored(".ae/registry"));
    return ((Outcome.Done<Planned>) outcome)
        .value().findings().stream().map(Finding::message).toList();
  }

  private void tallies() throws IOException {
    lay(FIXTURES.resolve("rules").resolve("base").resolve("site"), "");
    write("t_a.ae", TALLY.formatted("t_a", 6, 6));
    write("t_b.ae", TALLY.formatted("t_b", 8, 8));
  }

  @Test
  void aSnapshotOfAnotherDimensionBlocksTheSiteWhoseComponentsRegisterARuleWithTheMargin()
      throws Exception {
    tallies();
    try (Stream<Path> files = Files.list(site.resolve(".ae/snapshots"))) {
      for (Path file : files.toList()) {
        Files.delete(file);
      }
    }

    var snapshot =
        new Snapshot(
            "minecraft:the_nether",
            1728000,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(PlanData.air(0, 0, 16)));
    byte[] bytes = snapshot.toBytes();
    String digest = StoreReader.digest(bytes);
    Files.write(site.resolve(StoredKind.SNAPSHOT.path(digest)), bytes);

    var outcome = new Planner(site, BUILD).plan(new DigestPrefix(digest), stored(".ae/registry"));

    var published = ((Outcome.Done<Planned>) outcome).value();
    String manifest = Files.readString(site.resolve(published.path()).resolve("manifest.json"));
    assertTrue(manifest.contains("\"blocking\":true"), manifest);
    assertTrue(manifest.contains("\"rule_margin\""), manifest);
  }

  @Test
  void anElementIsPassedToItsRulesOnceWhenTheIndexClaimsNothing() throws Exception {
    tallies();

    assertEquals(List.of("fixture.rules/count: call 1", "fixture.rules/count: call 2"), planned());
  }

  @Test
  void anElementIsPassedToItsRulesOnceWhenTheIndexClaimsACell() throws Exception {
    tallies();
    lay(
        FIXTURES.resolve("receipt").resolve("doorway-twice-claimed").resolve("receipts"),
        "receipts");
    lay(FIXTURES.resolve("index").resolve("merged-claim").resolve("index"), "index");
    write(
        "paint.ae",
        """
        cells paint {
          box = {
            min = [10, 0, 1]
            max = [10, 0, 1]
          }
          block = "minecraft:stone"
        }
        """);

    // The latch sets the cell whose active claim is paint's, so it is held as claimed, and its
    // rule, which throws, is never called.
    write(
        "shine.ae",
        """
        latch shine {
          at = {
            min = [3, 0, 1]
            max = [3, 0, 1]
          }
        }
        """);

    assertEquals(
        List.of(
            "The cells of shine cannot be planned: claimed.",
            "fixture.rules/count: call 1",
            "fixture.rules/count: call 2"),
        planned());
  }
}

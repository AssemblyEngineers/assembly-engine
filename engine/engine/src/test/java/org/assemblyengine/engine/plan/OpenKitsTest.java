package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks how an open kit is judged and how its findings are set beside those of its compile.
class OpenKitsTest {
  private static final String KIT = "data/kits/wall.aekit";

  /// A wall whose sides only a block pack can tell, in a kit that no member of any site names.
  private static final String BARE =
      """
      kit wall {
        version = 1
        roles = { rail = "minecraft:cobblestone_wall" }
        legend = { r = rail }
      }
      """;

  private static final String WRITTEN =
      BARE.replace(
          "cobblestone_wall", "cobblestone_wall[east=none,north=none,south=none,west=none]");

  private static final Finding UNDESCRIBED =
      new Finding.Named(
          Code.KIT_BLOCK,
          Cause.UNDESCRIBED_STATE,
          new Place.Position(KIT, 3, 20),
          "minecraft:cobblestone_wall");

  private static final DigestPrefix REGISTRY = new DigestPrefix("2798");

  /// Both stored files, which compiles the site, and the registry alone, which checks its sources.
  private static final List<EditorInputs> SELECTIONS =
      List.of(
          new EditorInputs(Optional.of(new DigestPrefix("2e53")), Optional.of(REGISTRY)),
          new EditorInputs(Optional.empty(), Optional.of(REGISTRY)));

  @TempDir Path site;

  @Test
  void anOpenKitNoMemberNamesIsJudgedByWhatTheLockedPacksDescribe() throws Exception {
    copy("plan-directory/covered-walls", "");
    var engine = new Engine(site);
    byte[] lock = Files.readAllBytes(site.resolve("ae.lock"));

    for (EditorInputs inputs : SELECTIONS) {
      assertEquals(List.of(), ofTheKit(engine, inputs, BARE), inputs.toString());

      Files.delete(site.resolve("ae.lock"));
      assertEquals(List.of(UNDESCRIBED), ofTheKit(engine, inputs, BARE), inputs.toString());
      assertEquals(List.of(), ofTheKit(engine, inputs, WRITTEN), inputs.toString());

      // A lock that does not load, here for a jar the site lacks, leaves unknown what its packs
      // describe.
      Files.writeString(
          site.resolve("ae.lock"),
          new String(lock, StandardCharsets.UTF_8).replaceFirst("[0-9a-f]{64}", "0".repeat(64)));
      assertEquals(List.of(), ofTheKit(engine, inputs, BARE), inputs.toString());

      Files.write(site.resolve("ae.lock"), lock);
      assertEquals(List.of(), ofTheKit(engine, inputs, BARE), inputs.toString());
    }
  }

  @Test
  void aCompileThatStopsAtAMergeStillJudgesAnOpenKitByThePacks() throws Exception {
    copy("lowering/base/site/site.ae", "site.ae");
    copy("lowering/base/site/.ae/components", ".ae/components");
    copy("lowering/base/site/.ae/snapshots", ".ae/snapshots");
    copy("snapshot-store/registry-vanilla-stairs/.ae/registry", ".ae/registry");
    // A lock that adds a pack of fences, stairs and chests, with merges the dump refuses, and no
    // wall.
    copy("lowering/merge-refused/site/ae.lock", "ae.lock");
    copy("lowering/merge-refused/site/.ae", ".ae");
    var inputs = new EditorInputs(Optional.of(new DigestPrefix("bda5")), Optional.of(REGISTRY));

    List<Finding> findings = findings(new Engine(site), inputs, BARE);

    assertTrue(
        findings.stream().anyMatch(finding -> finding.code() == Code.PLAN_MERGE),
        findings.toString());
    assertTrue(findings.contains(UNDESCRIBED), findings.toString());
  }

  @Test
  void theFindingsOfAnOpenKitAreLookedUpAndNotSearchedFor() {
    var compared = new AtomicInteger();
    List<Counted> held =
        IntStream.range(0, 10_000).mapToObj(id -> new Counted(id, compared)).toList();
    List<Counted> found =
        IntStream.range(0, 20_000).mapToObj(id -> new Counted(19_999 - id, compared)).toList();

    List<Counted> unheld = OpenKits.unheld(held, found);

    assertEquals(found.subList(0, 10_000), unheld);
    // Searching the held ones for each found one would compare tens of millions of pairs.
    assertTrue(compared.get() < 200_000, () -> compared.get() + " comparisons");
  }

  private static List<Finding> findings(Engine engine, EditorInputs inputs, String kit)
      throws Exception {
    return engine
        .compileForEditor(inputs, Map.of(KIT, kit.getBytes(StandardCharsets.UTF_8)))
        .diagnostics()
        .stream()
        .map(EditorResult.Diagnostic::finding)
        .toList();
  }

  private static List<Finding> ofTheKit(Engine engine, EditorInputs inputs, String kit)
      throws Exception {
    return findings(engine, inputs, kit).stream()
        .filter(finding -> finding.code() == Code.KIT_BLOCK)
        .toList();
  }

  /// Copies a file or a directory of the fixtures into the site.
  private void copy(String fixture, String name) throws IOException {
    Path source = Path.of(System.getProperty("assembly.fixtureRoot"), fixture);
    Path destination = name.isEmpty() ? site : site.resolve(name);
    try (Stream<Path> files = Files.walk(source)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        Path relative = source.relativize(file);
        Path target =
            relative.toString().isEmpty() ? destination : destination.resolve(relative.toString());
        Files.createDirectories(target.getParent());
        Files.copy(file, target);
      }
    }
  }

  /// An item that counts how often it is compared.
  private static final class Counted {
    private final int id;
    private final AtomicInteger compared;

    Counted(int id, AtomicInteger compared) {
      this.id = id;
      this.compared = compared;
    }

    @Override
    public boolean equals(Object other) {
      compared.incrementAndGet();
      return other instanceof Counted counted && counted.id == id;
    }

    @Override
    public int hashCode() {
      return id;
    }
  }
}

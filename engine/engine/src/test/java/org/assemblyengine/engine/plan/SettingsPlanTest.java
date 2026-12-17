package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.store.StoredNames;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Plans sites that lock the component of the `settings-declared` fixture, which reads the group of
/// settings `transport` in its lowerers, rules and report contributors, and pins what the settings
/// of a site do to a plan: a changed value changes the plan id and the cells the lowerer makes, a
/// block that is only laid out differently does not, a block in another design file does, the same
/// site gives the same plan every time, and a required setting the site wrote no block for refuses
/// the elements that read it without ending the plan.
class SettingsPlanTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final String SITE =
      """
      site yard {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, -8, 0]
          max = [47, 15, 15]
        }
        uses = ["fixture.settings"]
      }
      """;
  private static final String ROUTE = "route r1 { x = 0 }\n";
  private static final String BLOCK = "settings transport {\n  min_radius = 3\n}\n";

  @TempDir Path first;
  @TempDir Path second;

  @Test
  void aChangedValueChangesThePlanIdAndTheCellsTheLowererMakes() throws IOException {
    lay(first, Map.of("routes.ae", ROUTE, "settings.ae", BLOCK));
    lay(second, Map.of("routes.ae", ROUTE, "settings.ae", BLOCK.replace("= 3", "= 5")));

    Planned three = plan(first);
    Planned five = plan(second);

    assertEquals(List.of(), three.findings());
    assertEquals(List.of(), five.findings());
    assertNotEquals(three.planId(), five.planId());
    assertEquals(3, cellsOf(first, three));
    assertEquals(5, cellsOf(second, five));
  }

  @Test
  void aBlockThatOnlyCanonicalFormUndoesLeavesThePlanIdAlone() throws IOException {
    lay(first, Map.of("routes.ae", ROUTE, "settings.ae", BLOCK));
    lay(
        second,
        Map.of(
            "routes.ae", ROUTE, "settings.ae", "settings   transport{\n    min_radius=3\n\n\n}\n"));

    Planned plain = plan(first);
    Planned laidOut = plan(second);

    assertEquals(List.of(), laidOut.findings());
    assertEquals(plain.planId(), laidOut.planId());
    assertEquals(plain.path(), laidOut.path());
  }

  @Test
  void aValueNoComponentReadsStillChangesThePlanIdThroughTheModelHash() throws IOException {
    lay(first, Map.of("routes.ae", ROUTE, "settings.ae", BLOCK + "\n"));
    lay(
        second,
        Map.of(
            "routes.ae",
            ROUTE,
            "settings.ae",
            "settings transport {\n  min_radius = 3\n  class = \"minecraft:stone\"\n}\n"));

    Planned plain = plan(first);
    Planned moded = plan(second);

    assertEquals(List.of(), moded.findings());
    // No component reads the class, so the plan's cells are the same and the model hash alone
    // differs.
    assertEquals(cellsOf(first, plain), cellsOf(second, moded));
    assertNotEquals(plain.planId(), moded.planId());
  }

  @Test
  void aBlockInAnotherDesignFileChangesThePlanIdButNotTheCells() throws IOException {
    lay(first, Map.of("routes.ae", ROUTE, "settings.ae", BLOCK));
    lay(second, Map.of("routes.ae", ROUTE + "\n" + BLOCK));

    Planned apart = plan(first);
    Planned together = plan(second);

    assertEquals(List.of(), together.findings());
    assertNotEquals(apart.planId(), together.planId());
    assertEquals(cellsOf(first, apart), cellsOf(second, together));
  }

  @Test
  void theSameSiteGivesTheSamePlanEveryTime() throws IOException {
    lay(first, Map.of("routes.ae", ROUTE, "settings.ae", BLOCK));
    lay(second, Map.of("routes.ae", ROUTE, "settings.ae", BLOCK));

    Planned one = plan(first);
    Planned two = plan(second);

    assertEquals(one.path(), two.path());
    SortedMap<String, byte[]> left = files(first.resolve(one.path()));
    SortedMap<String, byte[]> right = files(second.resolve(two.path()));
    assertEquals(left.keySet(), right.keySet());
    left.forEach((name, bytes) -> assertArrayEquals(bytes, right.get(name), name));
    assertTrue(left.containsKey("reports/settings.radius.json"), "the radius is reported");
    assertEquals("{\"r1\":3}", text(left.get("reports/settings.radius.json")));
  }

  @Test
  void aRuleThatReadsASettingFindsTheProblemTheValueGives() throws IOException {
    lay(first, Map.of("routes.ae", ROUTE, "settings.ae", BLOCK.replace("= 3", "= 13")));

    Planned wide = plan(first);

    assertEquals(List.of("AE4360 failed routes.ae 1:7"), lines(wide.findings()));
  }

  @Test
  void aSiteThatWritesNoBlockRefusesTheElementsThatReadARequiredSettingAndPlansTheRest()
      throws IOException {
    lay(
        first,
        Map.of(
            "routes.ae",
            ROUTE
                + "\nlazy l1 { x = 2 }\n"
                + "\ndependent d1 {\n  x = 4\n  on = r1\n}\n"
                + "\nruled a1 { x = 6 }\n"
                + "\nreported b1 { x = 8 }\n"));

    Planned planned = plan(first);

    // A lowerer's refusal sets no cell and its dependent is refused for it. A rule's and a
    // contributor's refusal leaves the element its cell.
    assertEquals(
        List.of(
            "AE3510 missing_setting routes.ae 1:7 min_radius in settings transport",
            "AE3510 missing_setting routes.ae 3:6 min_radius in settings transport",
            "AE3003 dependency routes.ae 5:11",
            "AE3510 missing_setting routes.ae 10:7 min_radius in settings transport",
            "AE3510 missing_setting routes.ae 12:10 min_radius in settings transport"),
        lines(planned.findings()));
    SortedMap<String, byte[]> files = files(first.resolve(planned.path()));
    String cells = cellsText(files);
    assertTrue(cells.contains("\"element\":\"a1\""), "the rule's element keeps its cell");
    assertTrue(cells.contains("\"element\":\"b1\""), "the contributor's element keeps its cell");
    for (String refused : List.of("r1", "l1", "d1")) {
      assertFalse(cells.contains("\"element\":\"" + refused + "\""), refused + " sets no cell");
    }
    // The contributor of `reported` was called once and its call ended, so its file exists and
    // holds no member; route has no cell, so its contributor was never called and has no file.
    assertEquals(
        List.of("reports/settings.needs.json"),
        files.keySet().stream().filter(name -> name.startsWith("reports/")).toList());
    assertEquals("{}", text(files.get("reports/settings.needs.json")));
  }

  @Test
  void aRuleThatReadsASettingAndThrowsAnotherExceptionEndsThePlan() throws IOException {
    lay(first, Map.of("routes.ae", "aborting a1 { x = 0 }\n"));

    var thrown = assertThrows(IllegalStateException.class, () -> plan(first));

    assertEquals("another exception", thrown.getMessage());
    assertFalse(Files.exists(first.resolve(".ae/plans")), "no plan directory was written");
  }

  // Lays out a site that locks the `settings-declared` component, with the design files given and
  // the stored files to plan against.
  private static void lay(Path site, Map<String, String> designs) throws IOException {
    Path declared = FIXTURES.resolve("components").resolve("settings-declared");
    Path lowering = FIXTURES.resolve("lowering").resolve("base").resolve("site").resolve(".ae");

    copy(declared.resolve("ae.lock"), site.resolve("ae.lock"));
    Files.writeString(site.resolve("site.ae"), SITE, StandardCharsets.UTF_8);
    for (var design : designs.entrySet()) {
      Files.writeString(site.resolve(design.getKey()), design.getValue(), StandardCharsets.UTF_8);
    }
    copyDirectory(declared.resolve(".ae").resolve("components"), site.resolve(".ae/components"));
    copyDirectory(lowering.resolve("snapshots"), site.resolve(".ae/snapshots"));
    copyDirectory(lowering.resolve("registry"), site.resolve(".ae/registry"));
  }

  private static Planned plan(Path site) throws IOException {
    var planner = new Planner(site, BUILD);
    Outcome<Planned> outcome =
        planner.plan(stored(site, ".ae/snapshots"), stored(site, ".ae/registry"));

    return ((Outcome.Done<Planned>) outcome).value();
  }

  /// The count of cells the plan's cell files list: each is one line of its file.
  private static int cellsOf(Path site, Planned planned) throws IOException {
    return cellsText(files(site.resolve(planned.path()))).split("\"at\"", -1).length - 1;
  }

  /// The text of the plan's cell files.
  private static String cellsText(SortedMap<String, byte[]> files) {
    var text = new StringBuilder();
    files.forEach((name, bytes) -> {
      if (name.startsWith("cells/")) {
        text.append(text(bytes));
      }
    });
    return text.toString();
  }

  /// The findings as `code cause path line:column` and the part they name, if any.
  private static List<String> lines(List<Finding> findings) {
    return findings.stream()
        .map(finding -> {
          var place = (Place.Position) finding.place();
          String named =
              finding instanceof Finding.Named found && finding.code().text().equals("AE3510")
                  ? " " + found.name()
                  : "";
          return finding.code().text()
              + " "
              + finding.cause().text()
              + " "
              + place.path()
              + " "
              + place.line()
              + ":"
              + place.column()
              + named;
        })
        .toList();
  }

  private static DigestPrefix stored(Path site, String directory) throws IOException {
    return StoredNames.selector(site.resolve(directory));
  }

  private static void copyDirectory(Path from, Path to) throws IOException {
    try (Stream<Path> entries = Files.list(from)) {
      for (Path entry : entries.toList()) {
        copy(entry, to.resolve(entry.getFileName().toString()));
      }
    }
  }

  private static void copy(Path from, Path to) throws IOException {
    Files.createDirectories(to.getParent());
    Files.write(to, Files.readAllBytes(from));
  }

  private static SortedMap<String, byte[]> files(Path directory) throws IOException {
    var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            directory.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
      }
    }

    return files;
  }

  private static String text(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }
}

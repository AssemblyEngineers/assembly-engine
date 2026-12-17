package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that a lowerer which keeps its state in the ordered collections of the allow-list (the
/// `ordered-collections` fixture) gives its forms in the order of a `TreeMap` keyed by `Position`,
/// and that its plan has the same bytes every time. The lowerer queues the cells of its box from
/// the far corner back, so a result in the order of the queue would be the reverse of the map's.
class OrderedComponentsTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final Box STRIP = new Box(new Position(0, 0, 0), new Position(3, 1, 2));
  private static final String SITE =
      """
      site yard {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, -8, 0]
          max = [47, 15, 15]
        }
        uses = ["fixture.ordered"]
      }
      """;
  private static final String DESIGN =
      """
      ordered strip {
        at = {
          min = [0, 0, 0]
          max = [3, 1, 2]
        }
      }
      """;

  @TempDir Path first;
  @TempDir Path second;

  // A `TreeMap<Position, Long>` throws on its first put unless `Position` is `Comparable`.
  @Test
  void aTreeMapOfPositionsGivesTheFormsInOrderOfYThenZThenX() throws Exception {
    lay(first);
    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(first)).value();
    var kind =
        loaded.registrations().stream()
            .filter(r -> r.name().equals("ordered"))
            .findFirst()
            .orElseThrow();
    var element =
        new Site.Extension(
            "strip",
            new Place.Position("strip.ae", 1, 9),
            "fixture.ordered",
            "ordered",
            Map.of("at", new Site.MemberValue.BoxValue(STRIP)),
            Map.of());
    var block = TestBlocks.ofRule(element, kind.members(), Map.of());

    List<Form> forms = kind.lower(block);

    assertEquals(expected(((Form.Solid) forms.getFirst()).part().role()), forms);
  }

  // The forms are the cells of the strip, each in the ring of the whole number below its distance
  // from the origin column, which alternates stone and dirt. This calculates them in plain loops.
  private static List<Form> expected(Role role) {
    var forms = new ArrayList<Form>();
    for (long y = STRIP.min().y(); y <= STRIP.max().y(); y++) {
      for (long z = STRIP.min().z(); z <= STRIP.max().z(); z++) {
        for (long x = STRIP.min().x(); x <= STRIP.max().x(); x++) {
          long distance = (long) Math.floor(Math.sqrt((double) (x * x + z * z)));
          String block = distance % 2 == 0 ? "minecraft:stone" : "minecraft:dirt";
          var cell = new Position(x, y, z);
          forms.add(
              new Form.Solid(
                  new Box(cell, cell),
                  Part.of(role, "ring" + distance, new BlockState(block, Map.of()))));
        }
      }
    }

    return forms;
  }

  @Test
  void twoPlansOfALowererThatUsesThemGiveEqualBytes() throws IOException {
    lay(first);
    lay(second);

    Path planOne = published(first);
    Path planTwo = published(second);

    SortedMap<String, byte[]> one = files(first.resolve(planOne));
    SortedMap<String, byte[]> two = files(second.resolve(planTwo));

    assertEquals(planOne, planTwo, "the plan directory, which is named by the plan id");
    assertEquals(one.keySet(), two.keySet(), "the files of the plan");
    one.forEach((name, bytes) -> assertArrayEquals(bytes, two.get(name), name));
    assertTrue(
        one.entrySet().stream()
            .filter(file -> file.getKey().startsWith("cells/"))
            .anyMatch(file ->
                text(file.getValue()).contains("minecraft:stone")
                    && text(file.getValue()).contains("minecraft:dirt")),
        "the strip's rings of stone and dirt are in the plan");
  }

  // Lays out a site that locks the `ordered-collections` component with the stored files to plan
  // against.
  private static void lay(Path site) throws IOException {
    Path ordered = FIXTURES.resolve("components").resolve("ordered-collections");
    Path lowering = FIXTURES.resolve("lowering").resolve("base").resolve("site").resolve(".ae");

    copy(ordered.resolve("ae.lock"), site.resolve("ae.lock"));
    Files.writeString(site.resolve("site.ae"), SITE, StandardCharsets.UTF_8);
    Files.writeString(site.resolve("strip.ae"), DESIGN, StandardCharsets.UTF_8);
    copyDirectory(ordered.resolve(".ae").resolve("components"), site.resolve(".ae/components"));
    copyDirectory(lowering.resolve("snapshots"), site.resolve(".ae/snapshots"));
    copyDirectory(lowering.resolve("registry"), site.resolve(".ae/registry"));
  }

  // Plans the site with a new planner and gives the plan directory.
  private static Path published(Path site) throws IOException {
    var planner = new Planner(site, BUILD);
    Outcome<Planned> outcome =
        planner.plan(stored(site, ".ae/snapshots"), stored(site, ".ae/registry"));

    var published = ((Outcome.Done<Planned>) outcome).value();
    assertEquals(List.of(), published.findings());

    return Path.of(published.path());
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

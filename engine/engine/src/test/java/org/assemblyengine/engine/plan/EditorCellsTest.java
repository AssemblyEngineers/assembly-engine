package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// Checks the cells the editor receives before composition and delta filtering.
class EditorCellsTest {
  @Test
  void excludedKernelRoleEmitsNoCellsBeforeComposition() {
    String source =
        """
        site hall {
          language = 1
          dimension = "minecraft:overworld"
          uses = ["fixture.shapes"]
          bounds = {
            min = [0, 0, 0]
            max = [15, 15, 15]
          }
        }
        cells floor {
          box = {
            min = [0, 0, 0]
            max = [0, 0, 0]
          }
          block = "minecraft:stone"
        }
        owns floor {
          roles = ["shapes:surface"]
        }
        """;
    var kinds =
        TestSites.kinds(
            Map.of("fixture.shapes", Map.of()), Map.of("fixture.shapes", Set.of("shapes:surface")));
    int elements = source.indexOf("cells floor");
    var result =
        TestSites.compile(
            Map.of(
                "site.ae", source.substring(0, elements).getBytes(StandardCharsets.UTF_8),
                "floor.ae", source.substring(elements).getBytes(StandardCharsets.UTF_8)),
            kinds);
    assertTrue(result instanceof Outcome.Done<Site>, result.toString());
    var site = ((Outcome.Done<Site>) result).value();
    var snapshot = PlanData.airChunk();
    var registry = PlanData.registry();

    var cells = EditorCells.of(site, List.of(), snapshot, registry, FamilyDeclarations.NONE);

    assertTrue(site.setting().isEmpty());
    assertEquals(List.of(), cells.get("floor"));
  }

  @Test
  void adoptsThePartnerStateAsWellAsTheDefaultState() {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(PlanData.tallGrass("lower"), PlanData.AIR, PlanData.tallGrass("upper")),
            List.of(
                new SnapshotChunk.Run(0, 1),
                new SnapshotChunk.Run(1, 255),
                new SnapshotChunk.Run(2, 1),
                new SnapshotChunk.Run(1, 3839)));
    var snapshot = PlanData.snapshot(0, 0, 1, 1, List.of(chunk));
    var lower = new Position(0, 0, 0);
    var upper = new Position(0, 1, 0);
    var element = PlanData.element("tuft", "minecraft:tall_grass", lower, upper, true);
    var registry = PlanData.supported();

    var cells =
        EditorCells.of(
            PlanData.site(element), List.of(), snapshot, registry, FamilyDeclarations.NONE);

    assertEquals(
        List.of(
            new EditorCells.Cell(lower, EditorCells.Role.ADOPT, ""),
            new EditorCells.Cell(upper, EditorCells.Role.ADOPT, "")),
        cells.get("tuft"));
  }

  @Test
  void connectedStateMatchesTheAcceptedPrecompositionOracle() {
    var blocks = new LinkedHashMap<>(PlanData.registry().blocks());
    var states =
        new Registry.States(
            Map.of("east", List.of("true", "false"), "west", List.of("true", "false")),
            Map.of("east", "true", "west", "false"));
    blocks.put("minecraft:oak_fence", RegistryFixtures.family(states));
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    var predicted =
        new Content.Plain("minecraft:oak_fence", Map.of("east", "false", "west", "true"));
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(PlanData.STONE, predicted, PlanData.AIR),
            List.of(
                new SnapshotChunk.Run(0, 1),
                new SnapshotChunk.Run(1, 1),
                new SnapshotChunk.Run(2, 4094)));
    var snapshot = PlanData.snapshot(0, 0, 1, 1, List.of(chunk));
    var at = new Position(1, 0, 0);
    var element = PlanData.element("post", "minecraft:oak_fence", at, at, true);

    var cells =
        EditorCells.of(
            PlanData.site(element), List.of(), snapshot, registry, FamilyDeclarations.NONE);
    var defaultState =
        new Content.Plain("minecraft:oak_fence", Map.of("east", "true", "west", "false"));
    var defaultChunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(PlanData.STONE, defaultState, PlanData.AIR),
            List.of(
                new SnapshotChunk.Run(0, 1),
                new SnapshotChunk.Run(1, 1),
                new SnapshotChunk.Run(2, 4094)));
    var defaultSnapshot = PlanData.snapshot(0, 0, 1, 1, List.of(defaultChunk));
    var defaultCells =
        EditorCells.of(
            PlanData.site(element), List.of(), defaultSnapshot, registry, FamilyDeclarations.NONE);
    assertEquals(
        new EditorCells.Cell(at, EditorCells.Role.WRITE, "minecraft:oak_fence"),
        cells.get("post").getFirst());
    assertEquals(EditorCells.Role.ADOPT, defaultCells.get("post").getFirst().role());
  }

  @Test
  void adoptsACellThatDiffersOnlyInAPropertyTheMaskNames() {
    var at = new Position(0, 0, 0);
    var snowy = new Content.Plain("minecraft:grass_block", Map.of("snowy", "true"));
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(snowy, PlanData.AIR),
            List.of(new SnapshotChunk.Run(0, 1), new SnapshotChunk.Run(1, 4095)));
    var snapshot = PlanData.snapshot(0, 0, 1, 1, List.of(chunk));
    var lawn = PlanData.element("lawn", "minecraft:grass_block", at, at, true);
    var masked =
        new FamilyDeclarations(
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Set.of(),
            Map.of(),
            Map.of("minecraft:grass_block", new Mask(List.of("snowy"), List.of(), List.of())));

    var adopted =
        EditorCells.of(PlanData.site(lawn), List.of(), snapshot, PlanData.registry(), masked);
    var exact =
        EditorCells.of(
            PlanData.site(lawn), List.of(), snapshot, PlanData.registry(), FamilyDeclarations.NONE);

    assertEquals(
        List.of(new EditorCells.Cell(at, EditorCells.Role.ADOPT, "")), adopted.get("lawn"));
    assertEquals(
        List.of(new EditorCells.Cell(at, EditorCells.Role.WRITE, "minecraft:grass_block")),
        exact.get("lawn"));
  }

  @Test
  void classifiesMixedAdoptionWithoutDroppingUnchangedWrites() {
    Position first = new Position(0, 0, 0);
    Position second = new Position(1, 0, 0);
    var adopt = PlanData.element("adopt", "minecraft:stone", first, second, true);
    var write = PlanData.element("write", "minecraft:stone", first, second);
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(PlanData.STONE, PlanData.AIR),
            List.of(new SnapshotChunk.Run(0, 1), new SnapshotChunk.Run(1, 4095)));

    var cells =
        EditorCells.of(
            PlanData.site(adopt, write),
            List.of(),
            PlanData.snapshot(0, 0, 1, 1, List.of(chunk)),
            PlanData.registry(),
            FamilyDeclarations.NONE);

    assertEquals(
        List.of(
            new EditorCells.Cell(first, EditorCells.Role.ADOPT, ""),
            new EditorCells.Cell(second, EditorCells.Role.WRITE, "minecraft:stone")),
        cells.get("adopt"));
    assertEquals(
        List.of(
            new EditorCells.Cell(first, EditorCells.Role.WRITE, "minecraft:stone"),
            new EditorCells.Cell(second, EditorCells.Role.WRITE, "minecraft:stone")),
        cells.get("write"));
  }

  @Test
  void retainsUnchangedCellsAndOverlapsBeforeComposition() {
    Position at = new Position(0, 0, 0);
    var adopting = PlanData.element("adopting", "minecraft:air", at, at, true);
    var clearing = PlanData.element("clearing", "minecraft:air", at, at);
    var extension =
        new Site.Extension(
            "extension", new Place.Position("x.ae", 1, 1), "test", "part", Map.of(), Map.of());
    var refused =
        new Site.Extension(
            "refused", new Place.Position("x.ae", 2, 1), "test", "part", Map.of(), Map.of());
    var empty =
        new Site.Extension(
            "empty", new Place.Position("x.ae", 3, 1), "test", "part", Map.of(), Map.of());
    var set = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    set.put(
        at,
        new Lowered.SetCell(
            "minecraft:stone",
            Map.of(),
            Optional.empty(),
            Lowered.Standing.STRUCTURE,
            Optional.empty()));
    set.put(
        new Position(1, 0, 0),
        new Lowered.SetCell(
            "minecraft:air", Map.of(), Optional.empty(), Lowered.Standing.AIR, Optional.empty()));

    var cells =
        EditorCells.of(
            PlanData.site(adopting, clearing),
            List.of(
                PlanData.composed(extension, set, false),
                PlanData.composed(empty, new TreeMap<>(Coordinates.BOTTOM_UP), false),
                new Lowered.Unresolved(refused, Cause.MISSING)),
            PlanData.airChunk(),
            PlanData.registry(),
            FamilyDeclarations.NONE);

    assertEquals(
        List.of(new EditorCells.Cell(at, EditorCells.Role.ADOPT, "")), cells.get("adopting"));
    assertEquals(
        List.of(new EditorCells.Cell(at, EditorCells.Role.CLEAR, "minecraft:air")),
        cells.get("clearing"));
    assertEquals(
        List.of(
            new EditorCells.Cell(at, EditorCells.Role.WRITE, "minecraft:stone"),
            new EditorCells.Cell(new Position(1, 0, 0), EditorCells.Role.CLEAR, "minecraft:air")),
        cells.get("extension"));
    assertFalse(cells.containsKey("refused"));
    assertEquals(List.of(), cells.get("empty"));
  }

  private static Site.Element row(String name, int line, String block, long from, long to) {
    return new Site.Element(
        name,
        new Place.Position("wall.ae", line, 1),
        new Box(new Position(from, 0, 4), new Position(to, 0, 4)),
        block,
        false);
  }

  @Test
  void cellsALaterElementInTheSameFileTakesCarryItsName() {
    var wall = row("wall", 1, "minecraft:stone", 2, 9);
    var doorway = row("doorway", 8, "minecraft:air", 5, 6);

    var cells =
        EditorCells.of(
            PlanData.site(wall, doorway),
            List.of(),
            PlanData.airChunk(),
            PlanData.registry(),
            FamilyDeclarations.NONE);

    for (var cell : cells.get("wall")) {
      boolean taken = cell.at().x() == 5 || cell.at().x() == 6;
      assertEquals(taken ? Optional.of("doorway") : Optional.empty(), cell.takenBy());
      assertEquals(EditorCells.Role.WRITE, cell.role());
      assertEquals("minecraft:stone", cell.block());
    }
    assertEquals(8, cells.get("wall").size());
    assertTrue(cells.get("doorway").stream().allMatch(cell -> cell.takenBy().isEmpty()));
  }

  @Test
  void anElementWithAnInvalidStateThatAnotherTakesStillGivesCells() {
    var tuft =
        new Site.Element(
            "tuft",
            new Place.Position("wall.ae", 1, 1),
            new Box(new Position(0, 0, 0), new Position(1, 0, 0)),
            "minecraft:tall_grass",
            false,
            new TreeMap<>(Map.of("half", "x".repeat(65))));
    var later = row("later", 5, "minecraft:stone", 1, 1);

    var cells =
        EditorCells.of(
            PlanData.site(tuft, later),
            List.of(),
            PlanData.airChunk(),
            PlanData.registry(),
            FamilyDeclarations.NONE);

    assertEquals(2, cells.get("tuft").size());
  }

  @Test
  void anElementWithAStateTheSyncProtocolRefusesStillGivesCells() {
    // A property value of 65 characters is no state, and building content from it would throw.
    var at = new Position(0, 0, 0);
    var tuft =
        new Site.Element(
            "tuft",
            new Place.Position("tuft.ae", 1, 7),
            new Box(at, at),
            "minecraft:tall_grass",
            false,
            new TreeMap<>(Map.of("half", "x".repeat(65))));

    var cells =
        EditorCells.of(
            PlanData.site(tuft),
            List.of(),
            PlanData.airChunk(),
            PlanData.registry(),
            FamilyDeclarations.NONE);

    assertTrue(cells.containsKey("tuft"));
  }
}

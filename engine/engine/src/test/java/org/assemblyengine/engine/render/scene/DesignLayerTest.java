package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.render.asset.SceneDetail;
import org.assemblyengine.engine.render.asset.SceneDrawings;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;

/// Pins the design layer: which run holds a cell, what a run is drawn as and with which mark, the
/// cells of a tile's columns in order, the ring of runs a tile's key covers, and a tile built over
/// the layer, where a flat cube hides nothing.
class DesignLayerTest {
  private static final String STONE = "minecraft:stone";

  private static DesignCells.Owned owned(
      long x, long y, long z, long length, DesignCells.Role role, boolean held, boolean inPlace) {
    String block = role == DesignCells.Role.CLEAR ? "minecraft:air" : STONE;
    return new DesignCells.Owned(x, y, z, length, role, block, Map.of(), "floor", held, inPlace);
  }

  private static DesignCells.Owned stone(long x, long y, long z, long length) {
    return owned(x, y, z, length, DesignCells.Role.WRITE, false, false);
  }

  private static DesignLayer layer(DesignCells.Run... runs) {
    return new DesignLayer(new DesignCells(List.of(runs)));
  }

  private static int mark(SceneItem item) {
    return item.mark();
  }

  @Test
  void aCellIsFoundInTheRunThatHoldsItAndNowhereElse() {
    // Runs in the order of y, then z, then x, so that the search meets the first, a middle and the
    // last of them.
    DesignLayer layer =
        layer(
            stone(3, 1, 2, 3),
            stone(9, 1, 2, 1),
            stone(0, 1, 5, 2),
            stone(-4, 2, 0, 2),
            stone(7, 9, 9, 4));

    for (int x : new int[] {3, 4, 5, 9}) {
      assertEquals(true, layer.at(x, 1, 2).isPresent(), "x " + x);
    }
    for (int x : new int[] {2, 6, 8, 10}) {
      assertEquals(Optional.empty(), layer.at(x, 1, 2), "x " + x);
    }

    assertEquals(true, layer.at(0, 1, 5).isPresent());
    assertEquals(true, layer.at(1, 1, 5).isPresent());
    assertEquals(Optional.empty(), layer.at(2, 1, 5));
    assertEquals(true, layer.at(-4, 2, 0).isPresent());
    assertEquals(true, layer.at(-3, 2, 0).isPresent());
    assertEquals(Optional.empty(), layer.at(-2, 2, 0));
    assertEquals(true, layer.at(10, 9, 9).isPresent());
    assertEquals(Optional.empty(), layer.at(11, 9, 9));
    assertEquals(Optional.empty(), layer.at(4, 1, 3));
    assertEquals(Optional.empty(), layer.at(4, 0, 2));
    assertEquals(Optional.empty(), layer.at(4, 2, 2));
  }

  @Test
  void aLayerWithNoRunHoldsNoCell() {
    assertEquals(Optional.empty(), layer().at(0, 0, 0));
  }

  @Test
  void aRunIsMarkedAndDrawnByWhyItsCellsAreInTheLayer() {
    DesignLayer layer =
        layer(
            stone(0, 0, 0, 1),
            owned(1, 0, 0, 1, DesignCells.Role.WRITE, false, true),
            owned(2, 0, 0, 1, DesignCells.Role.WRITE, true, false),
            owned(3, 0, 0, 1, DesignCells.Role.CLEAR, false, false),
            owned(4, 0, 0, 1, DesignCells.Role.CLEAR, false, true),
            owned(5, 0, 0, 1, DesignCells.Role.CLEAR, true, false),
            new DesignCells.Conflict(6, 0, 0, 1, List.of("a", "b")));

    var content = new SceneItem.Block(new Content.Plain(STONE, Map.of()), 0);
    assertEquals(
        new SceneItem.Block(content.content(), DesignLayer.WRITTEN), layer.at(0, 0, 0).get());
    assertEquals(
        new SceneItem.Block(content.content(), DesignLayer.IN_PLACE), layer.at(1, 0, 0).get());
    assertEquals(new SceneItem.Block(content.content(), DesignLayer.HELD), layer.at(2, 0, 0).get());
    assertEquals(new SceneItem.Flat(0x33CC66, DesignLayer.CLEARED), layer.at(3, 0, 0).get());
    // A clear in place is still a clear, and a held clear is held first.
    assertEquals(new SceneItem.Flat(0x33CC66, DesignLayer.CLEARED), layer.at(4, 0, 0).get());
    assertEquals(new SceneItem.Flat(0x33CC66, DesignLayer.HELD), layer.at(5, 0, 0).get());
    assertEquals(new SceneItem.Flat(0xE53935, DesignLayer.CONFLICT), layer.at(6, 0, 0).get());
  }

  @Test
  void theMarksAreTheNumbersTheContractGives() {
    assertEquals(1, DesignLayer.WRITTEN);
    assertEquals(2, DesignLayer.IN_PLACE);
    assertEquals(3, DesignLayer.HELD);
    assertEquals(4, DesignLayer.CLEARED);
    assertEquals(5, DesignLayer.CONFLICT);
    assertEquals(0x33CC66, DesignLayer.CLEAR_TINT);
    assertEquals(0xE53935, DesignLayer.CONFLICT_TINT);
  }

  /// Visits the cells of a tile as `x y z` in the order given.
  private static List<String> visited(DesignLayer layer, int tx, int tz) {
    var cells = new ArrayList<String>();
    layer.cells(tx, tz, (x, y, z, item) -> cells.add(x + " " + y + " " + z + " " + mark(item)));
    return cells;
  }

  @Test
  void aTileGetsTheCellsOfItsColumnsInAscendingYThenZThenXAndARunContinuesInTheNextTile() {
    DesignLayer layer =
        layer(
            stone(62, 0, 1, 4),
            owned(1, 0, 3, 1, DesignCells.Role.WRITE, true, false),
            stone(-3, 1, 0, 6),
            stone(5, 1, 0, 1));

    assertEquals(
        List.of("62 0 1 1", "63 0 1 1", "1 0 3 3", "0 1 0 1", "1 1 0 1", "2 1 0 1", "5 1 0 1"),
        visited(layer, 0, 0));
    assertEquals(List.of("64 0 1 1", "65 0 1 1"), visited(layer, 1, 0));
    assertEquals(List.of("-3 1 0 1", "-2 1 0 1", "-1 1 0 1"), visited(layer, -1, 0));
    assertEquals(List.of(), visited(layer, 0, 1));
    assertEquals(List.of(), visited(layer, 0, -1));
  }

  @Test
  void theRingCoversTheColumnsOfATileAndOneCellAroundThemAtEveryY() {
    var cells =
        new DesignCells(
            List.of(
                stone(63, -500, 63, 1),
                stone(64, 0, 64, 1),
                stone(63, 0, 63, 1),
                stone(62, 0, 63, 1),
                stone(63, 2000, 63, 1),
                stone(128, 0, 70, 1),
                stone(129, 0, 70, 1),
                stone(130, 0, 70, 1),
                stone(70, 0, 128, 1),
                stone(70, 0, 129, 1),
                stone(70, 0, 62, 1)));

    // The tile (1, 1) has the columns 64 to 127, and the ring the cells 63 to 128.
    DesignCells ring = DesignLayer.ring(cells, 1, 1);

    assertEquals(
        List.of(
            stone(63, -500, 63, 1),
            stone(64, 0, 64, 1),
            stone(63, 0, 63, 1),
            stone(63, 2000, 63, 1),
            stone(128, 0, 70, 1),
            stone(70, 0, 128, 1)),
        ring.runs());
  }

  @Test
  void theRingOfATileWithNegativeCoordinatesStartsOneCellBeforeItsFirstColumn() {
    var cells =
        new DesignCells(
            List.of(
                stone(-65, 0, -1, 1),
                stone(-66, 0, -1, 1),
                stone(0, 0, 0, 1),
                stone(1, 0, 0, 1),
                stone(0, 0, 1, 1)));

    // The tile (-1, -1) has the columns -64 to -1, and the ring the cells -65 to 0.
    assertEquals(
        List.of(stone(-65, 0, -1, 1), stone(0, 0, 0, 1)), DesignLayer.ring(cells, -1, -1).runs());
  }

  @Test
  void aFlatCubeHidesNothingSoAStoneBesideItKeepsItsFaceAndItLosesOnlyTheFaceTheStoneCovers() {
    // No archive, so a stone is the fallback cube, which hides every side.
    var tiles = new SceneTiles(new SceneDrawings(Map.of()));
    DesignLayer layer =
        layer(stone(0, 0, 0, 1), owned(1, 0, 0, 1, DesignCells.Role.CLEAR, false, false));

    TileQuads built = tiles.build(layer, 0, 0, SceneDetail.EVERY_QUAD);

    var quads = assertInstanceOf(TileQuads.Built.class, built);
    // The stone keeps its six faces, and the clear cube five.
    assertEquals(11, quads.count());
    for (int i = 0; i < 6; i++) {
      assertEquals(DesignLayer.WRITTEN, quads.mark(i), "quad " + i);
    }
    for (int i = 6; i < 11; i++) {
      assertEquals(DesignLayer.CLEARED, quads.mark(i), "quad " + i);
      assertEquals(0x33CC66, quads.tint(i), "quad " + i);
    }
  }
}

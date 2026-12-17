package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.Test;

/// Pins how regions are read and cut into tiles: the grid is anchored at the origin and cuts by
/// floor division, tiles come in key order, regions that share one chunk are refused and regions
/// that share an edge are not, and the bound on the tiles is counted and not cut.
class RegionTilesTest {
  @Test
  void aRegionIsFourWholeNumbersWithNoPlusNoLeadingZeroAndAMinusOnTheFirstTwoOnly() {
    assertEquals(Optional.of(new Region(-3, 0, 4, 5)), Region.read("-3,0,4,5"));
    assertEquals(Optional.empty(), Region.read("+3,0,4,5"));
    assertEquals(Optional.empty(), Region.read("03,0,4,5"));
    assertEquals(Optional.empty(), Region.read("-0,0,4,5"));
    assertEquals(Optional.empty(), Region.read("3,0,-4,5"));
    assertEquals(Optional.empty(), Region.read("3,0,0,5"));
    assertEquals(Optional.empty(), Region.read("3,0,4"));
    assertEquals(Optional.empty(), Region.read("3,0,4,5,6"));
    assertEquals(Optional.empty(), Region.read("3, 0,4,5"));
    assertEquals(Optional.empty(), Region.read("3,0,4,5.0"));
  }

  @Test
  void everyChunkOfARegionIsWithinTheRangeOfAWorld() {
    assertTrue(Region.read("-1875000,-1875000,1,1").isPresent());
    assertTrue(Region.read("1875000,1875000,1,1").isPresent());
    assertTrue(Region.read("-1875000,0,3750001,1").isPresent());
    assertEquals(Optional.empty(), Region.read("-1875001,0,1,1"));
    assertEquals(Optional.empty(), Region.read("0,-1875001,1,1"));
    assertEquals(Optional.empty(), Region.read("1875000,0,2,1"));
    assertEquals(Optional.empty(), Region.read("0,1875000,1,2"));
    assertEquals(Optional.empty(), Region.read("0,0,12345678,1"));
  }

  @Test
  void theGridIsCutByFloorDivisionAtTheOriginSoNegativeChunksFallInTheirOwnCells() {
    List<Snapshot.Area> tiles = RegionTiles.cut(List.of(new Region(-1, -1, 2, 2)));

    assertEquals(
        List.of(
            new Snapshot.Area(-1, -1, 1, 1),
            new Snapshot.Area(0, -1, 1, 1),
            new Snapshot.Area(-1, 0, 1, 1),
            new Snapshot.Area(0, 0, 1, 1)),
        tiles);
  }

  @Test
  void aTileIsTheBoxOfTheChunksARegionSharesWithACellAndTheCutIsAtMultiplesOf32() {
    List<Snapshot.Area> tiles = RegionTiles.cut(List.of(new Region(30, 30, 4, 34)));

    assertEquals(
        List.of(
            new Snapshot.Area(30, 30, 2, 2),
            new Snapshot.Area(32, 30, 2, 2),
            new Snapshot.Area(30, 32, 2, 32),
            new Snapshot.Area(32, 32, 2, 32)),
        tiles);
  }

  @Test
  void aRegionThatEndsOnTheLastChunkOfACellStaysInIt() {
    assertEquals(
        List.of(new Snapshot.Area(0, 0, 32, 32)),
        RegionTiles.cut(List.of(new Region(0, 0, 32, 32))));
    assertEquals(2, RegionTiles.cut(List.of(new Region(0, 0, 33, 1))).size());
  }

  @Test
  void tilesComeInKeyOrderByZThenXWhateverTheOrderOfTheRegions() {
    List<Snapshot.Area> tiles =
        RegionTiles.cut(
            List.of(new Region(10, 40, 2, 2), new Region(50, 0, 2, 2), new Region(10, 0, 2, 2)));

    assertEquals(
        List.of(
            new Snapshot.Area(10, 0, 2, 2),
            new Snapshot.Area(50, 0, 2, 2),
            new Snapshot.Area(10, 40, 2, 2)),
        tiles);
  }

  @Test
  void twoRegionsInOneCellAreTwoTilesAndAreNeverJoined() {
    assertEquals(
        List.of(new Snapshot.Area(0, 0, 4, 1), new Snapshot.Area(0, 1, 4, 1)),
        RegionTiles.cut(List.of(new Region(0, 0, 4, 1), new Region(0, 1, 4, 1))));
  }

  @Test
  void regionsThatShareOneChunkOverlapAndRegionsThatShareAnEdgeDoNot() {
    assertFalse(RegionTiles.acceptable(List.of(new Region(0, 0, 4, 4), new Region(3, 3, 4, 4))));
    assertFalse(RegionTiles.acceptable(List.of(new Region(0, 0, 4, 4), new Region(3, 0, 4, 1))));
    assertFalse(RegionTiles.acceptable(List.of(new Region(0, 0, 4, 4), new Region(0, 3, 1, 4))));
    // The same pairs in the other order, which tell the later region's first chunk from the earlier
    // region's last.
    assertFalse(RegionTiles.acceptable(List.of(new Region(3, 0, 4, 1), new Region(0, 0, 4, 4))));
    assertFalse(RegionTiles.acceptable(List.of(new Region(0, 3, 1, 4), new Region(0, 0, 4, 4))));
    assertTrue(RegionTiles.acceptable(List.of(new Region(0, 0, 4, 4), new Region(4, 0, 4, 4))));
    assertTrue(RegionTiles.acceptable(List.of(new Region(0, 0, 4, 4), new Region(0, 4, 4, 4))));
    assertFalse(RegionTiles.acceptable(List.of(new Region(0, 0, 2, 2), new Region(0, 0, 2, 2))));
    // An overlap of the first and the third region, with a region between them that overlaps
    // neither.
    assertFalse(
        RegionTiles.acceptable(
            List.of(new Region(0, 0, 4, 4), new Region(10, 10, 1, 1), new Region(2, 2, 4, 4))));
  }

  @Test
  void theBoundOnTilesIsCountedFromTheRegionsAndNeverCut() {
    // 64 by 64 cells of the grid is 4,096 tiles, and one more region of one chunk makes 4,097.
    assertTrue(RegionTiles.acceptable(List.of(new Region(0, 0, 2048, 2048))));
    assertFalse(
        RegionTiles.acceptable(List.of(new Region(0, 0, 2048, 2048), new Region(3000, 0, 1, 1))));
    // The same size of square, laid across the grid, crosses 65 cells on each side.
    assertFalse(RegionTiles.acceptable(List.of(new Region(16, 16, 2048, 2048))));
    // A region of the whole world is refused by counting, which does not cut it.
    assertFalse(
        RegionTiles.acceptable(List.of(new Region(-1_875_000, -1_875_000, 3_750_001, 3_750_001))));
    // 65,536 by 65,536 cells of the grid is 2^32 tiles, which a count held in an int would wrap to
    // none.
    var wrapping = new Region(-1_048_576, -1_048_576, 2_097_152, 2_097_152);
    assertFalse(RegionTiles.acceptable(List.of(wrapping)));
    assertEquals(1L << 32, RegionTiles.count(List.of(wrapping)));
    assertEquals(4_096, RegionTiles.count(List.of(new Region(0, 0, 2048, 2048))));
    assertEquals(4_225, RegionTiles.count(List.of(new Region(16, 16, 2048, 2048))));
  }

  @Test
  void theRequestIsTheBoxesInOrderAsCanonicalJsonWithTheDimension() {
    byte[] body = RegionTiles.request("minecraft:the_end", List.of(new Snapshot.Area(2, 1, 3, 4)));

    assertEquals(
        "{\"boxes\":[{\"count_x\":3,\"count_z\":4,\"cx\":2,\"cz\":1}],\"dimension\":\"minecraft:the_end\"}",
        new String(body, StandardCharsets.UTF_8));
  }
}

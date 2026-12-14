package org.assemblyengine.engine.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// Pins the path of a chunk file, which names the dimension, the region and the chunk of its
/// records, and the dimensions that can be directories of the index.
class ChunkTest {
  @Test
  void namesTheChunkAndItsRegionByTheFloorOfTheCellsCoordinates() {
    Chunk chunk = Chunk.of("minecraft:overworld", new Position(-1, 70, 513));

    assertEquals(new Chunk("minecraft:overworld", -1, 32), chunk);
    assertEquals("minecraft/overworld/r.-1.1/c.-1.32.own", chunk.path());
    assertTrue(chunk.holds(new Position(-16, -64, 512)));
    assertFalse(chunk.holds(new Position(0, 70, 513)));
  }

  @Test
  void writesADimensionWithAPathOfSeveralSegmentsAsThatManyDirectories() {
    Chunk chunk = Chunk.of("mod:deep/caves", new Position(0, 0, 0));

    assertEquals("mod/deep/caves/r.0.0/c.0.0.own", chunk.path());
    assertEquals(Optional.of(chunk), Chunk.parse(chunk.path()));
  }

  @Test
  void parsesExactlyThePathThatItsChunksFileHas() {
    assertEquals(
        Optional.of(new Chunk("minecraft:the_nether", -33, 5)),
        Chunk.parse("minecraft/the_nether/r.-2.0/c.-33.5.own"));

    for (String path :
        List.of(
            // Another region than the chunk's, an integer not in its shortest form, `-0`.
            "minecraft/overworld/r.1.0/c.0.0.own",
            "minecraft/overworld/r.0.0/c.01.0.own",
            "minecraft/overworld/r.0.0/c.-0.0.own",
            // No dimension path, another ending, a segment that leads out of `index/`.
            "minecraft/r.0.0/c.0.0.own",
            "minecraft/overworld/r.0.0/c.0.0.own.gz",
            "minecraft/../r.0.0/c.0.0.own",
            "../overworld/r.0.0/c.0.0.own",
            "minecraft/a//b/r.0.0/c.0.0.own",
            "minecraft/./r.0.0/c.0.0.own")) {
      assertEquals(Optional.empty(), Chunk.parse(path), path);
    }
  }

  @Test
  void refusesADimensionAsDirectoriesWhenASegmentIsEmptyOrADotSegment() {
    assertTrue(Chunk.directories("minecraft:overworld"));
    assertTrue(Chunk.directories("mod.name:a.b/c..d"));

    for (String dimension :
        List.of(
            ".:overworld",
            "..:overworld",
            "minecraft:.",
            "minecraft:..",
            "minecraft:a/../b",
            "minecraft:a/./b",
            "minecraft:a//b",
            "minecraft:a/",
            "minecraft:/a")) {
      assertFalse(Chunk.directories(dimension), dimension);
    }
  }
}

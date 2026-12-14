package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/// Pins the game's entity storage query for entities whose position is far from a cell they
/// overlap.
@ExtendWith(GameBootstrap.class)
class EntitySectionLookupTest {
  /// An entity of the game's entity storage, with a position and a box of its own.
  private static final class Stored implements EntityAccess {
    private final Vec3 position;
    private final AABB box;

    Stored(Vec3 position, AABB box) {
      this.position = position;
      this.box = box;
    }

    @Override
    public int getId() {
      return 0;
    }

    @Override
    public UUID getUUID() {
      return new UUID(0, 0);
    }

    @Override
    public BlockPos blockPosition() {
      return BlockPos.containing(position);
    }

    @Override
    public AABB getBoundingBox() {
      return box;
    }

    @Override
    public void setLevelCallback(EntityInLevelCallback callback) {}

    @Override
    public Stream<Stored> getSelfAndPassengers() {
      return Stream.of(this);
    }

    @Override
    public Stream<Stored> getPassengersAndSelf() {
      return Stream.of(this);
    }

    @Override
    public void setRemoved(Entity.RemovalReason reason) {}

    @Override
    public boolean shouldBeSaved() {
      return false;
    }

    @Override
    public boolean isAlwaysTicking() {
      return false;
    }
  }

  /// The entities the game's storage gives for a box, each stored in the section of its position.
  private static List<Stored> foundIn(AABB search, Stored entity) {
    var storage = new EntitySectionStorage<Stored>(Stored.class, section -> Visibility.TRACKED);
    storage.getOrCreateSection(SectionPos.asLong(entity.blockPosition())).add(entity);

    var found = new ArrayList<Stored>();
    storage.getEntities(search, AbortableIterationConsumer.forConsumer(found::add));

    return found;
  }

  /// The box of an entity 16 wide and 8 high, the size of `minecraft:ender_dragon`.
  private static AABB widestBoxAt(Vec3 position) {
    return new AABB(
        position.x - 8, position.y, position.z - 8, position.x + 8, position.y + 8, position.z + 8);
  }

  @Test
  void anEntity16WideOverACellIsFoundFromTheNeighborChunkEastOfIt() {
    // The cell is at x = 8 of chunk 0, the entity's position 8.5 east of it, the farthest a box 16
    // wide can be and still overlap it, in chunk 1. That is further than the 2 the game widens its
    // section search by, so only a search box 5 or more past the cell reaches it.
    var cell = new BlockPos(8, 64, 8);
    var position = new Vec3(16.5, 64, 8.5);
    var entity = new Stored(position, widestBoxAt(position));

    assertTrue(entity.getBoundingBox().intersects(new AABB(cell)));

    assertEquals(
        List.of(entity), foundIn(Relocation.searchBox(new RelocationTest.Terrain(), cell), entity));
    assertEquals(List.of(), foundIn(new AABB(cell), entity));
  }

  @Test
  void anEntity16WideOverACellIsFoundFromTheNeighborChunkNorthOfIt() {
    // The cell is at z = 7 of chunk 0, the entity's position 7.5 north of it, the farthest a box 16
    // wide can be and still overlap it, in chunk [0, -1]. Only a search box 6 or more before the
    // cell reaches it.
    var cell = new BlockPos(8, 64, 7);
    var position = new Vec3(8.5, 64, -0.5);
    var entity = new Stored(position, widestBoxAt(position));

    assertTrue(entity.getBoundingBox().intersects(new AABB(cell)));

    assertEquals(
        List.of(entity), foundIn(Relocation.searchBox(new RelocationTest.Terrain(), cell), entity));
    assertEquals(List.of(), foundIn(new AABB(cell), entity));
  }

  @Test
  void aTallEntityOverACellIsFoundFromASectionFarBelowIt() {
    // A box 40 high, standing at y = 30, in a section the game's search widened by 4 down misses.
    var cell = new BlockPos(8, 64, 8);
    var position = new Vec3(8.5, 30, 8.5);
    var entity = new Stored(position, new AABB(8.2, 30, 8.2, 8.8, 70, 8.8));

    assertTrue(entity.getBoundingBox().intersects(new AABB(cell)));

    assertEquals(
        List.of(entity), foundIn(Relocation.searchBox(new RelocationTest.Terrain(), cell), entity));
    assertEquals(List.of(), foundIn(new AABB(cell), entity));
  }

  @Test
  void aBoxThatHangsDownOverACellIsFoundFromTheSectionAboveIt() {
    // A painting 4 by 4 has its position at its center, so its box reaches 2 below it: from y =
    // 80.5, in the section above the cell's, down into the cell at y = 78.
    var cell = new BlockPos(8, 78, 8);
    var position = new Vec3(8, 80.5, 8.03125);
    var entity = new Stored(position, new AABB(6, 78.5, 8, 10, 82.5, 8.0625));

    assertTrue(entity.getBoundingBox().intersects(new AABB(cell)));

    assertEquals(
        List.of(entity), foundIn(Relocation.searchBox(new RelocationTest.Terrain(), cell), entity));
    assertEquals(List.of(), foundIn(new AABB(cell), entity));
  }
}

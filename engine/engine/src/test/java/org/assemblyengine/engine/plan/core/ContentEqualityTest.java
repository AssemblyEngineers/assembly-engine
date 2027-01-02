package org.assemblyengine.engine.plan.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.plan.compose.PlanCell.Air;
import org.assemblyengine.engine.plan.core.ContentEquality.GameChange;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
import org.junit.jupiter.api.Test;

/// Pins `ContentEquality`, which the planner, the re-read of `confirm` cells, the check, fidelity
/// sampling and the index diff compare content with.
class ContentEqualityTest {
  // The empty `Items` list, as the base64 of an NBT compound.
  private static final String EMPTY_ITEMS = "CgAACQAFSXRlbXMAAAAAAAA=";
  // Valid base64 that is no NBT compound.
  private static final String NOT_NBT = "AAAA";
  private static final Equality NO_MASKS = new Equality(Map.of());

  private static Content chest(String payload) {
    return new Content.WithPayload("minecraft:chest", Map.of("facing", "north"), payload);
  }

  private static Content bare() {
    return new Content.Plain("minecraft:chest", Map.of("facing", "north"));
  }

  @Test
  void allThreeSoilsAgreeIncludingSnowyChanges() {
    List<Content> soils =
        List.of(
            new Content.Plain("minecraft:dirt", Map.of()),
            new Content.Plain("minecraft:grass_block", Map.of("snowy", "false")),
            new Content.Plain("minecraft:grass_block", Map.of("snowy", "true")),
            new Content.Plain("minecraft:mycelium", Map.of("snowy", "false")));
    for (var found : soils) {
      for (var wanted : soils) {
        assertEquals(
            found.equals(wanted) ? GameChange.NONE : GameChange.SOIL,
            ContentEquality.gameChange(found, wanted));
        assertTrue(ContentEquality.equal(NO_MASKS, found, wanted));
        assertTrue(ContentEquality.holds(NO_MASKS, found, wanted, Air.EXACT));
      }
    }
    var dirt = soils.getFirst();
    for (var other :
        List.of(
            new Content.Plain("minecraft:stone", Map.of()),
            new Content.Plain("minecraft:podzol", Map.of("snowy", "false")),
            new Content.Plain("minecraft:dirt", Map.of("level", "1")),
            new Content.WithPayload("minecraft:dirt", Map.of(), EMPTY_ITEMS))) {
      assertEquals(GameChange.NONE, ContentEquality.gameChange(other, dirt));
      assertFalse(ContentEquality.holds(NO_MASKS, other, dirt, Air.EXACT));
    }
  }

  @Test
  void onlyLeafDistanceMayChange() {
    var wanted = leaves("1", "true", "false");
    var found = leaves("7", "true", "false");
    assertEquals(GameChange.NONE, ContentEquality.gameChange(wanted, wanted));
    assertEquals(GameChange.LEAVES, ContentEquality.gameChange(found, wanted));
    assertEquals(GameChange.LEAVES, ContentEquality.gameChange(wanted, found));
    assertTrue(ContentEquality.equal(NO_MASKS, found, wanted));
    assertTrue(ContentEquality.holds(NO_MASKS, found, wanted, Air.EXACT));
    assertFalse(ContentEquality.matchesMasks(NO_MASKS, found, wanted));

    for (var other :
        List.of(
            leaves("7", "false", "false"),
            leaves("7", "true", "true"),
            new Content.Plain("minecraft:birch_leaves", found.properties()),
            new Content.Plain("minecraft:oak_leaves", Map.of("distance", "7")),
            new Content.WithPayload("minecraft:oak_leaves", found.properties(), EMPTY_ITEMS))) {
      assertEquals(GameChange.NONE, ContentEquality.gameChange(other, wanted));
      assertFalse(ContentEquality.holds(NO_MASKS, other, wanted, Air.RUNNING_WATER));
    }
    for (var block : List.of("minecraft:scaffolding", "example:oak_leaves")) {
      var first = new Content.Plain(block, wanted.properties());
      var second = new Content.Plain(block, found.properties());
      assertFalse(ContentEquality.equal(NO_MASKS, first, second));
    }
  }

  private static Content leaves(String distance, String persistent, String waterlogged) {
    return new Content.Plain(
        "minecraft:oak_leaves",
        Map.of("distance", distance, "persistent", persistent, "waterlogged", waterlogged));
  }

  @Test
  void runningWaterOnlyHoldsAirInOneDirection() {
    var air = new Content.Plain("minecraft:air", Map.of());
    var water = new Content.Plain("minecraft:water", Map.of("level", "8"));
    var source = new Content.Plain("minecraft:water", Map.of("level", "0"));
    var unknown = new Content.Plain("minecraft:water", Map.of());
    var lava = new Content.Plain("minecraft:lava", Map.of("level", "8"));
    var rule = Air.RUNNING_WATER;
    assertTrue(ContentEquality.holds(NO_MASKS, water, air, rule));
    assertFalse(ContentEquality.holds(NO_MASKS, air, water, rule));
    assertFalse(ContentEquality.holds(NO_MASKS, water, source, rule));
    assertFalse(ContentEquality.holds(NO_MASKS, unknown, air, rule));
    assertFalse(ContentEquality.holds(NO_MASKS, lava, air, rule));
    assertFalse(ContentEquality.holds(NO_MASKS, water, air, Air.EXACT));
  }

  @Test
  void aPayloadThatIsNotNbtDiffersFromOneThatIs() {
    assertFalse(ContentEquality.equal(NO_MASKS, chest(NOT_NBT), chest(EMPTY_ITEMS)));
    assertFalse(ContentEquality.equal(NO_MASKS, chest(EMPTY_ITEMS), chest(NOT_NBT)));
  }

  @Test
  void aPayloadThatIsNotNbtEqualsNoPayload() {
    assertTrue(ContentEquality.equal(NO_MASKS, chest(NOT_NBT), bare()));
    assertTrue(ContentEquality.equal(NO_MASKS, bare(), chest(NOT_NBT)));
  }

  @Test
  void aPayloadThatIsNotNbtDiffersFromOneThatIsUnderAMaskOfFields() {
    var masks =
        new Equality(
            Map.of("minecraft:chest", new Mask(List.of(), List.of(List.of("Items")), List.of())));

    assertFalse(ContentEquality.equal(masks, chest(NOT_NBT), chest(EMPTY_ITEMS)));
  }

  @Test
  void payloadsThatAreNbtAndTheSameAreEqual() {
    assertTrue(ContentEquality.equal(NO_MASKS, chest(EMPTY_ITEMS), chest(EMPTY_ITEMS)));
  }
}

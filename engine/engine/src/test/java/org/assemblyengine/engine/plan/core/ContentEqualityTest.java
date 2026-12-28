package org.assemblyengine.engine.plan.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.plan.compose.PlanCell.Air;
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

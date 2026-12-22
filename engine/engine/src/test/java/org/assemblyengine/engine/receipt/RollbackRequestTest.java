package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.sync.protocol.Mask;
import org.junit.jupiter.api.Test;

/// Pins what a reader holds a rollback request's masks to when it has no block pack data: the masks
/// of the request it undoes, each with at most one property added after its own, and at most two
/// for a block that the apply writes over itself and the rollback does not.
class RollbackRequestTest {
  private static final Mask WALL =
      new Mask(List.of("east", "north", "south", "west"), List.of(), List.of());
  private static final Mask WALL_WITH_POST =
      new Mask(List.of("east", "north", "south", "west", "up"), List.of(), List.of());
  private static final Mask WALL_WITH_TWO =
      new Mask(
          List.of("east", "north", "south", "west", "up", "waterlogged"), List.of(), List.of());
  private static final Mask CHEST = new Mask(List.of(), List.of(List.of("Items")), List.of());

  private static Map<String, Mask> masks(Mask wall) {
    return Map.of("minecraft:cobblestone_wall", wall, "minecraft:chest", CHEST);
  }

  private static boolean follows(Map<String, Mask> rollback, Map<String, Mask> applied) {
    return RollbackRequest.follow(rollback, applied, Set.of());
  }

  @Test
  void acceptsTheMasksOfTheNamedRequest() {
    assertTrue(follows(masks(WALL), masks(WALL)));
  }

  @Test
  void acceptsAMaskThatAddsOnePropertyAfterTheOnesTheNamedMaskHas() {
    assertTrue(follows(masks(WALL_WITH_POST), masks(WALL)));
  }

  @Test
  void refusesAMaskThatTakesAPropertyAway() {
    assertFalse(follows(masks(WALL), masks(WALL_WITH_POST)));
  }

  @Test
  void refusesAMaskThatAddsTwoProperties() {
    assertFalse(follows(masks(WALL_WITH_TWO), masks(WALL)));
  }

  @Test
  void acceptsTwoAddedPropertiesOnlyForABlockTheRollbackNoLongerWritesOverItself() {
    var three =
        new Mask(
            List.of("east", "north", "south", "west", "up", "waterlogged", "shape"),
            List.of(),
            List.of());
    Set<String> reopened = Set.of("minecraft:cobblestone_wall");

    assertTrue(RollbackRequest.follow(masks(WALL_WITH_TWO), masks(WALL), reopened));
    assertFalse(RollbackRequest.follow(masks(three), masks(WALL), reopened));
    assertFalse(
        RollbackRequest.follow(masks(WALL_WITH_TWO), masks(WALL), Set.of("minecraft:chest")));
  }

  @Test
  void refusesAMaskThatAddsAPropertyBeforeTheOnesTheNamedMaskHas() {
    var before = new Mask(List.of("up", "east", "north", "south", "west"), List.of(), List.of());

    assertFalse(follows(masks(before), masks(WALL)));
  }

  @Test
  void refusesAMaskThatChangesItsFieldsOrItsTransitions() {
    var fields = new Mask(WALL_WITH_POST.properties(), List.of(List.of("Items")), List.of());
    var transitions =
        new Mask(WALL_WITH_POST.properties(), List.of(), List.of("minecraft:cobblestone_wall"));

    assertFalse(follows(masks(fields), masks(WALL)));
    assertFalse(follows(masks(transitions), masks(WALL)));
  }

  @Test
  void refusesMasksForOtherBlocksThanTheNamedRequestHas() {
    assertFalse(follows(Map.of("minecraft:cobblestone_wall", WALL), masks(WALL)));
    assertFalse(
        follows(
            Map.of("minecraft:cobblestone_wall", WALL, "minecraft:torch", WALL),
            Map.of("minecraft:cobblestone_wall", WALL)));
  }
}

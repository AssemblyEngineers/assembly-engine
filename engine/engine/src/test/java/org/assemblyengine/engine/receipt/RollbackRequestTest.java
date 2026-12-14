package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.protocol.Mask;
import org.junit.jupiter.api.Test;

/// Pins what a reader holds a rollback request's masks to when it has no block pack data: the masks
/// of the request it undoes, each with at most one property added after its own.
class RollbackRequestTest {
  private static final Mask WALL =
      new Mask(List.of("east", "north", "south", "west"), List.of(), List.of());
  private static final Mask WALL_WITH_POST =
      new Mask(List.of("east", "north", "south", "west", "up"), List.of(), List.of());
  private static final Mask CHEST = new Mask(List.of(), List.of(List.of("Items")), List.of());

  private static Map<String, Mask> masks(Mask wall) {
    return Map.of("minecraft:cobblestone_wall", wall, "minecraft:chest", CHEST);
  }

  @Test
  void acceptsTheMasksOfTheNamedRequest() {
    assertTrue(RollbackRequest.follow(masks(WALL), masks(WALL)));
  }

  @Test
  void acceptsAMaskThatAddsOnePropertyAfterTheOnesTheNamedMaskHas() {
    assertTrue(RollbackRequest.follow(masks(WALL_WITH_POST), masks(WALL)));
  }

  @Test
  void refusesAMaskThatTakesAPropertyAway() {
    assertFalse(RollbackRequest.follow(masks(WALL), masks(WALL_WITH_POST)));
  }

  @Test
  void refusesAMaskThatAddsTwoProperties() {
    var two =
        new Mask(
            List.of("east", "north", "south", "west", "up", "waterlogged"), List.of(), List.of());

    assertFalse(RollbackRequest.follow(masks(two), masks(WALL)));
  }

  @Test
  void refusesAMaskThatAddsAPropertyBeforeTheOnesTheNamedMaskHas() {
    var before = new Mask(List.of("up", "east", "north", "south", "west"), List.of(), List.of());

    assertFalse(RollbackRequest.follow(masks(before), masks(WALL)));
  }

  @Test
  void refusesAMaskThatChangesItsFieldsOrItsTransitions() {
    var fields = new Mask(WALL_WITH_POST.properties(), List.of(List.of("Items")), List.of());
    var transitions =
        new Mask(WALL_WITH_POST.properties(), List.of(), List.of("minecraft:cobblestone_wall"));

    assertFalse(RollbackRequest.follow(masks(fields), masks(WALL)));
    assertFalse(RollbackRequest.follow(masks(transitions), masks(WALL)));
  }

  @Test
  void refusesMasksForOtherBlocksThanTheNamedRequestHas() {
    assertFalse(RollbackRequest.follow(Map.of("minecraft:cobblestone_wall", WALL), masks(WALL)));
    assertFalse(
        RollbackRequest.follow(
            Map.of("minecraft:cobblestone_wall", WALL, "minecraft:torch", WALL),
            Map.of("minecraft:cobblestone_wall", WALL)));
  }
}

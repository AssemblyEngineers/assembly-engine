package org.assemblyengine.sync.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/// Pins when two contents are the same and what a write keeps of the cell it replaces, with the
/// masks of the blocks involved.
class EqualityTest {
  private static final Mask GRASS =
      new Mask(List.of("snowy"), List.of(), List.of("minecraft:dirt"));
  private static final Mask DIRT = new Mask(List.of(), List.of(), List.of("minecraft:grass_block"));
  private static final Map<String, Mask> DIRT_AND_GRASS =
      Map.of("minecraft:dirt", DIRT, "minecraft:grass_block", GRASS);

  private static Content chest(String block, EqualityFixtures.Payload payload) {
    return new Content.WithPayload(block, Map.of(), payload.build());
  }

  /// The contract's own example.
  @Test
  void dirtEqualsGrassWhenEachListsTheOtherAndTheGameOwnsSnowy() {
    var equality = new Equality(DIRT_AND_GRASS);

    assertTrue(equality.matches(EqualityFixtures.DIRT, EqualityFixtures.grass("false")));
    assertTrue(equality.matches(EqualityFixtures.grass("true"), EqualityFixtures.DIRT));
  }

  /// Two different blocks are equal only when each block's mask lists the other.
  @Test
  void differentBlocksAreNotEqualWithoutTransitionsInBothMasks() {
    var none = new Equality(Map.of());
    var oneWay =
        new Equality(
            Map.of(
                "minecraft:grass_block",
                GRASS,
                "minecraft:dirt",
                new Mask(List.of(), List.of(), List.of())));

    assertFalse(none.matches(EqualityFixtures.DIRT, EqualityFixtures.grass("false")));
    assertFalse(oneWay.matches(EqualityFixtures.DIRT, EqualityFixtures.grass("false")));
    assertFalse(oneWay.matches(EqualityFixtures.grass("false"), EqualityFixtures.DIRT));
  }

  /// Properties are equal once the masked ones are removed.
  @Test
  void anUnmaskedPropertyThatDiffersMakesTwoContentsDifferent() {
    var equality = new Equality(Map.of("minecraft:oak_stairs", EqualityFixtures.masking("facing")));

    assertTrue(
        equality.matches(
            EqualityFixtures.stairs("north", "top"), EqualityFixtures.stairs("east", "top")));
    assertFalse(
        equality.matches(
            EqualityFixtures.stairs("north", "top"), EqualityFixtures.stairs("north", "bottom")));
  }

  /// The mask is both blocks' masks together.
  @Test
  void aPropertyEitherMaskNamesIsIgnored() {
    // Grass names snowy; dirt names nothing and has no such property, so the property is only
    // hidden because the union of both masks counts.
    var equality = new Equality(DIRT_AND_GRASS);
    var snowy = new Content.Plain("minecraft:grass_block", Map.of("snowy", "true", "extra", "a"));
    var calm = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false", "extra", "a"));
    var other = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false", "extra", "b"));

    assertTrue(equality.matches(snowy, calm));
    assertFalse(equality.matches(snowy, other));
  }

  /// A predicted property is no difference between a cell and what is expected there, is one when
  /// the cell is to be written, and is written as the write gives it.
  @Test
  void aPredictedPropertyIsNoDifferenceToExpectedContentAndOneToAWrite() {
    var mask = new Mask(List.of("facing"), List.of(), List.of(), List.of("half"));
    var equality = new Equality(Map.of("minecraft:oak_stairs", mask));
    Content cell = EqualityFixtures.stairs("north", "bottom");
    Content write = EqualityFixtures.stairs("north", "top");

    assertTrue(equality.matches(cell, write));
    assertTrue(equality.needsWrite(cell, write));
    assertEquals(write, equality.carriedForward(cell, write));
    // An owned property alone calls for no write.
    assertFalse(equality.needsWrite(EqualityFixtures.stairs("east", "top"), write));
  }

  /// Two contents are equal only when neither has a payload, or both do.
  @Test
  void aPayloadAgainstNoPayloadIsNotEqual() {
    var equality = new Equality(Map.of());
    var empty = new EqualityFixtures.Payload();

    assertFalse(equality.matches(chest("minecraft:chest", empty), EqualityFixtures.STONE));
    assertFalse(
        equality.matches(
            chest("minecraft:chest", empty), new Content.Plain("minecraft:chest", Map.of())));
    assertTrue(equality.matches(chest("minecraft:chest", empty), chest("minecraft:chest", empty)));
  }

  /// Payloads are equal once the tags the mask's `fields` name are removed.
  @Test
  void payloadsAreEqualOnceTheMaskedTagsAreRemoved() {
    var mask = new Mask(List.of(), List.of(List.of("Lock"), List.of("pos", "x")), List.of());
    var equality = new Equality(Map.of("minecraft:chest", mask));
    var base = new EqualityFixtures.Payload().number("Items", 1).number("Lock", 1);
    var locked = new EqualityFixtures.Payload().number("Items", 1).number("Lock", 2);
    var placed =
        new EqualityFixtures.Payload()
            .number("Items", 1)
            .compound("pos", new EqualityFixtures.Payload().number("x", 4).number("y", 1));
    var moved =
        new EqualityFixtures.Payload()
            .number("Items", 1)
            .compound("pos", new EqualityFixtures.Payload().number("x", 9).number("y", 1));
    var lifted =
        new EqualityFixtures.Payload()
            .number("Items", 1)
            .compound("pos", new EqualityFixtures.Payload().number("x", 4).number("y", 2));
    var items = new EqualityFixtures.Payload().number("Items", 2).number("Lock", 1);

    assertTrue(equality.matches(chest("minecraft:chest", base), chest("minecraft:chest", locked)));
    assertTrue(equality.matches(chest("minecraft:chest", placed), chest("minecraft:chest", moved)));
    assertFalse(
        equality.matches(chest("minecraft:chest", placed), chest("minecraft:chest", lifted)));
    assertFalse(equality.matches(chest("minecraft:chest", base), chest("minecraft:chest", items)));
  }

  /// The tags removed are the union of the `fields` of both masks.
  @Test
  void theTagsOfBothMasksAreRemovedWhenTheBlocksTransitionToEachOther() {
    var chest = new Mask(List.of(), List.of(List.of("Loot")), List.of("minecraft:trapped_chest"));
    var trapped = new Mask(List.of(), List.of(List.of("Lock")), List.of("minecraft:chest"));
    var equality =
        new Equality(Map.of("minecraft:chest", chest, "minecraft:trapped_chest", trapped));
    var plain = new EqualityFixtures.Payload().number("Loot", 1).number("Lock", 1);
    var other = new EqualityFixtures.Payload().number("Loot", 2).number("Lock", 2);
    var lootOnly = new EqualityFixtures.Payload().number("Loot", 2).number("Lock", 1);

    assertTrue(
        equality.matches(chest("minecraft:chest", plain), chest("minecraft:trapped_chest", other)));
    // The same block on both sides uses that block's mask alone: Lock is not hidden.
    assertFalse(equality.matches(chest("minecraft:chest", plain), chest("minecraft:chest", other)));
    assertTrue(
        equality.matches(chest("minecraft:chest", plain), chest("minecraft:chest", lootOnly)));
  }

  /// A write over a cell that holds the same block keeps the cell's values of the properties the
  /// mask names.
  @Test
  void aWriteKeepsTheCellsValueOfTheMaskedPropertiesOfTheSameBlock() {
    var equality = new Equality(Map.of("minecraft:oak_stairs", EqualityFixtures.masking("facing")));

    Content written =
        equality.carriedForward(
            EqualityFixtures.stairs("east", "bottom"), EqualityFixtures.stairs("north", "top"));

    assertEquals(EqualityFixtures.stairs("east", "top"), written);
  }

  /// Only a cell that holds the same block keeps anything.
  @Test
  void aWriteOfAnotherBlockIsWrittenAsItIs() {
    var equality = new Equality(DIRT_AND_GRASS);

    Content written =
        equality.carriedForward(EqualityFixtures.grass("true"), EqualityFixtures.DIRT);

    assertEquals(EqualityFixtures.DIRT, written);
  }

  /// A masked property the cell lacks keeps the write's own value.
  @Test
  void aWriteKeepsItsOwnValueOfAMaskedPropertyTheCellLacks() {
    var equality = new Equality(Map.of("minecraft:oak_stairs", EqualityFixtures.masking("facing")));
    var bare = new Content.Plain("minecraft:oak_stairs", Map.of("half", "bottom"));

    Content written = equality.carriedForward(bare, EqualityFixtures.stairs("north", "top"));

    assertEquals(EqualityFixtures.stairs("north", "top"), written);
  }

  /// A write keeps the cell's values of the payload fields the mask names.
  @Test
  void aWriteKeepsTheCellsMaskedPayloadTagsAndTheWrittenOnesOtherwise() {
    var mask = new Mask(List.of(), List.of(List.of("Lock")), List.of());
    var equality = new Equality(Map.of("minecraft:chest", mask));
    var cell = new EqualityFixtures.Payload().number("Items", 1).number("Lock", 7);
    var write = new EqualityFixtures.Payload().number("Items", 2).number("Lock", 3);

    Content written =
        equality.carriedForward(chest("minecraft:chest", cell), chest("minecraft:chest", write));

    var expected = new EqualityFixtures.Payload().number("Items", 2).number("Lock", 7);

    assertEquals(chest("minecraft:chest", expected), written);
  }

  /// With no payload on the write or none on the cell, nothing is carried forward.
  @Test
  void aWriteWithoutAPayloadOrOverACellWithoutOneIsWrittenAsItIs() {
    var mask = new Mask(List.of(), List.of(List.of("Lock")), List.of());
    var equality = new Equality(Map.of("minecraft:chest", mask));
    var payload = chest("minecraft:chest", new EqualityFixtures.Payload().number("Lock", 1));
    var bare = new Content.Plain("minecraft:chest", Map.of());

    assertEquals(payload, equality.carriedForward(bare, payload));
    assertEquals(bare, equality.carriedForward(payload, bare));
  }
}

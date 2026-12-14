package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.junit.jupiter.api.Test;

/// Pins the check of a family's `merge` against the registry dump a plan holds.
class MergeCheckTest {
  private static final Registry DUMP =
      new Registry(
          "1.20.1",
          Map.of("minecraft", "1.20.1"),
          Map.of(
              "minecraft:oak_fence",
              block(
                  Map.of(
                      "north", List.of("true", "false"),
                      "east", List.of("false", "true"),
                      "waterlogged", List.of("true", "false")),
                  false),
              "minecraft:oak_stairs",
              block(
                  Map.of(
                      "facing", List.of("north", "south", "west", "east"),
                      "waterlogged", List.of("true", "false")),
                  false),
              "minecraft:chest",
              block(Map.of("waterlogged", List.of("true", "false")), true),
              "minecraft:odd",
              block(
                  Map.of(
                      "lit", List.of("true", "maybe"),
                      "wet", List.of("on", "off"),
                      "tri", List.of("true", "false", "maybe")),
                  false)));

  // A block whose properties have their first value as the default.
  private static Registry.Family block(Map<String, List<String>> properties, boolean entity) {
    var defaults = new TreeMap<String, String>();
    properties.forEach((name, values) -> defaults.put(name, values.getFirst()));
    return RegistryFixtures.family(
        new Registry.States(properties, defaults),
        entity ? RegistryFixtures.blockEntity() : RegistryFixtures.plain());
  }

  private static Family family(String block, String... merge) {
    var origin = new Family.Origin("fixture.pack", ".ae/components/" + "a".repeat(64) + ".jar");
    var declared = new Family.Declared("{}", "sha256:" + "0".repeat(64));
    var writes =
        new Family.Writes(
            Optional.empty(), new Mask(List.of(), List.of(), List.of()), List.of(merge), List.of());
    var behavior = new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false);
    return new Family(block, origin, declared, writes, behavior);
  }

  private static List<String> described(List<Family> families) {
    return ComponentRegistry.checkMerges(families, DUMP).stream()
        .map(finding -> {
          var named = (Finding.Named) finding;
          return named.code().text() + " " + named.cause().text() + " " + named.name();
        })
        .toList();
  }

  @Test
  void aMergeOfBooleanPropertiesOfTheBlockHoldsWhateverOrderTheDumpListsTheValuesIn() {
    // `east` lists `false` first and `north` lists `true` first.
    assertEquals(
        List.of(),
        described(List.of(family("minecraft:oak_fence", "east", "north", "waterlogged"))));
  }

  @Test
  void aPropertyTheBlockDoesNotHaveIsUnknown() {
    // A property the dump does not list for the block is unknown.
    assertEquals(
        List.of("AE5380 unknown_property minecraft:oak_fence"),
        described(List.of(family("minecraft:oak_fence", "north", "west"))));
  }

  @Test
  void aPropertyWhoseValuesAreNotExactlyTrueAndFalseIsNotBoolean() {
    // Four values, one value `true` and another not `false`, and two values that are neither.
    assertEquals(
        List.of("AE5380 not_boolean minecraft:oak_stairs"),
        described(List.of(family("minecraft:oak_stairs", "facing"))));
    assertEquals(
        List.of("AE5380 not_boolean minecraft:odd"),
        described(List.of(family("minecraft:odd", "lit", "wet"))));
    // `true` and `false` with a third value are not exactly `true` and `false`.
    assertEquals(
        List.of("AE5380 not_boolean minecraft:odd"),
        described(List.of(family("minecraft:odd", "tri"))));
  }

  @Test
  void aBlockWithABlockEntityCannotMergeAndGivesEachCauseThatHolds() {
    // One finding of each cause, however many properties break it.
    assertEquals(
        List.of("AE5380 block_entity minecraft:chest", "AE5380 unknown_property minecraft:chest"),
        described(List.of(family("minecraft:chest", "waterlogged", "type", "lit"))));
  }

  @Test
  void aFamilyWithNoMergeOrABlockTheDumpDoesNotListIsNotChecked() {
    // A family with no merge, or whose block the dump does not list, is not checked.
    assertEquals(
        List.of(),
        described(List.of(family("minecraft:chest"), family("mod:unlisted", "anything"))));
  }

  @Test
  void theFindingsAreInCodePointOrderOfTheirCausesAndBlocks() {
    // The findings are ordered by code, then cause, then place, then named part.
    assertEquals(
        List.of(
            "AE5380 not_boolean minecraft:oak_stairs",
            "AE5380 unknown_property minecraft:oak_fence",
            "AE5380 unknown_property minecraft:odd"),
        described(
            List.of(
                family("minecraft:oak_stairs", "facing"),
                family("minecraft:oak_fence", "up"),
                family("minecraft:odd", "up"))));
  }
}

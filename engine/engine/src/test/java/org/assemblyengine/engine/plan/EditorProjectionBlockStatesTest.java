package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.Test;

/// The block states the editor keeps from a registry dump.
class EditorProjectionBlockStatesTest {
  private static Registry.Family family(Map<String, List<String>> properties) {
    var defaults = new TreeMap<String, String>();
    properties.forEach((name, values) -> defaults.put(name, values.getFirst()));
    return new Registry.Family(
        "minecraft",
        new Registry.States(properties, defaults),
        new Registry.Traits(false, List.of(), List.of(), List.of(), false, false));
  }

  @Test
  void onlyBlocksWithPropertiesAreKeptAndTheirValuesKeepTheDumpOrder() {
    var door = Map.of("open", List.of("true", "false"), "facing", List.of("south", "north"));
    var registry =
        new Registry(
            "1.21.1",
            Map.of("minecraft", "1.21.1"),
            Map.of(
                "minecraft:stone", family(Map.of()),
                "minecraft:oak_door", family(door)));

    var states = EditorProjection.blockStates(registry);

    assertEquals(List.of("minecraft:oak_door"), List.copyOf(states.properties().keySet()));
    assertEquals(
        List.of("south", "north"), states.of("minecraft:oak_door").orElseThrow().get("facing"));
    assertEquals(
        List.of("true", "false"), states.of("minecraft:oak_door").orElseThrow().get("open"));
    assertEquals(java.util.Optional.empty(), states.of("minecraft:stone"));
    assertSame(
        registry.blocks().get("minecraft:oak_door").states().properties(),
        states.of("minecraft:oak_door").orElseThrow());
  }
}

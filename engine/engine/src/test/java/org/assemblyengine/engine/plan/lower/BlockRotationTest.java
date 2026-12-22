package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.junit.jupiter.api.Test;

/// Pins how a turn carries the sides of a block that the part does not set.
class BlockRotationTest {
  private static final String PANE = "test:pane";

  @Test
  void aSideLeftUnsetIsWrittenWhereTheDefaultOfTheSideItTurnsToSaysOtherwise() {
    // Only north is on by default, so each side has to be held against its own default.
    var values = List.of("true", "false");
    var states =
        new Registry.States(
            Map.of("north", values, "east", values, "south", values, "west", values),
            Map.of("north", "true", "east", "false", "south", "false", "west", "false"));
    var registry =
        new Registry(
            "1.20.1",
            Map.of("minecraft", "1.20.1", "test", "1"),
            Map.of(PANE, RegistryFixtures.family(states)));

    var turned = BlockRotation.block(new BlockState(PANE, Map.of()), 1, registry);

    assertEquals(Map.of("north", "false", "east", "true"), turned.block().properties());
  }
}

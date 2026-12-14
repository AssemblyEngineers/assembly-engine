package org.assemblyengine.sync.protocol;

import static org.assemblyengine.sync.protocol.Bodies.accepted;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/// Pins how registry traits describe sturdy faces, replaceability and connection exceptions.
class RegistryTraitsTest {
  // A state's sturdy faces are those of the first rule its properties match, and none when no rule
  // matches.
  @Test
  void aStatesSturdyFacesAreThoseOfTheRuleItsPropertiesMatch() {
    Registry registry = accepted(Registry.read(Bodies.bytes(Bodies.REGISTRY)));
    Registry.Traits slab = registry.blocks().get("minecraft:oak_slab").traits();

    assertEquals(List.of(Registry.Direction.UP), slab.sturdyFacesOf(Map.of("type", "top")));
    assertEquals(List.of(Registry.Direction.DOWN), slab.sturdyFacesOf(Map.of("type", "bottom")));
    assertEquals(
        List.of(Registry.Direction.values()), slab.sturdyFacesOf(Map.of("type", "double")));
    assertEquals(List.of(), slab.sturdyFacesOf(Map.of("type", "other")));
    assertEquals(
        List.of(), registry.blocks().get("minecraft:lantern").traits().sturdyFacesOf(Map.of()));
  }

  // A block is replaceable when its traits hold the flag, and the wire leaves the flag out of the
  // traits of a block that is not.
  @Test
  void aBlockIsReplaceableExactlyWhenItsTraitsHoldTheFlag() {
    Registry registry = accepted(Registry.read(Bodies.bytes(Bodies.REGISTRY)));

    assertTrue(registry.blocks().get("minecraft:tall_grass").traits().replaceable());
    assertFalse(registry.blocks().get("minecraft:grass_block").traits().replaceable());
    assertFalse(
        new Registry.Traits(false, List.of(), List.of(), List.of(), false, false).replaceable());

    assertEquals(
        Bodies.json("{\"block_entity\":false,\"replaceable\":true}"),
        new Registry.Traits(false, List.of(), List.of(), List.of(), true, false).toJson());
    assertEquals(
        Bodies.json("{\"block_entity\":false}"),
        new Registry.Traits(false, List.of(), List.of(), List.of(), false, false).toJson());
  }

  // A block is an exception for connection when its traits hold the flag, which the
  // sturdy faces it keeps do not change, and the wire leaves the flag out of the traits of a block
  // that is not.
  @Test
  void aBlockIsAnExceptionForConnectionExactlyWhenItsTraitsHoldTheFlag() {
    Registry registry = accepted(Registry.read(Bodies.bytes(Bodies.REGISTRY)));

    Registry.Traits pumpkin = registry.blocks().get("minecraft:pumpkin").traits();
    assertTrue(pumpkin.connectionException());
    assertFalse(pumpkin.replaceable());
    assertEquals(6, pumpkin.sturdyFacesOf(Map.of()).size());
    assertFalse(registry.blocks().get("minecraft:oak_slab").traits().connectionException());
    assertFalse(
        new Registry.Traits(false, List.of(), List.of(), List.of(), false, false)
            .connectionException());

    assertEquals(
        Bodies.json("{\"block_entity\":false,\"connection_exception\":true,\"replaceable\":true}"),
        new Registry.Traits(false, List.of(), List.of(), List.of(), true, true).toJson());
    assertEquals(
        Bodies.json("{\"block_entity\":false,\"connection_exception\":true}"),
        new Registry.Traits(false, List.of(), List.of(), List.of(), false, true).toJson());
  }
}

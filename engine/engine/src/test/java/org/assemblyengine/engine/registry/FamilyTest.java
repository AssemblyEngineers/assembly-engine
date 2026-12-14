package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.Physics;
import org.junit.jupiter.api.Test;

/// Pins what a block family reads back: each of the twelve things a block pack declares about a
/// block is read under its own name, a family copies the connections and the merge it is given, and
/// two families built from equal declarations are equal.
class FamilyTest {
  private static final Mask MASK = new Mask(List.of("power"), List.of(), List.of());
  private static final Connection POWER =
      new Connection(Registry.Direction.NORTH, "on", "off", List.of());
  private static final Connection WIRE =
      new Connection(Registry.Direction.SOUTH, "up", "down", List.of());
  private static final Physics PHYSICS = new Physics(Physics.Role.FALLS, Map.of());
  private static final Post POST = new Post("raised", "true", "false");

  private static Family family(List<String> merge, SortedMap<String, Connection> connections) {
    var origin = new Family.Origin("fixture.pack", "packs/fixture.jar");
    var declared = new Family.Declared("{\"mask\":{}}", "sha256:" + "a".repeat(64));
    var writes = new Family.Writes(Optional.of("payload"), MASK, merge, List.of());
    var behavior = new Family.Behavior(connections, Optional.of(PHYSICS), Optional.of(POST), true);
    return new Family("minecraft:lever", origin, declared, writes, behavior);
  }

  private static Family family() {
    return family(List.of("waterlogged"), new TreeMap<>());
  }

  @Test
  void eachDeclaredThingReadsBackUnderItsOwnName() {
    var connections = new TreeMap<String, Connection>();
    connections.put("power", POWER);

    Family family = family(List.of("waterlogged"), connections);

    assertEquals("minecraft:lever", family.block());
    assertEquals("fixture.pack", family.origin().component());
    assertEquals("{\"mask\":{}}", family.declared().declaration());
    assertEquals("sha256:" + "a".repeat(64), family.fingerprint());

    assertEquals(Optional.of("payload"), family.defaultPayload());
    assertEquals(MASK, family.mask());
    assertEquals(connections, family.connections());
    assertEquals(Optional.of(PHYSICS), family.physics());
    assertEquals(Optional.of(POST), family.post());
    assertEquals(true, family.raisesPost());
    assertEquals(List.of("waterlogged"), family.merge());

    assertEquals("packs/fixture.jar", family.origin().jar());
  }

  @Test
  void aFamilyWithNothingOptionalReadsBackEmptyAndFalse() {
    var origin = new Family.Origin("fixture.pack", "packs/fixture.jar");
    var declared = new Family.Declared("{}", "sha256:" + "b".repeat(64));
    var writes = new Family.Writes(Optional.empty(), MASK, List.of(), List.of());
    var behavior = new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false);
    var family = new Family("minecraft:stone", origin, declared, writes, behavior);

    assertEquals(Optional.empty(), family.defaultPayload());
    assertEquals(Optional.empty(), family.physics());
    assertEquals(Optional.empty(), family.post());
    assertEquals(false, family.raisesPost());
    assertEquals(List.of(), family.merge());
    assertEquals(new TreeMap<String, Connection>(), family.connections());
  }

  @Test
  void theConnectionsAreCopiedInCodePointOrder() {
    var given = new TreeMap<String, Connection>(Comparator.reverseOrder());
    given.put("a", POWER);
    given.put("b", WIRE);

    Family family = family(List.of(), given);
    given.put("c", POWER);

    assertEquals(List.of("a", "b"), new ArrayList<>(family.connections().keySet()));
    assertThrows(UnsupportedOperationException.class, () -> family.connections().put("c", POWER));
  }

  @Test
  void theMergeIsCopiedInTheOrderItIsGiven() {
    var given = new ArrayList<>(List.of("north", "east"));

    Family family = family(given, new TreeMap<>());
    given.add("south");

    assertEquals(List.of("north", "east"), family.merge());
    assertThrows(UnsupportedOperationException.class, () -> family.merge().add("south"));
  }

  @Test
  void twoFamiliesBuiltFromEqualDeclarationsAreEqual() {
    assertEquals(family(), family());
    assertEquals(family().hashCode(), family().hashCode());
  }
}

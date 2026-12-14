package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.world.physics.Physics;
import org.junit.jupiter.api.Test;

/// Pins which families the planner hands the order of units as falling blocks. A leaf and a log
/// have a physics role too but never fall, so a plan that held a liquid back for them would write a
/// pool before the unit over it, where the contract has the pool last.
class PlannerFallingBlocksTest {
  private static Family family(String block, Family.Behavior behavior) {
    var origin = new Family.Origin("fixture.pack", "fixture.pack.jar");
    var declared = new Family.Declared("{}", "sha256:" + "0".repeat(64));
    var writes =
        new Family.Writes(
            Optional.empty(), new Mask(List.of(), List.of(), List.of()), List.of(), List.of());

    return new Family(block, origin, declared, writes, behavior);
  }

  @Test
  void aFamilysDesignSetAndDefaultPayloadReachThePlansDeclarations() {
    var origin = new Family.Origin("fixture.pack", "fixture.pack.jar");
    var declared = new Family.Declared("{}", "sha256:" + "0".repeat(64));
    var mask = new Mask(List.of(), List.of(), List.of());
    var designed =
        new Family(
            "roadmarks:marker",
            origin,
            declared,
            new Family.Writes(Optional.of("AQID"), mask, List.of(), List.of(List.of("lanes"))),
            withoutPhysics());
    var undesigned =
        new Family(
            "roadmarks:plain",
            origin,
            declared,
            new Family.Writes(Optional.of("AQID"), mask, List.of(), List.of()),
            withoutPhysics());

    var declarations = Planner.declarationsOf(List.of(designed, undesigned));

    assertEquals(Map.of("roadmarks:marker", List.of(List.of("lanes"))), declarations.designSets());
    assertEquals(
        Map.of("roadmarks:marker", "AQID", "roadmarks:plain", "AQID"), declarations.payloads());
  }

  private static Family.Behavior withRole(Physics.Role role) {
    var physics = Optional.of(new Physics(role, Map.of()));

    return new Family.Behavior(new TreeMap<>(), physics, Optional.empty(), false);
  }

  private static Family.Behavior withoutPhysics() {
    return new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false);
  }

  @Test
  void onlyAFamilyWithTheRoleFallsIsAFallingBlock() {
    List<Family> families =
        List.of(
            family("minecraft:sand", withRole(Physics.Role.FALLS)),
            family("minecraft:oak_leaves", withRole(Physics.Role.LEAF)),
            family("minecraft:oak_log", withRole(Physics.Role.LOG)),
            family("minecraft:stone", withoutPhysics()));

    assertEquals(Set.of("minecraft:sand"), Planner.fallingBlocks(families));
  }

  @Test
  void aSetOfFamiliesThatNoneFallsHasNoFallingBlock() {
    List<Family> families =
        List.of(
            family("minecraft:oak_leaves", withRole(Physics.Role.LEAF)),
            family("minecraft:oak_log", withRole(Physics.Role.LOG)));

    assertEquals(Set.of(), Planner.fallingBlocks(families));
  }
}

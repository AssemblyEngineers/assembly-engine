package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.confirm;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.plan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Nbt;
import org.junit.jupiter.api.Test;

/// Pins that a cell is in place when the snapshot's content equals its planned content once the
/// properties, payload tags and transitions its block's mask names are left out, and only then.
class CellInPlaceMaskTest {
  private static final String CHEST = "minecraft:chest";
  private static final String GRASS = "minecraft:grass_block";
  private static final Position AT = new Position(0, 0, 0);
  private static final Mask NONE = new Mask(List.of(), List.of(), List.of());

  // The payload of a chest: an empty `Items` list, and the `Lock` tag that holds the number given.
  private static String chest(int lock) {
    var entries = new TreeMap<String, Nbt.Tag>();
    entries.put("Items", new Nbt.Listed(0, List.of()));
    entries.put("Lock", new Nbt.Raw(3, "\0\0\0" + (char) lock));

    return Nbt.encode(new Nbt.Compound(entries));
  }

  private static Content grass(String snowy) {
    return new Content.Plain(GRASS, Map.of("snowy", snowy));
  }

  private static Content chestWith(int lock) {
    return new Content.WithPayload(CHEST, Map.of(), chest(lock));
  }

  private static Family plain(String block, Mask mask) {
    return CellPlannerFixtures.family(
        block,
        new Family.Writes(Optional.empty(), mask, List.of(), List.of()),
        new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false));
  }

  private static Family chestFamily(Mask mask) {
    return CellPlannerFixtures.family(
        CHEST,
        new Family.Writes(Optional.of(chest(1)), mask, List.of(), List.of()),
        new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false));
  }

  private static Mask properties(String... names) {
    return new Mask(List.of(names), List.of(), List.of());
  }

  @Test
  void aCellThatDiffersOnlyInAPropertyTheMaskNamesIsInPlaceAndWritesNothing() {
    var snapshot = holding(Map.of(AT, grass("true")));
    var lawn = element("lawn", GRASS, AT, AT);

    CellPlanner.Planned planned =
        plan(Map.of(GRASS, plain(GRASS, properties("snowy"))), snapshot, lawn);

    assertEquals(List.of("AE5007 nothing_written lawn"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void anAdoptingElementConfirmsACellInPlaceByTheMaskWithTheContentTheSnapshotHolds() {
    var snapshot = holding(Map.of(AT, grass("true")));
    var lawn = element("lawn", GRASS, AT, AT, true);

    CellPlanner.Planned planned =
        plan(Map.of(GRASS, plain(GRASS, properties("snowy"))), snapshot, lawn);

    assertEquals(List.of(), described(planned));
    assertEquals(List.of(confirm(AT, grass("true"), "lawn")), planned.confirms());
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void aSnowyChangeAloneIsInPlaceEvenWithoutAMask() {
    var snapshot = holding(Map.of(AT, grass("true")));
    var lawn = element("lawn", GRASS, AT, AT);

    for (Map<String, Family> families :
        List.of(Map.<String, Family>of(), Map.of(GRASS, plain(GRASS, NONE)))) {
      CellPlanner.Planned planned = plan(families, snapshot, lawn);

      assertEquals(List.of("AE5007 nothing_written lawn"), described(planned));
      assertEquals(List.of(), planned.cells());
    }
  }

  @Test
  void aCellThatDiffersOnlyInAPayloadTagTheMaskNamesIsInPlace() {
    var snapshot = holding(Map.of(AT, chestWith(2)));
    var box = element("box", CHEST, AT, AT);
    var lock = new Mask(List.of(), List.of(List.of("Lock")), List.of());

    CellPlanner.Planned planned = plan(Map.of(CHEST, chestFamily(lock)), snapshot, box);

    assertEquals(List.of("AE5007 nothing_written box"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void aCellThatDiffersInAPayloadTagNoMaskNamesIsWritten() {
    var snapshot = holding(Map.of(AT, chestWith(2)));
    var box = element("box", CHEST, AT, AT);
    var items = new Mask(List.of(), List.of(List.of("Items")), List.of());

    for (Mask mask : List.of(NONE, items)) {
      CellPlanner.Planned planned = plan(Map.of(CHEST, chestFamily(mask)), snapshot, box);

      assertEquals(List.of(), described(planned));
      assertEquals(List.of(write(AT, chestWith(2), chestWith(1), "box")), planned.cells());
    }
  }

  @Test
  void aBlockBothMasksListUnderTransitionIsInPlaceInEitherDirection() {
    var toGrass = new Mask(List.of("snowy"), List.of(), List.of(GRASS));
    var toDirt = new Mask(List.of(), List.of(), List.of("minecraft:dirt"));
    Map<String, Family> families =
        Map.of(GRASS, plain(GRASS, toDirt), "minecraft:dirt", plain("minecraft:dirt", toGrass));
    var lawn = element("lawn", GRASS, AT, AT);
    var path = element("path", "minecraft:dirt", AT, AT);

    CellPlanner.Planned grassOverDirt = plan(families, holding(Map.of(AT, DIRT)), lawn);
    CellPlanner.Planned dirtOverGrass = plan(families, holding(Map.of(AT, grass("true"))), path);

    assertEquals(List.of("AE5007 nothing_written lawn"), described(grassOverDirt));
    assertEquals(List.of(), grassOverDirt.cells());
    assertEquals(List.of("AE5007 nothing_written path"), described(dirtOverGrass));
    assertEquals(List.of(), dirtOverGrass.cells());
  }

  @Test
  void aBlockOnlyOneMaskListsUnderTransitionIsWritten() {
    var toStone = new Mask(List.of("snowy"), List.of(), List.of("minecraft:stone"));
    var lawn = element("lawn", GRASS, AT, AT);

    CellPlanner.Planned planned =
        plan(Map.of(GRASS, plain(GRASS, toStone)), holding(Map.of(AT, PlanData.STONE)), lawn);

    assertEquals(List.of(), described(planned));
    assertEquals(List.of(write(AT, PlanData.STONE, grass("false"), "lawn")), planned.cells());
  }
}

package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins what the API's records check of what they are given.
class SpatialValuesTest {
  private static final Position ORIGIN = new Position(0, 0, 0);
  private static final Role BODY =
      new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role GROUND =
      new Role(new RoleName("shapes:ground"), SpatialClass.EARTH, Scope.UNSCOPED);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final Part PART = Part.of(BODY, "a", STONE);

  @Test
  void aLongBoxHasNearlyOneHashCodePerCellWhicheverWayItRuns() {
    int cells = 13 * 16 * 4000;

    assertTrue(hashCodes(13, 16, 4000) > cells * 0.99, "north-south");
    assertTrue(hashCodes(4000, 16, 13) > cells * 0.99, "east-west");
  }

  private static int hashCodes(int xs, int ys, int zs) {
    var codes = new HashSet<Integer>();
    for (int x = 0; x < xs; x++) {
      for (int y = 0; y < ys; y++) {
        for (int z = 0; z < zs; z++) {
          codes.add(new Position(x, y, z).hashCode());
        }
      }
    }

    return codes.size();
  }

  // Each pair differs on the axes named, and the earlier axis decides: y beats z beats x.
  @Test
  void positionsOrderByYThenZThenX() {
    assertTrue(new Position(9, 1, 0).compareTo(new Position(0, 2, 0)) < 0, "y beats x");
    assertTrue(new Position(0, 1, 9).compareTo(new Position(9, 2, 0)) < 0, "y beats z");
    assertTrue(new Position(9, 1, 1).compareTo(new Position(0, 1, 2)) < 0, "z beats x");
    assertTrue(new Position(1, 1, 1).compareTo(new Position(2, 1, 1)) < 0, "x last");
    assertTrue(new Position(0, 2, 0).compareTo(new Position(9, 1, 0)) > 0, "reversed");
    assertEquals(0, new Position(4, 5, 6).compareTo(new Position(4, 5, 6)));
  }

  // A difference of two longs overflows, so a compare by subtraction would order these wrongly.
  @Test
  void positionsOrderAcrossTheWholeRangeOfALong() {
    var low = new Position(Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE);
    var high = new Position(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);

    assertTrue(low.compareTo(high) < 0);
    assertTrue(high.compareTo(low) > 0);
    assertTrue(
        new Position(0, 0, Long.MIN_VALUE).compareTo(new Position(0, 0, Long.MAX_VALUE)) < 0);
    assertTrue(
        new Position(Long.MAX_VALUE, 0, 0).compareTo(new Position(Long.MIN_VALUE, 0, 0)) > 0);
  }

  @Test
  void aTreeMapOfPositionsWalksALayerRowByRow() {
    var cells = new TreeMap<Position, String>();
    cells.put(new Position(1, 1, 0), "d");
    cells.put(new Position(0, 0, 1), "c");
    cells.put(new Position(1, 0, 0), "b");
    cells.put(new Position(0, 0, 0), "a");
    cells.put(new Position(0, 0, 0), "a");

    assertEquals(List.of("a", "b", "c", "d"), List.copyOf(cells.values()));
    assertEquals(4, cells.size());
  }

  @Test
  void aBoxRefusesANullCornerAndAMinPastItsMaxOnAnyAxis() {
    assertThrows(NullPointerException.class, () -> new Box(null, ORIGIN));
    assertThrows(NullPointerException.class, () -> new Box(ORIGIN, null));

    for (Position max :
        List.of(new Position(-1, 0, 0), new Position(0, -1, 0), new Position(0, 0, -1))) {
      assertThrows(IllegalArgumentException.class, () -> new Box(ORIGIN, max));
    }

    assertEquals(ORIGIN, new Box(ORIGIN, ORIGIN).max());
  }

  @Test
  void aBlockStateRefusesANullAndHoldsACopyOfItsProperties() {
    var withNullValue = new HashMap<String, String>();
    withNullValue.put("face", null);
    var withNullKey = new HashMap<String, String>();
    withNullKey.put(null, "floor");

    assertThrows(NullPointerException.class, () -> new BlockState(null, Map.of()));
    assertThrows(NullPointerException.class, () -> new BlockState("minecraft:lever", null));
    assertThrows(
        NullPointerException.class, () -> new BlockState("minecraft:lever", withNullValue));
    assertThrows(NullPointerException.class, () -> new BlockState("minecraft:lever", withNullKey));

    var properties = new HashMap<String, String>();
    properties.put("face", "floor");
    var state = new BlockState("minecraft:lever", properties);

    properties.put("face", "wall");

    assertEquals(Map.of("face", "floor"), state.properties());
  }

  @Test
  void aPartRefusesANullAndAFirmnessThatDoesNotMatchItsRolesClass() {
    assertThrows(NullPointerException.class, () -> new Part(null, "a", STONE, Optional.empty()));
    assertThrows(NullPointerException.class, () -> new Part(BODY, null, STONE, Optional.empty()));
    assertThrows(NullPointerException.class, () -> new Part(BODY, "a", null, Optional.empty()));
    assertThrows(NullPointerException.class, () -> new Part(BODY, "a", STONE, null));

    assertThrows(
        IllegalArgumentException.class,
        () -> new Part(BODY, "a", STONE, Optional.of(Firmness.FIRM)));
    assertThrows(
        IllegalArgumentException.class, () -> new Part(GROUND, "a", STONE, Optional.empty()));
    assertThrows(IllegalArgumentException.class, () -> Part.of(GROUND, "a", STONE));
    assertThrows(
        IllegalArgumentException.class, () -> Part.earth(BODY, "a", STONE, Firmness.YIELDING));

    assertEquals(
        Optional.of(Firmness.YIELDING),
        Part.earth(GROUND, "a", STONE, Firmness.YIELDING).firmness());
    assertEquals(Optional.empty(), PART.firmness());
  }

  @Test
  void aFormRefusesANullAndCellsHoldsACopyOfItsParts() {
    var box = new Box(ORIGIN, ORIGIN);
    var withNullPart = new HashMap<Position, Part>();
    withNullPart.put(ORIGIN, null);
    var withNullPosition = new HashMap<Position, Part>();
    withNullPosition.put(null, PART);

    assertThrows(NullPointerException.class, () -> new Form.Solid(null, PART));
    assertThrows(NullPointerException.class, () -> new Form.Solid(box, null));
    assertThrows(NullPointerException.class, () -> new Form.Clear(null));
    assertThrows(NullPointerException.class, () -> new Form.Cells(null));
    assertThrows(NullPointerException.class, () -> new Form.Cells(withNullPart));
    assertThrows(NullPointerException.class, () -> new Form.Cells(withNullPosition));

    var parts = new HashMap<Position, Part>();
    parts.put(ORIGIN, PART);
    var cells = new Form.Cells(parts);

    parts.put(new Position(1, 0, 0), PART);

    assertEquals(Map.of(ORIGIN, PART), cells.parts());
  }

  @Test
  void anAnchorASectionAndThePlacedFormsRefuseANull() {
    var at = new Anchor.At(ORIGIN);
    var box = new Box(ORIGIN, ORIGIN);
    var top = new Name("top");
    var withNull = new ArrayList<String>();
    withNull.add(null);

    var anchorsWithNull = new ArrayList<Anchor>();
    anchorsWithNull.add(at);
    anchorsWithNull.add(null);
    var sectionsWithNull = new ArrayList<Section>();
    sectionsWithNull.add(null);

    var withNullPart = new HashMap<Position, Part>();
    withNullPart.put(ORIGIN, null);
    var withNullOffset = new HashMap<Position, Part>();
    withNullOffset.put(null, PART);
    List<Section> profile = List.of(new Section(0, 0, PART));

    assertThrows(NullPointerException.class, () -> new Anchor.At(null));
    assertThrows(NullPointerException.class, () -> new Anchor.Named(null, top));
    assertThrows(NullPointerException.class, () -> new Anchor.Named(new Name("post"), null));
    assertThrows(NullPointerException.class, () -> new Anchor.GroundBelow(null, List.of()));
    assertThrows(NullPointerException.class, () -> new Anchor.GroundBelow(at, null));
    assertThrows(NullPointerException.class, () -> new Anchor.GroundBelow(at, withNull));

    assertThrows(NullPointerException.class, () -> new Section(1, 2, null));
    assertThrows(NullPointerException.class, () -> new Form.Mark(null, at));
    assertThrows(NullPointerException.class, () -> new Form.Mark(top, null));

    assertThrows(NullPointerException.class, () -> new Form.Stamp(null, 0, Map.of()));
    assertThrows(NullPointerException.class, () -> new Form.Stamp(at, 0, null));
    assertThrows(NullPointerException.class, () -> new Form.Stamp(at, 0, withNullPart));
    assertThrows(NullPointerException.class, () -> new Form.Stamp(at, 0, withNullOffset));
    assertThrows(NullPointerException.class, () -> new Form.Sweep(null, profile));
    assertThrows(NullPointerException.class, () -> new Form.Sweep(anchorsWithNull, profile));
    assertThrows(NullPointerException.class, () -> new Form.Sweep(List.of(at, at), null));
    assertThrows(
        NullPointerException.class, () -> new Form.Sweep(List.of(at, at), sectionsWithNull));

    assertThrows(NullPointerException.class, () -> new Form.Columns(null, PART, List.of()));
    assertThrows(NullPointerException.class, () -> new Form.Columns(box, null, List.of()));
    assertThrows(NullPointerException.class, () -> new Form.Columns(box, PART, null));
    assertThrows(NullPointerException.class, () -> new Form.Columns(box, PART, withNull));

    assertThrows(NullPointerException.class, () -> new Form.Removal(null, List.of()));
    assertThrows(NullPointerException.class, () -> new Form.Removal(box, null));
    assertThrows(NullPointerException.class, () -> new Form.Removal(box, withNull));
  }

  @Test
  void aStampTurnsZeroToThreeTimesAndASweepNeedsTwoAnchors() {
    var at = new Anchor.At(ORIGIN);
    for (int turns : new int[] {-1, 4, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
      assertThrows(IllegalArgumentException.class, () -> new Form.Stamp(at, turns, Map.of()));
    }

    for (int turns = 0; turns <= 3; turns++) {
      assertEquals(turns, new Form.Stamp(at, turns, Map.of()).turns());
    }

    List<Section> profile = List.of(new Section(0, 0, PART));
    assertThrows(IllegalArgumentException.class, () -> new Form.Sweep(List.of(), profile));
    assertThrows(IllegalArgumentException.class, () -> new Form.Sweep(List.of(at), profile));

    assertEquals(2, new Form.Sweep(List.of(at, at), profile).path().size());
  }

  @Test
  void thePlacedFormsAndAGroundAnchorHoldCopies() {
    var at = new Anchor.At(ORIGIN);
    var box = new Box(ORIGIN, ORIGIN);
    var passes = new ArrayList<>(List.of("minecraft:snow"));
    var ground = new Anchor.GroundBelow(at, passes);
    var columns = new Form.Columns(box, PART, passes);
    var removal = new Form.Removal(box, passes);

    var parts = new HashMap<>(Map.of(ORIGIN, PART));
    var stamp = new Form.Stamp(at, 1, parts);
    var path = new ArrayList<Anchor>(List.of(at, ground));
    var profile = new ArrayList<>(List.of(new Section(0, 0, PART)));
    var sweep = new Form.Sweep(path, profile);

    passes.add("minecraft:grass");
    parts.put(new Position(1, 0, 0), PART);
    path.add(at);
    profile.add(new Section(1, 0, PART));

    assertEquals(List.of("minecraft:snow"), ground.passes());
    assertEquals(List.of("minecraft:snow"), columns.passes());
    assertEquals(List.of("minecraft:snow"), removal.blocks());
    assertEquals(Map.of(ORIGIN, PART), stamp.parts());
    assertEquals(List.of(at, ground), sweep.path());
    assertEquals(List.of(new Section(0, 0, PART)), sweep.profile());
  }

  @Test
  void aSlotRefusesANullNameAndASpacingBelowOne() {
    var posts = new Name("posts");

    assertThrows(NullPointerException.class, () -> new Slot(null, 0, 0, 1));

    for (long every : new long[] {0, -1, Long.MIN_VALUE}) {
      assertThrows(IllegalArgumentException.class, () -> new Slot(posts, 0, 0, every));
    }

    var slot = new Slot(posts, -3, 2, Long.MAX_VALUE);
    assertEquals(
        List.of(posts, -3L, 2L, Long.MAX_VALUE),
        List.of(slot.name(), slot.across(), slot.up(), slot.every()));
  }

  @Test
  void aSweepHoldsACopyOfItsSlotsAndHasNoneByTwoArguments() {
    var at = new Anchor.At(ORIGIN);
    List<Section> profile = List.of(new Section(0, 0, PART));
    Slot slot = new Slot(new Name("posts"), 1, 0, 2);
    var slots = new ArrayList<>(List.of(slot));
    var sweep = new Form.Sweep(List.of(at, at), profile, slots);

    slots.add(new Slot(new Name("lamps"), 0, 1, 1));

    // A sweep holds a copy of its slots and refuses a null list or one holding a null.
    assertEquals(List.of(slot), sweep.slots());
    List<Slot> withNull = Arrays.asList(slot, null);
    assertThrows(NullPointerException.class, () -> new Form.Sweep(List.of(at, at), profile, null));
    assertThrows(
        NullPointerException.class, () -> new Form.Sweep(List.of(at, at), profile, withNull));
    // A sweep given no slots has none.
    assertEquals(List.of(), new Form.Sweep(List.of(at, at), profile).slots());
  }

  // The names of the maps below. Sixty-four of them make it all but certain that an order that
  // depends on the run is not the sorted one, and they sort the same by code unit and by code
  // point.
  private static List<String> names() {
    var names = new ArrayList<String>();
    for (int i = 0; i < 64; i++) {
      names.add("name_" + (char) ('a' + i % 26) + i);
    }

    return names.stream().sorted().toList();
  }

  // Keys whose order by UTF-16 code unit differs from their order by code point: the character
  // U+1F600 is a surrogate pair, which sorts below U+FF61 by code unit and above it by code point.
  private static final List<String> CODE_POINT_ORDER = List.of("a", "｡", "😀");

  // The cells of a block three wide, two high and four deep in ascending order of y, then z, then
  // x.
  private static List<Position> cellOrder() {
    var cells = new ArrayList<Position>();
    for (long y = 0; y < 2; y++) {
      for (long z = 0; z < 4; z++) {
        for (long x = 0; x < 3; x++) {
          cells.add(new Position(x, y, z));
        }
      }
    }

    return cells;
  }

  // The parts at the cells of the block, held by a map whose order is salted for each run.
  private static Map<Position, Part> saltedParts() {
    var parts = new HashMap<Position, Part>();
    for (Position at : cellOrder()) {
      parts.put(at, PART);
    }

    return Map.copyOf(parts);
  }

  @Test
  void aBlockStateIteratesItsPropertiesInCodePointOrderOfTheirNames() {
    var names = names();
    var salted = new HashMap<String, String>();
    var reversed = new LinkedHashMap<String, String>();
    for (String name : names.reversed()) {
      salted.put(name, "v");
      reversed.put(name, "v");
    }
    var supplementary = new LinkedHashMap<String, String>();
    for (String name : CODE_POINT_ORDER.reversed()) {
      supplementary.put(name, "v");
    }

    assertEquals(
        names,
        List.copyOf(new BlockState("minecraft:lever", Map.copyOf(salted)).properties().keySet()));
    assertEquals(
        names, List.copyOf(new BlockState("minecraft:lever", reversed).properties().keySet()));
    assertEquals(
        CODE_POINT_ORDER,
        List.copyOf(new BlockState("minecraft:lever", supplementary).properties().keySet()));
  }

  @Test
  void aTakeCoversOnlyItsListedPositionsAndKeepsOverlappingDeclarations() {
    var p = new Position(2, 1, 3);
    var q = new Position(3, 1, 3);
    var parts = Map.of(p, PART, q, PART, ORIGIN, PART);
    var base = Member.optional(new Name("base"), Member.Type.ELEMENT);
    var positions = new HashSet<>(List.of(q, p));
    var both = new Form.Take(base, positions);
    var other = new Form.Take(Member.required(new Name("other"), Member.Type.ELEMENT), Set.of(p));
    var takes = new ArrayList<>(List.of(both, other, new Form.Take(base, Set.of(p, q))));
    var cells = new Form.Cells(parts, takes);
    var stamp = new Form.Stamp(new Anchor.At(q), 1, parts, takes);

    positions.clear();
    takes.clear();
    assertEquals(base, both.member());
    assertEquals(List.of(p, q), List.copyOf(both.positions()));
    assertEquals(List.of(both, other), cells.takes());
    assertEquals(cells.takes(), stamp.takes());
    assertThrows(UnsupportedOperationException.class, () -> both.positions().clear());
    assertThrows(UnsupportedOperationException.class, () -> cells.takes().clear());
    assertThrows(UnsupportedOperationException.class, () -> stamp.takes().clear());
    assertEquals(List.of(), new Form.Cells(parts).takes());
    assertEquals(List.of(), new Form.Stamp(new Anchor.At(q), 1, parts).takes());
  }

  @Test
  void aTakeNeedsASingleElementMemberAndPositionsInItsForm() {
    var name = new Name("base");
    var base = Member.required(name, Member.Type.ELEMENT);
    var parts = Map.of(ORIGIN, PART);
    var at = new Position(2, 1, 3);
    var outside = new Form.Take(base, Set.of(at, ORIGIN));
    for (Member member : List.of(Member.elements(name), Member.openName(name, new Name("local")))) {
      assertThrows(IllegalArgumentException.class, () -> new Form.Take(member, Set.of(at)));
    }
    assertThrows(IllegalArgumentException.class, () -> new Form.Take(base, Set.of()));
    assertThrows(IllegalArgumentException.class, () -> new Form.Cells(parts, List.of(outside)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Form.Stamp(new Anchor.At(at), 1, parts, List.of(outside)));
    assertThrows(NullPointerException.class, () -> new Form.Take(null, Set.of(at)));
    assertThrows(NullPointerException.class, () -> new Form.Take(base, null));
    assertThrows(
        NullPointerException.class,
        () -> new Form.Take(base, new HashSet<>(Arrays.asList(at, null))));
    assertThrows(NullPointerException.class, () -> new Form.Cells(parts, null));
    assertThrows(
        NullPointerException.class, () -> new Form.Cells(parts, Arrays.asList((Form.Take) null)));
  }

  @Test
  void cellsAndAStampIterateTheirPartsInAscendingOrderOfYThenZThenX() {
    var reversed = new LinkedHashMap<Position, Part>();
    for (Position at : cellOrder().reversed()) {
      reversed.put(at, PART);
    }

    assertEquals(cellOrder(), List.copyOf(new Form.Cells(saltedParts()).parts().keySet()));
    assertEquals(cellOrder(), List.copyOf(new Form.Cells(reversed).parts().keySet()));
    assertEquals(
        cellOrder(),
        List.copyOf(new Form.Stamp(new Anchor.At(ORIGIN), 1, saltedParts()).parts().keySet()));
    assertEquals(
        cellOrder(),
        List.copyOf(new Form.Stamp(new Anchor.At(ORIGIN), 1, reversed).parts().keySet()));
  }
}

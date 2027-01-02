package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins which rule a rollback request breaks against the request it undoes when its cells are
/// checked one at a time against an index of the named request's cells: the order the rules are
/// reported in, and that the last cell is checked as the first is.
class CellIndexTest {
  private static final String PLAN = "p-e4747f74a8ae269a";
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final Content DIRT = new Content.Plain("minecraft:dirt", Map.of());
  private static final Content CHEST =
      new Content.WithPayload("minecraft:chest", Map.of("facing", "north"), "AAAA");
  private static final List<Content> POOL = List.of(AIR, STONE, DIRT, CHEST);
  private static final int CASES = 3000;
  private static final long SEED = 5000;
  private static final int EDITS = 8;
  // The masks of the named request in the random cases, and the masks an edit may give the
  // rollback:
  // the same, one property added, two added, one taken away, a member added and a member taken
  // away.
  private static final Map<String, Mask> MASKS =
      Map.of("minecraft:stone", new Mask(List.of("east"), List.of(), List.of()));
  private static final List<Map<String, Mask>> MASK_EDITS =
      List.of(
          MASKS,
          Map.of("minecraft:stone", new Mask(List.of("east", "up"), List.of(), List.of())),
          Map.of(
              "minecraft:stone",
              new Mask(List.of("east", "up", "waterlogged"), List.of(), List.of())),
          Map.of("minecraft:stone", new Mask(List.of(), List.of(), List.of())),
          Map.of("minecraft:stone", new Mask(List.of("up", "east"), List.of(), List.of())),
          Map.of(
              "minecraft:stone",
              new Mask(List.of("east"), List.of(), List.of()),
              "minecraft:dirt",
              new Mask(List.of(), List.of(), List.of())),
          Map.of());

  // Three units of two, two and one cells at x 0 to 4, each air becoming stone.
  private static TransactionRequest applied() {
    var units = new ArrayList<List<Cell>>();
    units.add(List.of(cell(0), cell(1)));
    units.add(List.of(cell(2), cell(3)));
    units.add(List.of(cell(4)));
    return new TransactionRequest(
        PLAN + ":r-000000000001", "minecraft:overworld", 1728600, Map.of(), units);
  }

  private static Cell cell(int x) {
    return new Cell(new Position(x, 0, 0), AIR, STONE);
  }

  // The request that undoes `applied`, which a store with no fault holds: the units in reverse
  // order, each unit's cells in reverse order, and each cell's contents swapped.
  private static List<List<Cell>> reversed(TransactionRequest applied) {
    var units = new ArrayList<List<Cell>>();
    for (List<Cell> unit : applied.units().reversed()) {
      var cells = new ArrayList<Cell>();
      for (Cell cell : unit.reversed()) {
        cells.add(new Cell(cell.at(), cell.write(), cell.expect()));
      }
      units.add(cells);
    }
    return units;
  }

  private static TransactionRequest withUnits(List<List<Cell>> units) {
    TransactionRequest applied = applied();
    return new TransactionRequest(
        PLAN + ":r-000000000002",
        applied.dimension(),
        applied.notAfterTick(),
        applied.masks(),
        units);
  }

  private static final String NAMED = "r-000000000001";
  private static final String ROLLBACK = "r-000000000002";

  // The id the tests name each rule of a rollback request by, for the reason the reader gives it
  // after the rollback receipt it is found at.
  private static final Map<String, String> RULES =
      Map.of(
          "dimension is not the dimension of r-000000000001, the receipt it rolls back",
              "R-RCPT-32",
          "masks are not the masks of the request of r-000000000001", "R-RCPT-175",
          "units are not the units of the request of r-000000000001 in the order a rollback sends",
              "R-RCPT-200",
          "a cell's expect is not the write of its cell in the request of r-000000000001",
              "R-RCPT-35",
          "a cell's write is not the expect of its cell in the request of r-000000000001",
              "R-RCPT-36");

  // The rule a refusal is for, after checking that it is an inconsistency of the store found at
  // the rollback receipt.
  private static String ruleOf(Refusal refusal) {
    String found = "receipts/" + ROLLBACK + ": ";

    assertEquals(Cause.INCONSISTENT, refusal.cause());
    assertEquals(Optional.of("receipts"), refusal.file());
    assertTrue(refusal.reason().startsWith(found), refusal.reason());
    return RULES.get(refusal.reason().substring(found.length()));
  }

  // The rule `rollback` breaks, or empty, as the store reads it.
  private static Optional<String> broken(TransactionRequest rollback) {
    TransactionRequest applied = applied();
    var index = new CellIndex(NAMED, applied, applied.cellCount());
    List<Integer> order = RollbackRequest.plainReverse(index.unitCount());
    return index.check(ROLLBACK, rollback, List.of(), order).map(CellIndexTest::ruleOf);
  }

  // Replaces the cell at a flat position of the rollback's cells.
  private static List<List<Cell>> with(List<List<Cell>> units, int flat, Cell replacement) {
    var changed = new ArrayList<List<Cell>>();
    int seen = 0;
    for (List<Cell> unit : units) {
      var cells = new ArrayList<Cell>(unit);
      for (int i = 0; i < cells.size(); i++) {
        if (seen++ == flat) {
          cells.set(i, replacement);
        }
      }
      changed.add(cells);
    }
    return changed;
  }

  @Test
  void onlyMarkedAirAllowsRunningWaterAsTheInverseExpectation() {
    var at = new Position(0, 0, 0);
    var apply =
        new TransactionRequest(
            PLAN + ":" + NAMED,
            "minecraft:overworld",
            1728600,
            Map.of(),
            List.of(List.of(new Cell(at, STONE, AIR))));
    var marked = new CellIndex(NAMED, apply, 1, WaterWrites.of(apply.units(), _ -> true));
    var ordinary = new CellIndex(NAMED, apply, 1);
    var running = new Content.Plain("minecraft:water", Map.of("level", "8"));
    var source = new Content.Plain("minecraft:water", Map.of("level", "0"));
    var inverse = withUnits(List.of(List.of(new Cell(at, running, STONE))));
    var sourceInverse = withUnits(List.of(List.of(new Cell(at, source, STONE))));
    var wrongWrite = withUnits(List.of(List.of(new Cell(at, running, DIRT))));

    assertEquals(Optional.empty(), marked.check(ROLLBACK, inverse, List.of(), List.of(0)));
    assertEquals(
        "R-RCPT-35",
        ruleOf(ordinary.check(ROLLBACK, inverse, List.of(), List.of(0)).orElseThrow()));
    assertEquals(
        "R-RCPT-35",
        ruleOf(marked.check(ROLLBACK, sourceInverse, List.of(), List.of(0)).orElseThrow()));
    assertEquals(
        "R-RCPT-36",
        ruleOf(marked.check(ROLLBACK, wrongWrite, List.of(), List.of(0)).orElseThrow()));
  }

  @Test
  void aRunningWaterReferenceMustNameTheOriginalAndKeepItsExactWrite() {
    var at = new Position(0, 0, 0);
    var apply =
        new TransactionRequest(
            PLAN + ":" + NAMED,
            "minecraft:overworld",
            1728600,
            Map.of(),
            List.of(List.of(new Cell(at, STONE, AIR))));
    var index = new CellIndex(NAMED, apply, 1);
    var id = Optional.of(TransactionState.idOf(apply.key()));
    var verified = withUnits(List.of(List.of(new Cell(at, AIR, STONE, id))));
    assertEquals(Optional.empty(), index.check(ROLLBACK, verified, List.of(), List.of(0)));
    var wrong = Optional.of(TransactionState.idOf("other"));
    var flowing = new Content.Plain("minecraft:water", Map.of("level", "1"));
    for (var cell : List.of(new Cell(at, AIR, STONE, wrong), new Cell(at, flowing, STONE, id))) {
      var forged = withUnits(List.of(List.of(cell)));
      assertEquals(
          "R-RCPT-35", ruleOf(index.check(ROLLBACK, forged, List.of(), List.of(0)).orElseThrow()));
    }
  }

  @Test
  void aVerifiedInverseCannotAlsoSubstituteAnObservedLevelAtAnotherCell() {
    var first = new Position(0, 0, 0);
    var second = new Position(1, 0, 0);
    var apply =
        new TransactionRequest(
            PLAN + ":" + NAMED,
            "minecraft:overworld",
            1728600,
            Map.of(),
            List.of(List.of(new Cell(first, STONE, AIR), new Cell(second, STONE, AIR))));
    var index = new CellIndex(NAMED, apply, 2, WaterWrites.of(apply.units(), _ -> true));
    var id = Optional.of(TransactionState.idOf(apply.key()));
    var running = new Content.Plain("minecraft:water", Map.of("level", "3"));
    for (var cells :
        List.of(
            List.of(new Cell(second, AIR, STONE, id), new Cell(first, running, STONE)),
            List.of(new Cell(second, running, STONE), new Cell(first, AIR, STONE, id)))) {
      var request = withUnits(List.of(cells));
      assertEquals(
          "R-RCPT-35", ruleOf(index.check(ROLLBACK, request, List.of(), List.of(0)).orElseThrow()));
    }
  }

  @Test
  void onlyASoilTheApplyWroteAllowsAnotherSoilAsTheInverseExpectation() {
    var at = new Position(0, 0, 0);
    var grass = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));
    var apply =
        new TransactionRequest(
            PLAN + ":" + NAMED,
            "minecraft:overworld",
            1728600,
            Map.of(),
            List.of(List.of(new Cell(at, AIR, grass))));
    var index = new CellIndex(NAMED, apply, 1);
    for (Content held :
        List.of(
            DIRT,
            new Content.Plain("minecraft:mycelium", Map.of("snowy", "true")),
            new Content.Plain("minecraft:grass_block", Map.of("snowy", "true")))) {
      var turned = withUnits(List.of(List.of(new Cell(at, held, AIR))));
      assertEquals(Optional.empty(), index.check(ROLLBACK, turned, List.of(), List.of(0)));
    }
    for (Content held :
        List.of(
            STONE,
            new Content.Plain("minecraft:podzol", Map.of("snowy", "false")),
            new Content.Plain("minecraft:dirt", Map.of("level", "1")),
            new Content.WithPayload("minecraft:dirt", Map.of(), "AAAA"))) {
      var foreign = withUnits(List.of(List.of(new Cell(at, held, AIR))));
      assertEquals(
          "R-RCPT-35", ruleOf(index.check(ROLLBACK, foreign, List.of(), List.of(0)).orElseThrow()));
    }
  }

  @Test
  void onlyTheDistanceOfAWrittenLeafMayChangeInTheInverseExpectation() {
    var at = new Position(0, 0, 0);
    var leaf =
        new Content.Plain("minecraft:oak_leaves", Map.of("distance", "1", "persistent", "true"));
    var apply =
        new TransactionRequest(
            PLAN + ":" + NAMED,
            "minecraft:overworld",
            1728600,
            Map.of(),
            List.of(List.of(new Cell(at, AIR, leaf))));
    var index = new CellIndex(NAMED, apply, 1);
    var changed =
        new Content.Plain("minecraft:oak_leaves", Map.of("distance", "7", "persistent", "true"));
    var inverse = withUnits(List.of(List.of(new Cell(at, changed, AIR))));
    assertEquals(Optional.empty(), index.check(ROLLBACK, inverse, List.of(), List.of(0)));

    var different =
        new Content.Plain("minecraft:oak_leaves", Map.of("distance", "7", "persistent", "false"));
    var foreign = withUnits(List.of(List.of(new Cell(at, different, AIR))));
    assertEquals(
        "R-RCPT-35", ruleOf(index.check(ROLLBACK, foreign, List.of(), List.of(0)).orElseThrow()));
  }

  @Test
  void aSoilExpectationNeedsASoilWrittenByTheApply() {
    var at = new Position(0, 0, 0);
    var apply =
        new TransactionRequest(
            PLAN + ":" + NAMED,
            "minecraft:overworld",
            1728600,
            Map.of(),
            List.of(List.of(new Cell(at, AIR, STONE))));
    var index = new CellIndex(NAMED, apply, 1);
    var turned = withUnits(List.of(List.of(new Cell(at, DIRT, AIR))));

    assertEquals(
        "R-RCPT-35", ruleOf(index.check(ROLLBACK, turned, List.of(), List.of(0)).orElseThrow()));
  }

  @Test
  void aVerifiedInverseCannotAlsoExpectTurnedSoil() {
    var first = new Position(0, 0, 0);
    var second = new Position(1, 0, 0);
    var grass = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));
    var apply =
        new TransactionRequest(
            PLAN + ":" + NAMED,
            "minecraft:overworld",
            1728600,
            Map.of(),
            List.of(List.of(new Cell(first, AIR, grass), new Cell(second, STONE, AIR))));
    var index = new CellIndex(NAMED, apply, 2);
    var id = Optional.of(TransactionState.idOf(apply.key()));
    var mixed =
        withUnits(List.of(List.of(new Cell(second, AIR, STONE, id), new Cell(first, DIRT, AIR))));

    assertEquals(
        "R-RCPT-35", ruleOf(index.check(ROLLBACK, mixed, List.of(), List.of(0)).orElseThrow()));
  }

  @Test
  void acceptsTheReversalOfTheRequest() {
    assertEquals(Optional.empty(), broken(withUnits(reversed(applied()))));
  }

  @Test
  void refusesAnotherDimensionBeforeAnythingAboutTheCells() {
    TransactionRequest rollback = withUnits(List.of(List.of(cell(9))));
    var nether =
        new TransactionRequest(
            rollback.key(),
            "minecraft:the_nether",
            rollback.notAfterTick(),
            Map.of(),
            rollback.units());

    assertEquals(Optional.of("R-RCPT-32"), broken(nether));
  }

  @Test
  void refusesUnitsOfTheSameCellsInTheSameOrderGroupedAnotherWay() {
    // The cells are the reversal's, [4, 3, 2, 1, 0], in units of 1, 3 and 1 and not 1, 2 and 2.
    List<List<Cell>> units = reversed(applied());
    var regrouped = new ArrayList<List<Cell>>();
    regrouped.add(units.get(0));
    regrouped.add(List.of(units.get(1).get(0), units.get(1).get(1), units.get(2).get(0)));
    regrouped.add(List.of(units.get(2).get(1)));

    assertEquals(Optional.of("R-RCPT-200"), broken(withUnits(regrouped)));
  }

  @Test
  void refusesAnotherCountOfCellsAsUnitsThatAreNotTheReverse() {
    List<List<Cell>> units = reversed(applied());
    var fewer = new ArrayList<>(units);
    fewer.set(2, List.of(units.get(2).get(0)));

    var more = new ArrayList<>(units);
    more.add(List.of(cell(9)));

    assertEquals(Optional.of("R-RCPT-200"), broken(withUnits(fewer)));
    assertEquals(Optional.of("R-RCPT-200"), broken(withUnits(more)));
  }

  @Test
  void refusesACellAtAnotherPositionWhereverItIs() {
    for (int flat = 0; flat < 5; flat++) {
      List<List<Cell>> units = reversed(applied());
      var moved = with(units, flat, new Cell(new Position(8, 0, 0), STONE, AIR));

      assertEquals(Optional.of("R-RCPT-200"), broken(withUnits(moved)), "cell " + flat);
    }
  }

  @Test
  void refusesACellThatDiffersOnlyInOneAxisOfItsPosition() {
    for (int flat = 0; flat < 5; flat++) {
      List<List<Cell>> units = reversed(applied());
      Cell at = units.stream().flatMap(List::stream).toList().get(flat);
      Position p = at.at();
      var moves =
          Map.of(
              "x", new Position(p.x() + 1, p.y(), p.z()),
              "y", new Position(p.x(), p.y() + 1, p.z()),
              "z", new Position(p.x(), p.y(), p.z() + 1));

      for (var move : moves.entrySet()) {
        var moved = with(units, flat, new Cell(move.getValue(), at.expect(), at.write()));

        assertEquals(
            Optional.of("R-RCPT-200"),
            broken(withUnits(moved)),
            "cell " + flat + " moved in " + move.getKey());
      }
    }
  }

  @Test
  void refusesAWrongExpectOrWriteInTheLastCellAsInTheFirst() {
    for (int flat : List.of(0, 4)) {
      List<List<Cell>> units = reversed(applied());
      Cell at = units.stream().flatMap(List::stream).toList().get(flat);

      var expect = with(units, flat, new Cell(at.at(), DIRT, at.write()));
      var write = with(units, flat, new Cell(at.at(), at.expect(), DIRT));

      assertEquals(Optional.of("R-RCPT-35"), broken(withUnits(expect)), "cell " + flat);
      assertEquals(Optional.of("R-RCPT-36"), broken(withUnits(write)), "cell " + flat);
    }
  }

  @Test
  void refusesAContentTheNamedRequestNeverHeldAsOneItHeldAnother() {
    // Stone is in the named request, so a write of stone is a content it held, and it is still not
    // the content the named cell expected.
    List<List<Cell>> units = reversed(applied());
    Cell at = units.get(1).get(0);

    var held = with(units, 1, new Cell(at.at(), at.expect(), at.expect()));
    var unheld = with(units, 1, new Cell(at.at(), at.expect(), DIRT));

    assertEquals(Optional.of("R-RCPT-36"), broken(withUnits(held)));
    assertEquals(Optional.of("R-RCPT-36"), broken(withUnits(unheld)));
  }

  @Test
  void reportsTheFirstCellThatBreaksARuleAndItsExpectBeforeItsWrite() {
    List<List<Cell>> units = reversed(applied());
    Cell second = units.stream().flatMap(List::stream).toList().get(1);
    Cell fourth = units.stream().flatMap(List::stream).toList().get(3);

    var writeThenExpect =
        with(
            with(units, 1, new Cell(second.at(), second.expect(), DIRT)),
            3,
            new Cell(fourth.at(), DIRT, fourth.write()));
    var both = with(units, 1, new Cell(second.at(), DIRT, DIRT));

    assertEquals(Optional.of("R-RCPT-36"), broken(withUnits(writeThenExpect)));
    assertEquals(Optional.of("R-RCPT-35"), broken(withUnits(both)));
  }

  @Test
  void reportsTheOrderOfTheCellsBeforeAContentThatBrokeEarlier() {
    List<List<Cell>> units = reversed(applied());
    Cell first = units.get(0).get(0);
    var contentThenPosition =
        with(
            with(units, 0, new Cell(first.at(), DIRT, first.write())),
            4,
            new Cell(new Position(8, 0, 0), STONE, AIR));

    assertEquals(Optional.of("R-RCPT-200"), broken(withUnits(contentThenPosition)));
  }

  // After random edits to a correct reversal, the index names the rule that a comparison of the
  // two requests as lists names. The lists are the definition of the rules, and what the reader did
  // before it checked cell by cell.
  @Test
  void namesTheRuleThatAComparisonOfBothRequestsAsListsNames() {
    int broken = 0;
    for (int i = 0; i < CASES; i++) {
      var random = new SplittableRandom(SEED + i);
      TransactionRequest named = randomApplied(random);
      TransactionRequest edited = edited(named, random);

      Optional<String> expected = reference(named, edited);
      Optional<String> actual =
          new CellIndex(NAMED, named, named.cellCount())
              .check(
                  ROLLBACK, edited, List.of(), RollbackRequest.plainReverse(named.units().size()))
              .map(CellIndexTest::ruleOf);

      assertEquals(expected, actual, "case " + i);
      broken += actual.isPresent() ? 1 : 0;
    }

    assertTrue(broken > CASES / 2, "the edits should break a rule often, " + broken + " did");
  }

  // One to four units of one to three cells, at increasing x, each with contents from the pool.
  private static TransactionRequest randomApplied(SplittableRandom random) {
    var units = new ArrayList<List<Cell>>();
    int x = 0;
    for (int u = 1 + random.nextInt(4); u > 0; u--) {
      var cells = new ArrayList<Cell>();
      for (int c = 1 + random.nextInt(3); c > 0; c--) {
        cells.add(new Cell(new Position(x++, 0, 0), pick(random), pick(random)));
      }
      units.add(cells);
    }
    return new TransactionRequest(
        PLAN + ":r-000000000001", "minecraft:overworld", 1728600, MASKS, units);
  }

  private static Content pick(SplittableRandom random) {
    return POOL.get(random.nextInt(POOL.size()));
  }

  // The reversal of the request with up to two random edits.
  private static TransactionRequest edited(TransactionRequest named, SplittableRandom random) {
    var units = new ArrayList<List<Cell>>();
    for (List<Cell> unit : reversed(named)) {
      units.add(new ArrayList<>(unit));
    }

    String dimension = named.dimension();
    var masks = named.masks();
    for (int edits = random.nextInt(3); edits > 0; edits--) {
      List<Cell> unit = units.get(random.nextInt(units.size()));
      int at = random.nextInt(unit.size());
      Cell cell = unit.get(at);
      switch (random.nextInt(EDITS)) {
        case 0 -> unit.set(at, new Cell(cell.at(), pick(random), cell.write()));
        case 1 -> unit.set(at, new Cell(cell.at(), cell.expect(), pick(random)));
        case 2 ->
            unit.set(
                at, new Cell(new Position(random.nextInt(8), 0, 0), cell.expect(), cell.write()));
        case 3 -> {
          List<Cell> other = units.get(random.nextInt(units.size()));
          int otherAt = random.nextInt(other.size());
          unit.set(at, other.get(otherAt));
          other.set(otherAt, cell);
        }
        case 4 -> {
          // A request keeps one cell at least.
          if (unit.size() > 1 || units.size() > 1) {
            unit.remove(at);
            units.removeIf(List::isEmpty);
          }
        }
        case 5 -> unit.add(new Cell(cell.at(), cell.write(), cell.expect()));
        case 6 -> {
          // A cell moved to the front of the next unit, which regroups the same cells.
          int next = Math.min(units.indexOf(unit) + 1, units.size() - 1);
          units.get(next).add(0, unit.remove(unit.size() - 1));
          units.removeIf(List::isEmpty);
        }
        default -> {
          dimension = random.nextBoolean() ? "minecraft:the_nether" : dimension;
          masks = MASK_EDITS.get(random.nextInt(MASK_EDITS.size()));
        }
      }
    }
    return new TransactionRequest(
        PLAN + ":r-000000000002", dimension, named.notAfterTick(), masks, units);
  }

  // The masks rule as it reads: the same members, and for each the named mask or that mask with
  // exactly one property after its own.
  private static boolean masksFollow(Map<String, Mask> named, Map<String, Mask> rollback) {
    if (!named.keySet().equals(rollback.keySet())) {
      return false;
    }

    for (String block : named.keySet()) {
      Mask mask = named.get(block);
      Mask sent = rollback.get(block);
      if (mask == null || sent == null) {
        return false;
      }

      List<String> longer = new ArrayList<>(mask.properties());
      boolean equal = sent.properties().equals(mask.properties());
      for (String extra : List.of("up", "waterlogged")) {
        longer.add(extra);
        equal |= sent.properties().equals(longer);
        longer.remove(longer.size() - 1);
      }
      if (!equal
          || !sent.fields().equals(mask.fields())
          || !sent.transition().equals(mask.transition())) {
        return false;
      }
    }
    return true;
  }

  // The rules as the requests compare when both are held as lists of cells.
  private static Optional<String> reference(TransactionRequest named, TransactionRequest rollback) {
    if (!rollback.dimension().equals(named.dimension())) {
      return Optional.of("R-RCPT-32");
    }

    if (!masksFollow(named.masks(), rollback.masks())) {
      return Optional.of("R-RCPT-175");
    }

    var reversed = new ArrayList<Cell>();
    for (List<Cell> unit : named.units().reversed()) {
      reversed.addAll(unit.reversed());
    }
    List<Cell> cells = rollback.units().stream().flatMap(List::stream).toList();
    List<Integer> sizes = rollback.units().stream().map(List::size).toList();
    List<Integer> reversedSizes = named.units().stream().map(List::size).toList().reversed();
    boolean samePositions =
        reversed.stream().map(Cell::at).toList().equals(cells.stream().map(Cell::at).toList());
    if (!reversedSizes.equals(sizes) || !samePositions) {
      return Optional.of("R-RCPT-200");
    }

    for (int i = 0; i < cells.size(); i++) {
      if (!cells.get(i).expect().equals(reversed.get(i).write())) {
        return Optional.of("R-RCPT-35");
      }

      if (!cells.get(i).write().equals(reversed.get(i).expect())) {
        return Optional.of("R-RCPT-36");
      }
    }
    return Optional.empty();
  }

  @Test
  void failsWhenTheRequestHasOtherCellsThanTheReaderCounted() {
    TransactionRequest applied = applied();

    assertThrows(EngineFault.class, () -> new CellIndex(NAMED, applied, applied.cellCount() - 1));
    assertThrows(EngineFault.class, () -> new CellIndex(NAMED, applied, applied.cellCount() + 1));
  }
}

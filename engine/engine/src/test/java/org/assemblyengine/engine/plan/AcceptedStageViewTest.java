package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.directory.BlockFamily;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// Pins the plan as a stage sends it: the stage's units, the `confirm` cells with the first stage
/// alone, the owners of those cells alone, and the supports of the stage's own request, and the
/// view a receipt applied, which is empty when its stage and the plan's stages disagree.
class AcceptedStageViewTest {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final Position A = new Position(0, 0, 0);
  private static final Position B = new Position(1, 0, 0);
  private static final Position C = new Position(2, 0, 0);
  private static final Position ADOPTED = new Position(5, 0, 0);

  private static Cell cell(Position at) {
    return new Cell(at, AIR, STONE);
  }

  // Three units of a cell each, an adopted cell, and an owner for each of the four cells.
  private static PlanReading.Accepted plan() {
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    for (Position at : List.of(A, B, C, ADOPTED)) {
      owners.put(at, new PlanCell.Owner("floor", PlanCell.Role.BASE));
    }

    return new PlanReading.Accepted(
        "p-0000000000000001",
        "minecraft:overworld",
        new PlanReading.Origin("sha256:" + "0".repeat(64), "sha256:" + "0".repeat(64)),
        false,
        new PlanReading.Cells(
            List.of(List.of(cell(A)), List.of(cell(B)), List.of(cell(C))),
            List.of(new PlanReading.Confirm(ADOPTED, STONE, "floor")),
            List.of(),
            owners,
            Map.of()),
        new PlanReading.Declared(
            new TreeSet<>(List.of("floor")),
            new TreeMap<>(Map.of("core:base", PlanCell.Role.BASE))),
        new PlanReading.Supports(
            List.of(), List.of(List.of(new Position(0, -1, 0)), List.of(new Position(2, -1, 0)))),
        Optional.empty(),
        new PlanReading.Releases(List.of(), 0),
        Set.of(),
        new PlanReading.PlanMetadata(new TreeMap<>(), List.of(), List.of()));
  }

  private static PlanReading.Accepted plan(Staging staging) {
    var base = plan();
    return new PlanReading.Accepted(
        base.planId(),
        base.dimension(),
        base.origin(),
        base.blocking(),
        base.cells(),
        base.declared(),
        base.supports(),
        Optional.of(staging),
        base.releases(),
        base.floating(),
        base.metadata());
  }

  // The units split into the stages [2, 1].
  private static PlanReading.Accepted staged() {
    return plan(new Staging(2, List.of(2, 1)));
  }

  @Test
  void aStageHoldsTheUnitsAfterTheStagesBeforeItAndNoOther() {
    assertEquals(List.of(List.of(cell(A)), List.of(cell(B))), staged().stage(0).cells().units());
    assertEquals(List.of(List.of(cell(C))), staged().stage(1).cells().units());
  }

  @Test
  void theConfirmCellsAreTheFirstStagesAlone() {
    assertEquals(
        List.of(new PlanReading.Confirm(ADOPTED, STONE, "floor")),
        staged().stage(0).cells().confirms());
    assertEquals(List.of(), staged().stage(1).cells().confirms());
  }

  @Test
  void theReleasesAreTheFirstStagesAlone() {
    PlanReading.Accepted plan = staged();
    var releasing =
        new PlanReading.Accepted(
            plan.planId(),
            plan.dimension(),
            plan.origin(),
            plan.blocking(),
            plan.cells(),
            plan.declared(),
            plan.supports(),
            plan.staging(),
            new PlanReading.Releases(List.of("gate", "wall"), 0),
            plan.floating(),
            plan.metadata());

    // Only the first stage's merge retires the released records.
    assertEquals(List.of("gate", "wall"), releasing.stage(0).releases().names());
    assertEquals(List.of(), releasing.stage(1).releases().names());
    assertEquals(List.of("gate", "wall"), releasing.releases().names());
  }

  @Test
  void aStageKeepsTheOwnersOfItsOwnCellsAlone() {
    assertEquals(Set.of(A, B, ADOPTED), staged().stage(0).cells().owners().keySet());
    assertEquals(Set.of(C), staged().stage(1).cells().owners().keySet());
  }

  @Test
  void aStageHasTheSupportsOfItsOwnRequest() {
    assertEquals(List.of(new Position(0, -1, 0)), staged().stage(0).supports());
    assertEquals(List.of(new Position(2, -1, 0)), staged().stage(1).supports());
  }

  @Test
  void aPlanHasNoStageWhenItHasNoStagesOrNotThatOne() {
    assertThrows(IllegalArgumentException.class, () -> plan().stage(0));
    assertThrows(IllegalArgumentException.class, () -> staged().stage(2));
    assertThrows(IllegalArgumentException.class, () -> staged().stage(-1));
  }

  @Test
  void aReceiptWithAStageIsTheViewOfThatStageOfAPlanThatHasIt() {
    var whole = staged();
    assertEquals(Optional.of(whole.stage(1)), whole.request(OptionalInt.of(1)));
    var first = whole.request(OptionalInt.of(0)).orElseThrow();
    assertEquals(OptionalInt.of(0), first.stageNumber());
    assertEquals(List.of(List.of(cell(A)), List.of(cell(B))), first.cells().units());
  }

  @Test
  void aReceiptWithNoStageIsTheWholePlanOfAPlanWithNoStages() {
    PlanReading.Accepted whole = plan();

    var request = whole.request(OptionalInt.empty()).orElseThrow();
    assertEquals(OptionalInt.empty(), request.stageNumber());
    assertSame(whole.cells(), request.cells());
    assertSame(whole.metadata(), request.metadata());
  }

  // A plan made with `--stage` that holds no unit has `stages` empty, so
  // its index-only receipt has no stage and is the receipt of the whole plan.
  @Test
  void aReceiptWithNoStageIsTheWholePlanOfAPlanWhoseStagesAreEmpty() {
    var base = plan();
    var whole =
        new PlanReading.Accepted(
            base.planId(),
            base.dimension(),
            base.origin(),
            base.blocking(),
            new PlanReading.Cells(
                List.of(),
                base.cells().confirms(),
                List.of(),
                Map.of(ADOPTED, base.cells().owners().get(ADOPTED)),
                Map.of()),
            base.declared(),
            new PlanReading.Supports(List.of(), List.of()),
            Optional.of(new Staging(100, List.of())),
            new PlanReading.Releases(List.of("old"), 42),
            base.floating(),
            base.metadata());

    var request = whole.request(OptionalInt.empty()).orElseThrow();
    assertEquals(OptionalInt.empty(), request.stageNumber());
    assertSame(whole.cells(), request.cells());
    assertSame(whole.releases(), request.releases());
    assertEquals(Optional.empty(), whole.request(OptionalInt.of(0)));
  }

  @Test
  void aReceiptAndAPlanThatDisagreeAboutStagesHaveNoView() {
    // A stage on a plan with no such stage, and none on a plan that has stages.
    assertEquals(Optional.empty(), staged().request(OptionalInt.of(2)));
    assertEquals(Optional.empty(), plan().request(OptionalInt.of(0)));
    assertEquals(Optional.empty(), staged().request(OptionalInt.empty()));
  }

  @Test
  void aNegativeReceiptStageThrowsForEveryPlanStageCount() {
    assertThrows(IllegalArgumentException.class, () -> plan().request(OptionalInt.of(-1)));
    assertThrows(
        IllegalArgumentException.class,
        () -> plan(new Staging(100, List.of())).request(OptionalInt.of(-1)));
    assertThrows(IllegalArgumentException.class, () -> staged().request(OptionalInt.of(-1)));
  }

  @Test
  void aStageHoldsTheCoOwnersOfItsOwnCellsAlone() {
    var base = staged();
    var coOwners =
        Map.of(
            A, List.of("wall"),
            C, List.of("gate"),
            ADOPTED, List.of("path"));
    var plan =
        new PlanReading.Accepted(
            base.planId(),
            base.dimension(),
            base.origin(),
            base.blocking(),
            new PlanReading.Cells(
                base.cells().units(),
                base.cells().confirms(),
                base.cells().conflicts(),
                base.cells().owners(),
                coOwners),
            base.declared(),
            base.supports(),
            base.staging(),
            base.releases(),
            base.floating(),
            base.metadata());

    assertEquals(
        Map.of(A, List.of("wall"), ADOPTED, List.of("path")), plan.stage(0).cells().coOwners());
    assertEquals(Map.of(C, List.of("gate")), plan.stage(1).cells().coOwners());
  }

  @Test
  void projectionRetainsPlanDataAndClearsConflicts() {
    var base = staged();
    var view = new PlanReading.View("view", "top", A, C);
    var families = new TreeMap<String, BlockFamily>();
    families.put("stone", new BlockFamily("states", "traits"));
    var plan =
        new PlanReading.Accepted(
            base.planId(),
            base.dimension(),
            base.origin(),
            base.blocking(),
            new PlanReading.Cells(
                base.cells().units(),
                base.cells().confirms(),
                List.of(B),
                base.cells().owners(),
                base.cells().coOwners()),
            base.declared(),
            base.supports(),
            base.staging(),
            new PlanReading.Releases(List.of("old"), 42),
            base.floating(),
            new PlanReading.PlanMetadata(families, List.of("data/a"), List.of(view)));

    var first = plan.stage(0);
    var second = plan.stage(1);

    assertEquals(42, first.releases().through());
    assertEquals(0, second.releases().through());

    assertEquals(List.of(), first.cells().conflicts());
    assertEquals(List.of(), second.cells().conflicts());

    assertEquals(OptionalInt.of(1), second.stageNumber());
    assertSame(plan.origin(), second.origin());
    assertSame(plan.declared(), second.declared());
    assertSame(plan.metadata(), second.metadata());
    assertEquals(plan.families(), second.metadata().families());
    assertEquals(List.of("data/a"), second.metadata().dataFiles());
    assertEquals(List.of(view), second.metadata().views());
  }

  @Test
  void copiesInputsAndExposesImmutableCollections() {
    var base = staged();
    var plan = planAfterClearingInputs(base);

    assertEquals(List.of(List.of(cell(A))), plan.cells().units());
    assertEquals(List.of(List.of(A)), plan.supports().stages());
    assertEquals(base.cells().owners(), plan.cells().owners());
    assertEquals(Map.of(A, List.of("wall")), plan.cells().coOwners());

    // These names sort differently in UTF-16 and code point order.
    assertEquals(List.of("\uE000", "\uD800\uDC00"), List.copyOf(plan.declared().elements()));
    assertEquals(List.of("\uE000", "\uD800\uDC00"), List.copyOf(plan.declared().roles().keySet()));
    assertEquals(List.of("\uE000", "\uD800\uDC00"), List.copyOf(plan.families().keySet()));

    assertEquals(base.cells().confirms(), plan.cells().confirms());
    assertEquals(List.of(B), plan.cells().conflicts());
    assertEquals(List.of(C), plan.supports().whole());

    assertEquals(List.of("old"), plan.releases().names());
    assertEquals(List.of("data/a"), plan.dataFiles());
    assertEquals(List.of(new PlanReading.View("view", "top", A, C)), plan.views());

    assertImmutableCollections(plan);
  }

  /// Clears the inner lists as well as their containers to expose shallow copies.
  private static PlanReading.Accepted planAfterClearingInputs(PlanReading.Accepted base) {
    var unit = new ArrayList<>(base.cells().units().getFirst());
    List<List<Cell>> units = new ArrayList<>(List.of(unit));
    var stageSupport = new ArrayList<>(List.of(A));
    List<List<Position>> stageSupports = new ArrayList<>(List.of(stageSupport));

    var owners = new LinkedHashMap<>(base.cells().owners());
    var coOwners = new LinkedHashMap<Position, List<String>>();
    coOwners.put(A, List.of("wall"));
    var elements = new TreeSet<>(Set.of("\uE000", "\uD800\uDC00"));
    var roles = new TreeMap<String, PlanCell.Role>();
    roles.put("\uE000", new PlanCell.Role("\uE000", "body", true));
    roles.put("\uD800\uDC00", new PlanCell.Role("\uD800\uDC00", "body", false));

    var families = new TreeMap<String, BlockFamily>();
    families.put("\uE000", new BlockFamily("a", "b"));
    families.put("\uD800\uDC00", new BlockFamily("c", "d"));

    var confirms = new ArrayList<>(base.cells().confirms());
    var conflicts = new ArrayList<>(List.of(B));
    var supports = new ArrayList<>(List.of(C));
    var releases = new ArrayList<>(List.of("old"));
    var dataFiles = new ArrayList<>(List.of("data/a"));
    var views = new ArrayList<>(List.of(new PlanReading.View("view", "top", A, C)));

    var plan =
        new PlanReading.Accepted(
            base.planId(),
            base.dimension(),
            base.origin(),
            base.blocking(),
            new PlanReading.Cells(units, confirms, conflicts, owners, coOwners),
            new PlanReading.Declared(elements, roles),
            new PlanReading.Supports(supports, stageSupports),
            base.staging(),
            new PlanReading.Releases(releases, base.releases().through()),
            base.floating(),
            new PlanReading.PlanMetadata(families, dataFiles, views));

    unit.clear();
    units.clear();

    stageSupport.clear();
    stageSupports.clear();

    owners.clear();
    coOwners.clear();
    elements.clear();
    roles.clear();
    families.clear();

    confirms.clear();
    conflicts.clear();
    supports.clear();
    releases.clear();
    dataFiles.clear();
    views.clear();
    return plan;
  }

  private static void assertImmutableCollections(PlanReading.Accepted plan) {
    assertThrows(
        UnsupportedOperationException.class, () -> plan.cells().units().getFirst().clear());
    assertThrows(UnsupportedOperationException.class, () -> plan.cells().units().clear());
    assertThrows(
        UnsupportedOperationException.class, () -> plan.supports().stages().getFirst().clear());
    assertThrows(UnsupportedOperationException.class, () -> plan.supports().stages().clear());

    assertThrows(UnsupportedOperationException.class, () -> plan.cells().owners().clear());
    assertThrows(UnsupportedOperationException.class, () -> plan.cells().coOwners().clear());
    assertThrows(UnsupportedOperationException.class, () -> plan.declared().elements().clear());
    assertThrows(UnsupportedOperationException.class, () -> plan.declared().roles().clear());
    assertThrows(UnsupportedOperationException.class, () -> plan.families().clear());

    assertThrows(UnsupportedOperationException.class, () -> plan.cells().confirms().clear());
    assertThrows(UnsupportedOperationException.class, () -> plan.cells().conflicts().clear());
    assertThrows(UnsupportedOperationException.class, () -> plan.supports().whole().clear());

    assertThrows(UnsupportedOperationException.class, () -> plan.releases().names().clear());
    assertThrows(UnsupportedOperationException.class, () -> plan.dataFiles().clear());
    assertThrows(UnsupportedOperationException.class, () -> plan.views().clear());
  }

  @Test
  void claimsExcludeConfirmsAndUnscopedRoles() {
    var base = staged();

    var scoped = new PlanCell.Role("scoped", "body", true);
    var unscoped = new PlanCell.Role("unscoped", "body", false);
    var roles = new TreeMap<String, PlanCell.Role>();
    roles.put(scoped.name(), scoped);
    roles.put(unscoped.name(), unscoped);

    var owners =
        Map.of(
            A, new PlanCell.Owner("floor", scoped),
            B, new PlanCell.Owner("floor", unscoped),
            ADOPTED, new PlanCell.Owner("floor", scoped));

    var plan =
        new PlanReading.Accepted(
            base.planId(),
            base.dimension(),
            base.origin(),
            base.blocking(),
            new PlanReading.Cells(
                base.cells().units(),
                base.cells().confirms(),
                base.cells().conflicts(),
                owners,
                Map.of()),
            new PlanReading.Declared(base.declared().elements(), roles),
            base.supports(),
            base.staging(),
            base.releases(),
            base.floating(),
            base.metadata());

    assertEquals(Map.of(A, "scoped"), plan.cells().scopedWrites());
    assertThrows(UnsupportedOperationException.class, () -> plan.cells().scopedWrites().clear());
  }
}

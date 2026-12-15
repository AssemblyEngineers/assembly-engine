package org.assemblyengine.engine.index;

import static org.assemblyengine.engine.index.IndexSites.base;
import static org.assemblyengine.engine.index.IndexSites.owner;
import static org.assemblyengine.engine.index.IndexSites.planOf;
import static org.assemblyengine.engine.index.IndexSites.scoped;
import static org.assemblyengine.engine.index.IndexSites.withScoped;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.plan.core.PlanCell;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// Pins the read-side index predicates for foreign records, claims, releases and released chunks.
class IndexPredicateTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String OVERWORLD = "minecraft:overworld";
  private static final Position A = new Position(0, 0, 0);
  private static final Position B = new Position(1, 0, 0);
  private static final Position C = new Position(2, 0, 0);
  // A cell of the chunk east of A's.
  private static final Position FAR = new Position(16, 0, 0);
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());

  // A plan that writes the cells, owned as `owners` gives, in a site of the elements.
  private static PlanReading.Accepted claims(
      Map<String, PlanCell.Role> roles,
      Set<String> elements,
      Map<Position, PlanCell.Owner> owners) {
    List<Cell> unit = owners.keySet().stream().map(at -> new Cell(at, AIR, STONE)).toList();
    return planOf(PLAN, List.of(unit), List.of(), elements, roles, owners);
  }

  @Test
  void aRecordOfAReleasedElementIsNotForeignToThePlanThatReleasesIt() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("floor", 1, "gate", 2, "wall", 3)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            4,
            2,
            new TreeMap<>(),
            "r-000000000002");
    var chunk = Chunk.of(OVERWORLD, A);
    // gate's live record of A, wall's of B.
    var view =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(
                Map.of(
                    chunk.path(),
                    List.of(IndexRecord.live(A, 1, 2, 1), IndexRecord.live(B, 1, 3, 1)))),
            List.of());
    List<List<Cell>> writes = List.of(List.of(new Cell(A, AIR, STONE), new Cell(B, AIR, STONE)));

    PlanReading.Accepted releasingGate =
        IndexSites.releasing(
            planOf(PLAN, writes, List.of(), Set.of("floor"), base(), Map.of()), List.of("gate"));
    PlanReading.Accepted releasingBoth =
        IndexSites.releasing(
            planOf(PLAN, writes, List.of(), Set.of("floor"), base(), Map.of()),
            List.of("gate", "wall"));

    // Foreign to the elements and releases together, so wall's record of B, which the plan does
    // not name or release, is the conflict a plan made before wall was applied meets.
    assertEquals(
        List.of(true, false),
        List.of(
            IndexChange.touchesForeign(view, releasingGate),
            IndexChange.touchesForeign(view, releasingBoth)));
  }

  @Test
  void aConfirmCellHeldForAnUnreleasedElementIsForeign() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("floor", 1)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            2,
            2,
            new TreeMap<>(),
            "r-000000000001");
    var chunk = Chunk.of(OVERWORLD, A);
    var view =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(Map.of(chunk.path(), List.of(IndexRecord.live(A, 1, 1, 1)))),
            List.of());
    PlanReading.Accepted adopting =
        planOf(
            PLAN,
            List.of(),
            List.of(new PlanReading.Confirm(A, STONE, "wall")),
            Set.of("wall"),
            base(),
            Map.of());

    assertTrue(IndexChange.touchesForeign(view, adopting));
  }

  @Test
  void theChunksOfTheHeldRecordsOfTheReleasedElementsAreThoseTheViewHoldsInCoordinateOrder() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("floor", 1, "gate", 2)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            3,
            2,
            new TreeMap<>(),
            "r-000000000002");
    var far = new Position(-16, 0, 0);
    var view =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(
                Map.of(
                    Chunk.of(OVERWORLD, A).path(), List.of(IndexRecord.live(A, 1, 2, 1)),
                    Chunk.of(OVERWORLD, FAR).path(),
                        List.of(new IndexRecord(16, 0, 0, 1, 1, 1, 0, List.of(2))),
                    Chunk.of(OVERWORLD, far).path(),
                        List.of(new IndexRecord(-16, 0, 0, 1, 2, 1, 2, List.of())),
                    Chunk.of(OVERWORLD, new Position(32, 0, 0)).path(),
                        List.of(new IndexRecord(32, 0, 0, 1, 1, 1, 0, List.of())))),
            List.of());

    // A live record held as owner, a live record co-held, a retired one that no longer counts, and
    // one of floor alone: the first two chunks count, ascending by cx.
    assertEquals(
        List.of(Chunk.of(OVERWORLD, A), Chunk.of(OVERWORLD, FAR)),
        view.releasedChunks(List.of("gate")));
    assertEquals(List.of(), view.releasedChunks(List.of("ghost")));
    assertEquals(List.of(), view.releasedChunks(List.of()));
  }

  @Test
  void aRecordAScopedClaimRetainsIsNotForeignButOneOfTheClaimsOwnRoleIs() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("floor", 1, "wall", 2)),
            new TreeMap<>(
                Map.of(
                    "core:base", new IndexManifest.Role("body", 1, false),
                    "core:glaze", new IndexManifest.Role("surface", 2, true))),
            3,
            3,
            new TreeMap<>(),
            "r-000000000002");
    var chunk = Chunk.of(OVERWORLD, A);
    // floor's live records: A under core:base, B under core:glaze, C under core:base.
    var view =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(
                Map.of(
                    chunk.path(),
                    List.of(
                        IndexRecord.live(A, 1, 1, 1),
                        IndexRecord.live(B, 2, 1, 1),
                        IndexRecord.live(C, 1, 1, 1)))),
            List.of());
    var roles = withScoped("core:glaze");
    var glaze = new PlanCell.Owner("wall", scoped("core:glaze"));

    // floor is foreign to a site of wall alone. A claim of core:glaze at A retains floor's record
    // under core:base; at B it replaces floor's own-role record, which is foreign; and a cell that
    // is no claim at C keeps its record foreign.
    assertEquals(
        List.of(false, true, true),
        List.of(
            IndexChange.touchesForeign(view, claims(roles, Set.of("wall"), Map.of(A, glaze))),
            IndexChange.touchesForeign(view, claims(roles, Set.of("wall"), Map.of(B, glaze))),
            IndexChange.touchesForeign(
                view, claims(roles, Set.of("wall"), Map.of(C, owner("wall"))))));

    // The plan's claims are the cells owned under a scoped role.
    assertEquals(
        Map.of(A, "core:glaze"),
        claims(roles, Set.of("wall"), Map.of(A, glaze, C, owner("wall"))).cells().claims());
  }

  @Test
  void aConfirmCellOwnedUnderAScopedRoleIsNoClaim() {
    // The plan reader accepts a confirm cell under a scoped role, which adopts a cell in place
    // and replaces nothing, so it retains nothing and its merge retires every live record there.
    var glaze = new PlanCell.Owner("wall", scoped("core:glaze"));
    PlanReading.Accepted adopting =
        planOf(
            PLAN,
            List.of(List.of(new Cell(B, AIR, STONE))),
            List.of(new PlanReading.Confirm(A, STONE, "wall")),
            Set.of("wall"),
            withScoped("core:glaze"),
            Map.of(A, glaze, B, owner("wall")));

    assertEquals(Map.of(), adopting.cells().claims());
  }

  @Test
  void theActiveClaimOfAReleasedElementIsNoSecondClaimButOneItOnlyCoOwnsIs() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("paint", 1, "stripe", 2)),
            new TreeMap<>(
                Map.of(
                    "core:base", new IndexManifest.Role("body", 1, false),
                    "core:glaze", new IndexManifest.Role("surface", 2, true))),
            3,
            3,
            new TreeMap<>(),
            "r-000000000002");
    var chunk = Chunk.of(OVERWORLD, A);
    // paint holds the active claim at A, stripe holds one at B and paint co-owns it.
    var view =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(
                Map.of(
                    chunk.path(),
                    List.of(
                        IndexRecord.live(A, 2, 1, 1), IndexRecord.live(B, 2, 2, 1, List.of(1))))),
            List.of());
    var roles = withScoped("core:glaze", "core:sign");
    var sign = new PlanCell.Owner("wall", scoped("core:sign"));

    // The claim at A meets a second claim until the plan releases paint, and the claim at B meets
    // one unless the plan releases stripe, the record's element.
    assertEquals(
        List.of(true, false, true, false),
        List.of(
            IndexChange.touchesClaimed(view, claims(roles, Set.of("wall"), Map.of(A, sign))),
            IndexChange.touchesClaimed(
                view,
                IndexSites.releasing(
                    claims(roles, Set.of("wall"), Map.of(A, sign)), List.of("paint"))),
            IndexChange.touchesClaimed(
                view,
                IndexSites.releasing(
                    claims(roles, Set.of("wall"), Map.of(B, sign)), List.of("paint"))),
            IndexChange.touchesClaimed(
                view,
                IndexSites.releasing(
                    claims(roles, Set.of("wall"), Map.of(B, sign)), List.of("stripe")))));
  }

  @Test
  void aLiveRecordOfAReleasedElementAfterThePointThePlanReleasedFromIsReleasedSince() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("gate", 1, "wall", 2)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            3,
            2,
            new TreeMap<>(),
            "r-000000000003");
    var chunk = Chunk.of(OVERWORLD, A);
    var d = new Position(3, 0, 0);
    // gate holds a record from r-1 at A and one from r-3 at B; wall holds one from r-3 at C, and
    // at D, which gate co-owns.
    var view =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(
                Map.of(
                    chunk.path(),
                    List.of(
                        IndexRecord.live(A, 1, 1, 1),
                        IndexRecord.live(B, 1, 1, 3),
                        IndexRecord.live(C, 1, 2, 3),
                        IndexRecord.live(d, 1, 2, 3, List.of(1))))),
            List.of());
    var plan = claims(withScoped(), Set.of("floor"), Map.of());

    List<Boolean> found =
        List.of(
            // A record with a `since` after `released_through` is found, one at or before it is
            // not, and a co-owner counts.
            IndexChange.releasedSince(view, IndexSites.releasing(plan, List.of("gate"), 2)),
            IndexChange.releasedSince(view, IndexSites.releasing(plan, List.of("gate"), 3)),
            IndexChange.releasedSince(view, IndexSites.releasing(plan, List.of("wall"), 2)),
            IndexChange.releasedSince(view, IndexSites.releasing(plan, List.of("wall"), 3)),
            // A name the table does not hold has no record, and a plan that releases nothing has
            // nothing to be released since.
            IndexChange.releasedSince(view, IndexSites.releasing(plan, List.of("ghost"), 0)),
            IndexChange.releasedSince(view, plan));

    assertEquals(List.of(true, false, true, false, false, false), found);
  }

  @Test
  void aRecordOfAnElementThatStaysWhoseCoOwnerIsReleasedIsReleasedSinceToo() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("gate", 1, "wall", 2)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            3,
            2,
            new TreeMap<>(),
            "r-000000000004");
    var chunk = Chunk.of(OVERWORLD, A);
    // The only record after r-3 is wall's at B, which gate co-owns: gate's own record is from r-1.
    var view =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(
                Map.of(
                    chunk.path(),
                    List.of(
                        IndexRecord.live(A, 1, 1, 1), IndexRecord.live(B, 1, 2, 4, List.of(1))))),
            List.of());
    var plan = claims(withScoped(), Set.of("floor"), Map.of());

    // The co-owner's share of the cell is what a merge would retire, so the record counts when its
    // `since` is after the point and not when it is at it.
    assertEquals(
        List.of(true, false),
        List.of(
            IndexChange.releasedSince(view, IndexSites.releasing(plan, List.of("gate"), 3)),
            IndexChange.releasedSince(view, IndexSites.releasing(plan, List.of("gate"), 4))));
  }

  @Test
  void newerTombstonesDoNotMakeAReleaseStaleForOwnersOrCoOwners() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("gate", 1, "wall", 2)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            3,
            2,
            new TreeMap<>(),
            "r-000000000004");
    var chunk = Chunk.of(OVERWORLD, A);
    var view =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(
                Map.of(
                    chunk.path(),
                    List.of(
                        IndexRecord.live(A, 1, 1, 3).withUntil(4),
                        IndexRecord.live(B, 1, 2, 3, List.of(1)).withUntil(4)))),
            List.of());
    var plan = claims(withScoped(), Set.of("floor"), Map.of());

    assertEquals(
        List.of(false, false),
        List.of(
            IndexChange.releasedSince(view, IndexSites.releasing(plan, List.of("gate"), 2)),
            IndexChange.releasedSince(view, IndexSites.releasing(plan, List.of("wall"), 2))));
  }

  @Test
  void aScopedClaimOnTheActiveClaimOfAnotherScopedRoleIsASecondClaim() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("paint", 1)),
            new TreeMap<>(
                Map.of(
                    "core:base", new IndexManifest.Role("body", 1, false),
                    "core:glaze", new IndexManifest.Role("surface", 2, true))),
            2,
            3,
            new TreeMap<>(),
            "r-000000000002");
    var chunk = Chunk.of(OVERWORLD, A);
    // A holds a live record of core:glaze, B a retired one, and C a live record of core:base.
    var view =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(
                Map.of(
                    chunk.path(),
                    List.of(
                        IndexRecord.live(A, 2, 1, 1),
                        new IndexRecord(1, 0, 0, 2, 1, 1, 2, List.of()),
                        IndexRecord.live(C, 1, 1, 1)))),
            List.of());
    var roles = withScoped("core:glaze", "core:sign");
    var sign = new PlanCell.Owner("wall", scoped("core:sign"));

    // A claim of core:sign at A has a live record of core:glaze at its cell, so it is a second
    // claim; a claim of core:glaze itself replaces it, a retired record is no claim,
    // a record of an unscoped role is none either, and an unscoped owner at A claims nothing.
    assertEquals(
        List.of(true, false, false, false, false),
        List.of(
            IndexChange.touchesClaimed(view, claims(roles, Set.of("wall"), Map.of(A, sign))),
            IndexChange.touchesClaimed(
                view,
                claims(
                    roles,
                    Set.of("wall"),
                    Map.of(A, new PlanCell.Owner("wall", scoped("core:glaze"))))),
            IndexChange.touchesClaimed(view, claims(roles, Set.of("wall"), Map.of(B, sign))),
            IndexChange.touchesClaimed(view, claims(roles, Set.of("wall"), Map.of(C, sign))),
            IndexChange.touchesClaimed(
                view, claims(roles, Set.of("wall"), Map.of(A, owner("wall"))))));
  }
}

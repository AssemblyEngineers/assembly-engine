package org.assemblyengine.engine.index;

import static org.assemblyengine.engine.index.IndexSites.base;
import static org.assemblyengine.engine.index.IndexSites.owner;
import static org.assemblyengine.engine.index.IndexSites.planOf;
import static org.assemblyengine.engine.index.IndexSites.scoped;
import static org.assemblyengine.engine.index.IndexSites.unstaged;
import static org.assemblyengine.engine.index.IndexSites.withScoped;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what a merge and an unmerge change of the index in memory, from what a reader accepted, and
/// what an acceptance of drift changes.
class IndexChangeTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String OVERWORLD = "minecraft:overworld";
  private static final Position A = new Position(0, 0, 0);
  private static final Position B = new Position(1, 0, 0);
  private static final Position C = new Position(2, 0, 0);
  // A cell of the chunk east of A's.
  private static final Position FAR = new Position(16, 0, 0);
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());

  @TempDir Path site;

  // A done apply receipt of a request of the cells, in one unit.
  private StoredReceipt receipt(Position... cells) throws IOException {
    List<Cell> unit = Arrays.stream(cells).map(at -> new Cell(at, AIR, STONE)).toList();

    return IndexSites.done(
        site,
        PLAN,
        id -> new TransactionRequest(PLAN + ":" + id, OVERWORLD, 1728600, Map.of(), List.of(unit)));
  }

  // The plan the receipt applied, of the cells, each owned as given; a cell with no owner is a
  // write cell whose owner is null. Its site has the elements that own its cells.
  private static PlanReading.Accepted plan(
      StoredReceipt receipt,
      Map<Position, PlanCell.Owner> owners,
      Map<String, PlanCell.Role> roles,
      Position... cells) {
    return plan(receipt, owners, roles, List.of(), cells);
  }

  // The plan with the confirm cells too, each owned as `owners` gives.
  private static PlanReading.Accepted plan(
      StoredReceipt receipt,
      Map<Position, PlanCell.Owner> owners,
      Map<String, PlanCell.Role> roles,
      List<Position> confirms,
      Position... cells) {
    return plan(receipt, owners, Map.of(), roles, confirms, cells);
  }

  // The plan of the cells with the co-owners of some of them.
  private static PlanReading.Request coOwned(
      StoredReceipt receipt,
      Map<Position, PlanCell.Owner> owners,
      Map<Position, List<String>> coOwners,
      Position... cells) {
    return unstaged(plan(receipt, owners, coOwners, base(), List.of(), cells));
  }

  private static PlanReading.Accepted plan(
      StoredReceipt receipt,
      Map<Position, PlanCell.Owner> owners,
      Map<Position, List<String>> coOwners,
      Map<String, PlanCell.Role> roles,
      List<Position> confirms,
      Position... cells) {
    List<Cell> unit = Arrays.stream(cells).map(at -> new Cell(at, AIR, STONE)).toList();
    var elements = new TreeSet<String>();
    owners.values().forEach(owner -> elements.add(owner.element()));

    return planOf(
        receipt.planId(),
        List.of(unit),
        confirms.stream()
            .map(at -> new PlanReading.Confirm(at, STONE, owners.get(at).element()))
            .toList(),
        elements,
        roles,
        owners,
        coOwners);
  }

  private static IndexView view(IndexChange change) {
    return new IndexView(true, change.manifest(), change.chunks(), List.of());
  }

  private static List<IndexRecord> records(IndexChange change) {
    return change.chunks().get(Chunk.of(OVERWORLD, A).path());
  }

  @Test
  void addsALiveRecordOfEachOwnedCellAndGivesNewNamesTheNextIdsInCodePointOrder()
      throws IOException {
    StoredReceipt first = receipt(A, B, C);
    var roles = new TreeMap<>(base());
    var rail = new PlanCell.Role("core:rail", "edge", true);
    roles.put(rail.name(), rail);
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    owners.put(A, owner("wall"));
    owners.put(B, new PlanCell.Owner("floor", rail));

    IndexChange change =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            unstaged(plan(first, owners, roles, A, B, C)));

    // `floor` before `wall`, `core:base` before `core:rail`, each role with the class and the
    // scoped flag the plan gives it, and the unowned cell gets no record.
    IndexManifest manifest = change.manifest();
    assertEquals(Map.of("floor", 1, "wall", 2), manifest.elements());
    assertEquals(
        Map.of(
            "core:base", new IndexManifest.Role("body", 1, false),
            "core:rail", new IndexManifest.Role("edge", 2, true)),
        manifest.roles());
    assertEquals(3, manifest.nextElement());
    assertEquals(3, manifest.nextRole());
    assertEquals(
        List.of(IndexRecord.live(A, 1, 2, 1, List.of()), IndexRecord.live(B, 2, 1, 1, List.of())),
        records(change));
    assertEquals(first.id(), manifest.receipt());
    assertEquals(Optional.of(first.id()), manifest.writtenBy());
    assertEquals(
        Map.of(
            Chunk.of(OVERWORLD, A).path(), Fingerprint.of(ChunkFile.write(records(change))).text()),
        manifest.files());
  }

  @Test
  void retiresEveryLiveRecordOfAWrittenCellAndLeavesTheOthersAsTheyWere() throws IOException {
    StoredReceipt first = receipt(A, B);
    var owned = new LinkedHashMap<Position, PlanCell.Owner>();
    owned.put(A, owner("floor"));
    owned.put(B, owner("floor"));

    IndexChange before =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            unstaged(plan(first, owned, base(), A, B)));

    StoredReceipt second = receipt(A);

    // The second plan writes A and leaves it with no owner, and does not write B.
    IndexChange change =
        IndexChange.merge(view(before), second, unstaged(plan(second, Map.of(), base(), A)));

    assertEquals(
        List.of(
            IndexRecord.live(A, 1, 1, 1, List.of()).withUntil(2),
            IndexRecord.live(B, 1, 1, 1, List.of())),
        records(change));
    assertEquals(before.manifest().elements(), change.manifest().elements());
    assertEquals(2, change.manifest().nextElement());
  }

  @Test
  void recordsTheCoOwnersOfACellAsIdsInAscendingOrderAndGivesThemIdsToo() throws IOException {
    StoredReceipt first = receipt(A, B);
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    owners.put(A, owner("wall"));
    owners.put(B, owner("floor"));

    IndexChange change =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            coOwned(first, owners, Map.of(A, List.of("path", "bed")), A, B));

    // A co-owner no owner names still gets an id, and the record holds the ids of the cell's
    // co-owners in ascending order, whatever order `co_owners` gives them in.
    assertEquals(Map.of("bed", 1, "floor", 2, "path", 3, "wall", 4), change.manifest().elements());
    assertEquals(
        List.of(
            IndexRecord.live(A, 1, 4, 1, List.of(1, 3)), IndexRecord.live(B, 1, 2, 1, List.of())),
        records(change));
  }

  @Test
  void unmergesByRemovingTheRecordsTheApplyAddedAndRevivingThoseItRetired() throws IOException {
    StoredReceipt first = receipt(A, B);
    var owned = new LinkedHashMap<Position, PlanCell.Owner>();
    owned.put(A, owner("floor"));
    owned.put(B, owner("floor"));

    IndexChange before =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            unstaged(plan(first, owned, base(), A, B)));

    StoredReceipt second = receipt(A);
    IndexChange merged =
        IndexChange.merge(
            view(before), second, unstaged(plan(second, Map.of(A, owner("wall")), base(), A)));

    StoredReceipt rollback = receipt(C);

    IndexChange change =
        IndexChange.unmerge(view(merged), second, rollback, List.of(Chunk.of(OVERWORLD, A)));

    // The records are as before the apply; `wall` keeps its id and the counters their values, and
    // the rollback receipt is named.
    assertEquals(records(before), records(change));
    assertEquals(Map.of("floor", 1, "wall", 2), change.manifest().elements());
    assertEquals(3, change.manifest().nextElement());
    assertEquals(merged.manifest().nextRole(), change.manifest().nextRole());
    assertEquals(rollback.id(), change.manifest().receipt());
    assertEquals(before.manifest().files(), change.manifest().files());
  }

  @Test
  void leavesAChunkWithNoRecordEmptySoItsFileIsRemoved() throws IOException {
    StoredReceipt first = receipt(A);

    IndexChange merged =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            unstaged(plan(first, Map.of(A, owner("floor")), base(), A)));

    IndexChange change =
        IndexChange.unmerge(view(merged), first, receipt(B), List.of(Chunk.of(OVERWORLD, A)));

    assertEquals(List.of(), records(change));
    assertEquals(Map.of(), change.manifest().files());
  }

  @Test
  void faultsOnAMergeAfterALaterReceiptAndOnAnUnmergeUnderALaterRecord() throws IOException {
    StoredReceipt first = receipt(A);
    StoredReceipt second = receipt(A);
    IndexChange later =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            second,
            unstaged(plan(second, Map.of(A, owner("floor")), base(), A)));

    IndexChange both =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            unstaged(plan(first, Map.of(A, owner("floor")), base(), A)));

    IndexChange over =
        IndexChange.merge(
            view(both), second, unstaged(plan(second, Map.of(A, owner("wall")), base(), A)));

    // Apply's checks and rollback's refusals rule both out before anything is sent.
    assertThrows(
        EngineFault.class,
        () -> IndexChange.merge(view(later), first, unstaged(plan(first, Map.of(), base(), A))));
    assertThrows(
        EngineFault.class,
        () -> IndexChange.unmerge(view(over), first, receipt(B), List.of(Chunk.of(OVERWORLD, A))));
  }

  @Test
  void agreesOnARoleOnlyWhenTheIndexHoldsItWithTheSameClassAndScopedFlag() {
    var held =
        new IndexManifest(
            new TreeMap<>(),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            1,
            2,
            new TreeMap<>(),
            "r-000000000001");

    PlanReading.Accepted same =
        planOfRoles(Map.of("core:base", new PlanCell.Role("core:base", "body", false)));
    PlanReading.Accepted scoped =
        planOfRoles(Map.of("core:base", new PlanCell.Role("core:base", "body", true)));
    PlanReading.Accepted edge =
        planOfRoles(Map.of("core:base", new PlanCell.Role("core:base", "edge", false)));
    PlanReading.Accepted other =
        planOfRoles(Map.of("core:rail", new PlanCell.Role("core:rail", "edge", true)));

    // A role agrees when the index holds none of its name, or holds it with the same class and
    // scoped flag.
    assertEquals(
        List.of(true, false, false, true),
        List.of(
            IndexChange.rolesAgree(held, same.declared()),
            IndexChange.rolesAgree(held, scoped.declared()),
            IndexChange.rolesAgree(held, edge.declared()),
            IndexChange.rolesAgree(held, other.declared())));
  }

  private static PlanReading.Accepted planOfRoles(Map<String, PlanCell.Role> roles) {
    return planOf(
        PLAN,
        List.of(List.of(new Cell(A, AIR, STONE))),
        List.of(),
        Set.of(),
        roles,
        Map.of(),
        Map.of());
  }

  @Test
  void retiresTheLiveRecordsOfAnAdoptedCellAndAddsTheAdoptersRecordInItsOwnChunk()
      throws IOException {
    StoredReceipt first = receipt(A, B);
    IndexChange before =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            unstaged(plan(first, Map.of(A, owner("floor"), B, owner("floor")), base(), A, B)));

    StoredReceipt second = receipt(C);
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    owners.put(C, owner("wall"));
    owners.put(A, owner("wall"));
    owners.put(FAR, owner("wall"));
    PlanReading.Accepted adopting = plan(second, owners, base(), List.of(A, FAR), C);

    // The plan writes C and adopts A and FAR, which is in the next chunk, so its chunks are both.
    assertEquals(
        List.of(Chunk.of(OVERWORLD, A), Chunk.of(OVERWORLD, FAR)), IndexChange.chunks(adopting));

    IndexChange change = IndexChange.merge(view(before), second, unstaged(adopting));

    // Floor's record of A is retired and wall's added, as for a written cell; B, which the plan
    // neither writes nor adopts, keeps its record.
    assertEquals(
        List.of(
            IndexRecord.live(A, 1, 1, 1).withUntil(2),
            IndexRecord.live(A, 1, 2, 2),
            IndexRecord.live(B, 1, 1, 1),
            IndexRecord.live(C, 1, 2, 2)),
        records(change));
    assertEquals(
        List.of(IndexRecord.live(FAR, 1, 2, 2)),
        change.chunks().get(Chunk.of(OVERWORLD, FAR).path()));

    // The unmerge of the chunks of the request and of the confirm cells undoes both chunks.
    IndexChange undone =
        IndexChange.unmerge(
            view(change),
            second,
            receipt(B),
            List.of(Chunk.of(OVERWORLD, A), Chunk.of(OVERWORLD, FAR)));

    assertEquals(records(before), records(undone));
    assertEquals(List.of(), undone.chunks().get(Chunk.of(OVERWORLD, FAR).path()));
    assertEquals(before.manifest().files(), undone.manifest().files());
  }

  @Test
  void touchesAForeignCellOnlyAtALiveRecordOfAnElementOrCoOwnerTheSiteNoLongerHas() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("floor", 1, "wall", 2)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            3,
            2,
            new TreeMap<>(),
            "r-000000000002");

    var chunk = Chunk.of(OVERWORLD, A);
    var view =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(
                Map.of(
                    chunk.path(),
                    List.of(
                        IndexRecord.live(A, 1, 1, 1),
                        new IndexRecord(1, 0, 0, 1, 2, 1, 2, List.of()),
                        new IndexRecord(2, 0, 0, 1, 2, 2, 0, List.of(1))))),
            List.of());
    List<List<Cell>> writesA = List.of(List.of(new Cell(A, AIR, STONE)));
    List<List<Cell>> writesB = List.of(List.of(new Cell(B, AIR, STONE)));
    List<List<Cell>> writesC = List.of(List.of(new Cell(C, AIR, STONE)));
    var adoptsA = List.of(new PlanReading.Confirm(A, STONE, "wall"));

    // Floor's live record of A is foreign to a site of wall alone, written or adopted.
    assertEquals(
        List.of(true, true, false),
        List.of(
            IndexChange.touchesForeign(
                view, planOf(PLAN, writesA, List.of(), Set.of("wall"), base(), Map.of())),
            IndexChange.touchesForeign(
                view,
                planOf(
                    PLAN,
                    writesB,
                    adoptsA,
                    Set.of("wall"),
                    base(),
                    Map.of(A, owner("wall"), B, owner("wall")))),
            IndexChange.touchesForeign(
                view,
                planOf(PLAN, writesA, List.of(), Set.of("floor", "wall"), base(), Map.of()))));

    // wall's record of B is retired, so it is foreign to no site; floor co-owns C with wall, so a
    // site of wall alone touches it as foreign.
    assertEquals(
        List.of(false, true),
        List.of(
            IndexChange.touchesForeign(
                view, planOf(PLAN, writesB, List.of(), Set.of("floor"), base(), Map.of())),
            IndexChange.touchesForeign(
                view, planOf(PLAN, writesC, List.of(), Set.of("wall"), base(), Map.of()))));
  }

  @Test
  void aScopedClaimRetiresOnlyTheLiveRecordsOfItsOwnRoleAndAnUnmergeUndoesIt() throws IOException {
    StoredReceipt first = receipt(A, B);
    IndexChange before =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            unstaged(plan(first, Map.of(A, owner("floor"), B, owner("floor")), base(), A, B)));

    StoredReceipt second = receipt(A, B);
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    owners.put(A, new PlanCell.Owner("paint", scoped("core:glaze")));
    owners.put(B, owner("wall"));

    IndexChange claimed =
        IndexChange.merge(
            view(before), second, unstaged(plan(second, owners, withScoped("core:glaze"), A, B)));

    // Paint's claim at A leaves floor's record under core:base live, while wall's write at B,
    // which is no claim, retires it.
    assertEquals(
        List.of(
            IndexRecord.live(A, 1, 1, 1),
            IndexRecord.live(A, 2, 2, 2),
            IndexRecord.live(B, 1, 1, 1).withUntil(2),
            IndexRecord.live(B, 1, 3, 2)),
        records(claimed));
    assertEquals(
        new IndexManifest.Role("surface", 2, true), claimed.manifest().roles().get("core:glaze"));

    // The unmerge removes the claim's record and revives only what the apply retired.
    IndexChange undone =
        IndexChange.unmerge(view(claimed), second, receipt(C), List.of(Chunk.of(OVERWORLD, A)));

    assertEquals(records(before), records(undone));
  }

  @Test
  void aScopedClaimRetiresTheLiveRecordOfItsOwnRoleAtTheCell() throws IOException {
    StoredReceipt first = receipt(A);
    IndexChange before =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            unstaged(
                plan(
                    first,
                    Map.of(A, new PlanCell.Owner("paint", scoped("core:glaze"))),
                    withScoped("core:glaze"),
                    A)));

    StoredReceipt second = receipt(A);

    IndexChange replaced =
        IndexChange.merge(
            view(before),
            second,
            unstaged(
                plan(
                    second,
                    Map.of(A, new PlanCell.Owner("stripe", scoped("core:glaze"))),
                    withScoped("core:glaze"),
                    A)));

    // The claim replaces its own role: paint's record ends and stripe's begins.
    assertEquals(
        List.of(IndexRecord.live(A, 1, 1, 1).withUntil(2), IndexRecord.live(A, 1, 2, 2)),
        records(replaced));
  }

  // The chunk of A, as a receipt keeps it in `release_chunks`.
  private static final List<StoredReceipt.ConfirmChunk> RELEASED_AT_A =
      List.of(new StoredReceipt.ConfirmChunk(0, 0));

  // A done apply receipt of a request of the cells whose plan releases records in `released`.
  private StoredReceipt releasing(List<StoredReceipt.ConfirmChunk> released, Position... cells)
      throws IOException {
    List<Cell> unit = Arrays.stream(cells).map(at -> new Cell(at, AIR, STONE)).toList();

    return IndexSites.done(
        site,
        PLAN,
        List.of(),
        released,
        id -> new TransactionRequest(PLAN + ":" + id, OVERWORLD, 1728600, Map.of(), List.of(unit)));
  }

  // The index of a first apply: A and B owned by gate, C by floor, and FAR, a cell of the next
  // chunk, by gate. The elements are floor (1) and gate (2).
  private IndexChange gateAndFloor() throws IOException {
    StoredReceipt first = receipt(A, B, C, FAR);
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    owners.put(A, owner("gate"));
    owners.put(B, owner("gate"));
    owners.put(C, owner("floor"));
    owners.put(FAR, owner("gate"));

    return IndexChange.merge(
        new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
        first,
        unstaged(plan(first, owners, base(), A, B, C, FAR)));
  }

  @Test
  void aReleaseRetiresEveryLiveRecordOfAReleasedElementInTheChunksItReadsWhereverThePlanWrites()
      throws IOException {
    IndexChange before = gateAndFloor();

    // The second plan writes one cell, in the chunk of FAR, and releases gate, whose records are in
    // both chunks; the receipt kept both chunks.
    StoredReceipt second =
        releasing(
            List.of(new StoredReceipt.ConfirmChunk(0, 0), new StoredReceipt.ConfirmChunk(1, 0)),
            FAR);
    PlanReading.Accepted plan =
        IndexSites.releasing(plan(second, Map.of(), base(), FAR), List.of("gate"));

    IndexChange change = IndexChange.merge(view(before), second, unstaged(plan));

    // Gate's records at A and B, cells the plan does not write, end with the receipt's number,
    // floor's does not, and gate's at FAR ends as the plan's write retires it. Nothing is added,
    // since the two released cells have no co-owner to keep.
    assertEquals(
        List.of(
            IndexRecord.live(A, 1, 2, 1).withUntil(2),
            IndexRecord.live(B, 1, 2, 1).withUntil(2),
            IndexRecord.live(C, 1, 1, 1)),
        records(change));
    assertEquals(
        List.of(IndexRecord.live(FAR, 1, 2, 1).withUntil(2)),
        change.chunks().get(Chunk.of(OVERWORLD, FAR).path()));

    // The name keeps its id.
    assertEquals(before.manifest().elements(), change.manifest().elements());
    assertEquals(second.id(), change.manifest().receipt());
  }

  @Test
  void aReleaseLeavesTheRecordsOfAChunkTheReceiptDoesNotKeepAndTheRecordsOfOtherElements()
      throws IOException {
    IndexChange before = gateAndFloor();

    // The receipt keeps no chunk, so the merge reads the chunks of the plan's cells alone.
    StoredReceipt second = releasing(List.of(), FAR);
    PlanReading.Accepted plan =
        IndexSites.releasing(plan(second, Map.of(), base(), FAR), List.of("gate"));

    IndexChange change = IndexChange.merge(view(before), second, unstaged(plan));

    // Only the chunk of FAR is passed over: the chunk of A is not in `chunks`.
    assertEquals(List.of(Chunk.of(OVERWORLD, FAR).path()), List.copyOf(change.chunks().keySet()));
    assertEquals(List.of(Chunk.of(OVERWORLD, FAR)), IndexChange.chunks(unstaged(plan), second));
  }

  @Test
  void aReleaseOfACoOwnerKeepsTheOwnersShareInANewRecordWithoutTheCoOwner() throws IOException {
    StoredReceipt first = receipt(A, B);
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    owners.put(A, owner("wall"));
    owners.put(B, owner("path"));

    IndexChange before =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            coOwned(first, owners, Map.of(A, List.of("path", "post")), A, B));

    // path=1, post=2, wall=3 in code point order of the names.
    assertEquals(Map.of("path", 1, "post", 2, "wall", 3), before.manifest().elements());

    StoredReceipt second = releasing(RELEASED_AT_A, C);
    PlanReading.Accepted plan =
        IndexSites.releasing(plan(second, Map.of(), base(), C), List.of("path"));

    IndexChange change = IndexChange.merge(view(before), second, unstaged(plan));

    // Wall's record of A, co-owned by path and post, ends and is added again with post alone;
    // path's own record of B ends and nothing replaces it, and C, which the plan writes, has no
    // record to retire.
    assertEquals(
        List.of(
            IndexRecord.live(A, 1, 3, 1, List.of(1, 2)).withUntil(2),
            IndexRecord.live(A, 1, 3, 2, List.of(2)),
            IndexRecord.live(B, 1, 1, 1).withUntil(2)),
        records(change));
  }

  @Test
  void aReleaseOfOneOfSeveralCoOwnersKeepsTheOwnerAndTheOthersInANewRecord() throws IOException {
    StoredReceipt first = receipt(A);
    IndexChange before =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            coOwned(first, Map.of(A, owner("wall")), Map.of(A, List.of("post", "bed", "path")), A));

    // bed=1, path=2, post=3, wall=4 in code point order of the names.
    assertEquals(Map.of("bed", 1, "path", 2, "post", 3, "wall", 4), before.manifest().elements());

    StoredReceipt second = releasing(RELEASED_AT_A, C);
    PlanReading.Accepted plan =
        IndexSites.releasing(plan(second, Map.of(), base(), C), List.of("path"));

    IndexChange change = IndexChange.merge(view(before), second, unstaged(plan));

    // The merged cell's three co-owners are the record's ids in ascending order, and releasing one
    // of them keeps the owner's record with the other two.
    assertEquals(
        List.of(
            IndexRecord.live(A, 1, 4, 1, List.of(1, 2, 3)).withUntil(2),
            IndexRecord.live(A, 1, 4, 2, List.of(1, 3))),
        records(change));
  }

  @Test
  void aReleasedCoOwnerOfARecordTheReleasedOwnerHoldsEndsItWithoutAReplacement()
      throws IOException {
    StoredReceipt first = receipt(A);
    IndexChange before =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            coOwned(first, Map.of(A, owner("path")), Map.of(A, List.of("wall")), A));

    StoredReceipt second = releasing(RELEASED_AT_A, C);
    PlanReading.Accepted plan =
        IndexSites.releasing(plan(second, Map.of(), base(), C), List.of("path"));

    IndexChange change = IndexChange.merge(view(before), second, unstaged(plan));

    // The owner path is released, so the record ends and wall, which stays, does not keep it.
    assertEquals(List.of(IndexRecord.live(A, 1, 1, 1, List.of(2)).withUntil(2)), records(change));
  }

  @Test
  void aReleaseDoesNotKeepARecordTheWritesOfThePlanRetireAndAClaimKeepsTheOthers()
      throws IOException {
    StoredReceipt first = receipt(A, B);
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    owners.put(A, owner("wall"));
    owners.put(B, owner("wall"));

    IndexChange before =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            first,
            coOwned(first, owners, Map.of(A, List.of("path"), B, List.of("path")), A, B));

    StoredReceipt second = releasing(RELEASED_AT_A, A, B);
    var second_owners = new LinkedHashMap<Position, PlanCell.Owner>();
    // A is written by floor under core:base, and B claimed by paint under a scoped role.
    second_owners.put(A, owner("floor"));
    second_owners.put(B, new PlanCell.Owner("paint", scoped("core:glaze")));
    PlanReading.Accepted plan =
        IndexSites.releasing(
            plan(second, second_owners, withScoped("core:glaze"), A, B), List.of("path"));

    IndexChange change = IndexChange.merge(view(before), second, unstaged(plan));

    // wall is element 2 (path is 1), floor gets 3 and paint 4. At A the plan's write retires
    // wall's record, so the release keeps nothing there. At B the claim replaces only core:glaze,
    // so wall's record under core:base is retired by the release alone and kept as a record
    // without path, beside the claim's record.
    assertEquals(
        List.of(
            IndexRecord.live(A, 1, 2, 1, List.of(1)).withUntil(2),
            IndexRecord.live(A, 1, 3, 2),
            IndexRecord.live(B, 1, 2, 1, List.of(1)).withUntil(2),
            IndexRecord.live(B, 1, 2, 2),
            IndexRecord.live(B, 2, 4, 2)),
        records(change));
  }

  @Test
  void aNameTheIndexDoesNotHoldReleasesNothing() throws IOException {
    IndexChange before = gateAndFloor();

    // D is a cell of A's chunk that holds no record.
    var d = new Position(3, 0, 0);
    StoredReceipt second = releasing(RELEASED_AT_A, d);
    PlanReading.Accepted plan =
        IndexSites.releasing(plan(second, Map.of(), base(), d), List.of("ghost"));

    IndexChange change = IndexChange.merge(view(before), second, unstaged(plan));

    assertEquals(records(before), records(change));
    assertEquals(before.manifest().elements(), change.manifest().elements());
  }

  @Test
  void anUnmergeUndoesAReleaseInTheChunksOfTheReleaseAndOfTheRequest() throws IOException {
    IndexChange before = gateAndFloor();
    StoredReceipt second =
        releasing(
            List.of(new StoredReceipt.ConfirmChunk(0, 0), new StoredReceipt.ConfirmChunk(1, 0)),
            FAR);
    PlanReading.Accepted plan =
        IndexSites.releasing(
            plan(second, Map.of(FAR, owner("floor")), base(), FAR), List.of("gate"));

    IndexChange merged = IndexChange.merge(view(before), second, unstaged(plan));

    IndexChange undone =
        IndexChange.unmerge(
            view(merged),
            second,
            receipt(B),
            List.of(Chunk.of(OVERWORLD, A), Chunk.of(OVERWORLD, FAR)));

    // Every record is as before the apply, in both chunks.
    assertEquals(before.chunks(), undone.chunks());
    assertEquals(before.manifest().files(), undone.manifest().files());
  }

  @Test
  void anAcceptanceRemovesTheRecordsItRetiresAndAChunkLeftEmptyAndKeepsTheTablesAndReceipt() {
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("wall", 1)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            2,
            2,
            new TreeMap<>(),
            "r-000000000002");

    String near = Chunk.of(OVERWORLD, A).path();
    String far = Chunk.of(OVERWORLD, FAR).path();
    IndexRecord a = IndexRecord.live(A, 1, 1, 1);
    IndexRecord b = IndexRecord.live(B, 1, 1, 1);
    IndexRecord retiredC = new IndexRecord(2, 0, 0, 1, 1, 1, 2, List.of());
    IndexRecord farRecord = IndexRecord.live(FAR, 1, 1, 2);

    IndexChange held =
        IndexChange.of(
            manifest,
            new TreeMap<>(Map.of(near, List.of(a, b, retiredC), far, List.of(farRecord))));

    IndexChange accepted =
        IndexChange.accept(
            view(held), new TreeMap<>(Map.of(near, List.of(b), far, List.of(farRecord))));

    // B's record goes, A's and the tombstone of C stay, and the far chunk, left
    // empty, is removed with its member of `files`.
    assertEquals(List.of(a, retiredC), accepted.chunks().get(near));
    assertEquals(List.of(), accepted.chunks().get(far));
    assertEquals(
        Map.of(near, Fingerprint.of(ChunkFile.write(List.of(a, retiredC))).text()),
        accepted.manifest().files());
    assertEquals(
        List.of(
            manifest.elements(),
            manifest.roles(),
            manifest.nextElement(),
            manifest.nextRole(),
            manifest.receipt()),
        List.of(
            accepted.manifest().elements(),
            accepted.manifest().roles(),
            accepted.manifest().nextElement(),
            accepted.manifest().nextRole(),
            accepted.manifest().receipt()));

    assertThrows(
        EngineFault.class,
        () ->
            IndexChange.accept(
                view(held), new TreeMap<>(Map.of(near, List.of(IndexRecord.live(C, 1, 1, 1))))));
  }
}

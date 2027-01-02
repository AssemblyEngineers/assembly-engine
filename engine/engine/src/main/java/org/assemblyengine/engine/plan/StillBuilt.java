package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.RecordedContent;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.receipt.ReceiptIdentity;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.TakeOutDeclaration;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.jspecify.annotations.Nullable;

/// The released elements that are still built: a plan would give up the record of their blocks,
/// which stay in the world, and a component says how to take them out first. An element is judged
/// by the records it owns, or, when it owns none, by those it co-owns, of the roles a take-out
/// lists. A record counts as standing unless an element that stays takes its cell over or its block
/// is gone for certain.
///
/// @param site the directory of the site
/// @param takeOuts the take-out of each loaded component that declares one, by component id
/// @param receipts the receipts of the store
/// @param sequence the complete receipt order for the snapshot's rollback boundary
/// @param index the index, with every chunk of the plan's dimension when the plan releases anything
/// @param snapshot the snapshot the plan is made against
/// @param present the names of the elements of the design
/// @param releases the names the plan releases, in code point order
record StillBuilt(
    Path site,
    @Nullable WorldView layout,
    Map<String, TakeOutDeclaration> takeOuts,
    List<StoredReceipt> receipts,
    List<? extends ReceiptIdentity> sequence,
    IndexView index,
    SnapshotTiles snapshot,
    Set<String> present,
    Set<String> releases) {

  /// The local spelling is also the table spelling in a site.
  StillBuilt(
      Path site,
      Map<String, TakeOutDeclaration> takeOuts,
      List<StoredReceipt> receipts,
      IndexView index,
      SnapshotTiles snapshot,
      Set<String> present,
      Set<String> releases) {
    this(site, null, takeOuts, receipts, receipts, index, snapshot, present, releases);
  }

  /// The owner table and release set use the same qualified names for a world plan.
  StillBuilt(
      WorldView layout,
      Map<String, TakeOutDeclaration> takeOuts,
      List<StoredReceipt> receipts,
      List<? extends ReceiptIdentity> sequence,
      IndexView index,
      SnapshotTiles snapshot,
      Set<String> present,
      Set<String> releases) {
    this(layout.root(), layout, takeOuts, receipts, sequence, index, snapshot, present, releases);
  }

  /// The records a released element is judged by, of the listed roles, and whether it owns them.
  private record Judged(List<IndexRecord> records, boolean owned) {}

  /// A finding of `AE5009` for each released element that is still built, given the placement whose
  /// held elements the plan has settled.
  List<Finding> findings(CellPlanner.Placement placement, Set<Position> restored)
      throws EngineIoException {
    if (releases.isEmpty() || takeOuts.isEmpty()) {
      return List.of();
    }

    var owned = new LinkedHashMap<Integer, List<IndexRecord>>();
    var shared = new LinkedHashMap<Integer, List<IndexRecord>>();
    for (List<IndexRecord> records : index.chunks().values()) {
      for (IndexRecord record : records) {
        if (!record.isLive()) continue;
        owned.computeIfAbsent(record.element(), _ -> new ArrayList<>()).add(record);
        for (int coOwner : record.coOwners()) {
          shared.computeIfAbsent(coOwner, _ -> new ArrayList<>()).add(record);
        }
      }
    }

    Map<String, Judged> judged = judged(owned, shared);
    Set<IndexRecord> standing = standing(judged.values(), owned.keySet(), placement, restored);

    var findings = new ArrayList<Finding>();
    judged.forEach((name, element) -> {
      List<IndexRecord> left = element.records().stream().filter(standing::contains).toList();
      if (!left.isEmpty()) {
        findings.add(
            new Finding.Named(
                Code.PLAN_STILL_BUILT,
                Cause.BLOCKS_STAND,
                new Place.None(),
                layout == null ? name : layout.scope().local(name),
                cellsOf(left),
                element.owned() ? wayOut(left) : ""));
      }
    });
    return findings;
  }

  /// Where the blocks stand, since the message holds no coordinate and the element's lines, which
  /// said it, are gone from the design.
  private static FindingCells cellsOf(List<IndexRecord> left) {
    return FindingCells.of(
        left.stream()
            .map(IndexRecord::position)
            .map(at -> new FindingCells.Cell(at.x(), at.y(), at.z()))
            .toList());
  }

  /// What each released element is judged by, in the order of the releases.
  private Map<String, Judged> judged(
      Map<Integer, List<IndexRecord>> owned, Map<Integer, List<IndexRecord>> shared) {
    Set<Integer> listed =
        takeOuts.values().stream()
            .flatMap(takeOut -> takeOut.roles().stream())
            .map(role -> index.manifest().roles().get(role.name().text()))
            .flatMap(role -> Optional.ofNullable(role).stream())
            .map(IndexManifest.Role::id)
            .collect(Collectors.toCollection(LinkedHashSet::new));

    var judged = new LinkedHashMap<String, Judged>();
    for (String name : releases) {
      Integer id = index.manifest().elements().get(name);
      boolean owns = owned.containsKey(id);
      List<IndexRecord> records = (owns ? owned : shared).getOrDefault(id, List.of());
      judged.put(
          name,
          new Judged(
              records.stream().filter(record -> listed.contains(record.role())).toList(), owns));
    }
    return judged;
  }

  /// The records that count as standing: those no element that stays takes over and whose blocks
  /// are not gone for certain.
  private Set<IndexRecord> standing(
      Iterable<Judged> judged,
      Set<Integer> owners,
      CellPlanner.Placement placement,
      Set<Position> restored)
      throws EngineIoException {
    var asked = new LinkedHashSet<IndexRecord>();
    judged.forEach(element -> asked.addAll(element.records()));

    // A complete restoration ends the claim even when the original was the same block.
    asked.removeIf(record -> restored.contains(Coordinates.fromSync(record.position())));

    // Only an element that is built takes a cell over, so a renamed element's new name does not.
    Set<String> staying =
        present.stream()
            .filter(name -> owners.contains(index.manifest().elements().get(name)))
            .map(name -> layout == null ? name : layout.scope().local(name))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    var taken =
        placement.takenBy(
            staying,
            asked.stream().map(record -> Coordinates.fromSync(record.position())).toList());
    asked.removeIf(record -> taken.contains(Coordinates.fromSync(record.position())));

    asked.removeAll(
        layout == null
            ? RecordedContent.gone(site, receipts, index, snapshot, List.copyOf(asked))
            : RecordedContent.gone(
                layout, receipts, sequence, index, snapshot, List.copyOf(asked)));
    return asked;
  }

  /// How to take out an element with these records standing, as the first component that lists a
  /// role of one says.
  private String wayOut(List<IndexRecord> left) {
    Set<Integer> roles =
        left.stream().map(IndexRecord::role).collect(Collectors.toCollection(LinkedHashSet::new));
    TakeOutDeclaration takeOut =
        takeOuts.values().stream()
            .filter(declared ->
                declared.roles().stream()
                    .map(role -> index.manifest().roles().get(role.name().text()))
                    .anyMatch(role -> role != null && roles.contains(role.id())))
            .findFirst()
            .orElseThrow();
    return "to take it out, put it back, set "
        + takeOut.member().text()
        + " = "
        + takeOut.value()
        + ", solve, apply the plan, then delete it.";
  }
}

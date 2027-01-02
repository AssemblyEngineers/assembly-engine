package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.ClaimHistory.refusal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.ChunkFile;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexAcceptance.Accepted;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimFiles.Identity;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// Compare the snapshot with the complete applied history. A writer keeps the same lock from before
/// this check through publication.
public final class SharedDrift {
  private static final String SHARED_DRIFT = "AE4410";
  private final IndexFiles.@Nullable SharedLock lock;
  private final IndexView index;
  private final SnapshotLoad snapshot;
  private final Map<Position, State> current;

  /// Keep the checked claims and the snapshot together for the duration of the judgment.
  public SharedDrift(
      OpenedWorld world,
      IndexFiles.@Nullable SharedLock lock,
      IndexView index,
      List<StoredReceipt> receipts,
      SnapshotLoad snapshot)
      throws IOException {
    this.lock = lock;
    if (lock != null && lock.world() != world)
      throw new IllegalArgumentException("Expected the checked world.");
    this.index = index;
    this.snapshot = snapshot;
    HistoryInventory.verifyChecked(world, index, receipts, null);
    current =
        ClaimHistory.verify(
                world,
                index,
                receipts,
                "",
                world.assembly(),
                snapshot.snapshot().dimension(),
                Map.of())
            .current();
  }

  /// A checked result remains available even if the original confirmation plan has been removed.
  public State state(org.assemblyengine.sync.protocol.Position at) {
    return java.util.Objects.requireNonNull(current.get(Coordinates.fromSync(at)));
  }

  /// A partially accepted selection reports each blocked position alongside the accepted count.
  public record Decision(DriftAccepted accepted, List<String> findings) {
    public Decision {
      findings = List.copyOf(findings);
    }
  }

  /// Use the exact snapshot and index that supplied the drift judgment.
  public Decision accept(List<Accepted> selected) throws IOException {
    var held = lock;
    if (held == null) throw new IllegalStateException("A comparison cannot accept drift.");
    var world = held.world();
    var dimension = snapshot.snapshot().dimension();
    var selection = classify(index, dimension, current, selected, world.assembly());
    if (selection.rows().isEmpty()) {
      return new Decision(new DriftAccepted(0, Optional.empty()), selection.findings());
    }
    var identity = new Identity(world.world(), dimension, world.features());
    var roles = ClaimHistory.roles(index);
    var companions = SharedRefresh.companions(identity, index, current, roles, selection.rows());
    var change = IndexChange.accept(index, selection.retired());
    var manifest =
        SharedOwnership.withCompanions(
            change.manifest(), index.manifest(), companions.chunks(), companions.removed());
    var acceptance =
        new IndexAcceptance(
            "",
            dimension,
            manifest.receipt(),
            selection.records(),
            "sha256:" + snapshot.digest(),
            snapshot.snapshot().tick(),
            Optional.of(ClaimFiles.acceptance(roles, selection.rows())));
    change
        .chunks()
        .forEach((path, records) -> {
          if (records.isEmpty()) companions.removed().add(path);
          else companions.chunks().put(path, ChunkFile.write(records));
        });
    long number = index.acceptances().size() + 1L;
    var head = new HistoryHeads(world, roles).acceptance(number, acceptance);
    manifest = HistoryInventory.append(index, manifest, head, companions.chunks());
    acceptance = acceptance.withAfter(Fingerprint.of(manifest.bytes(world)).text());
    held.accept(
        manifest,
        companions.chunks(),
        companions.removed(),
        number,
        acceptance,
        new SharedRefresh());
    return new Decision(
        new DriftAccepted(selection.rows().size(), Optional.of(IndexAcceptance.id(number))),
        selection.findings());
  }

  /// Numerical records retain chunk order. Rows and diagnostics use position order.
  private record Selection(
      TreeMap<String, List<IndexRecord>> retired,
      List<Accepted> records,
      List<HistoryRow> rows,
      List<String> findings) {}

  /// Validate the entire selection first, including every visible span and hidden contributor.
  private static Selection classify(
      IndexView index,
      String dimension,
      Map<Position, State> current,
      List<Accepted> selected,
      String assembly)
      throws Refusal {
    var retired = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    var rows = new TreeMap<Position, HistoryRow>();
    var findings = new TreeMap<Position, String>();
    var records = new ArrayList<Accepted>();
    var live = new TreeMap<Position, IndexRecord>();
    for (var chunk : index.in(dimension).chunks().values()) {
      for (var record : chunk) {
        if (record.isLive()) live.put(Coordinates.fromSync(record.position()), record);
      }
    }
    for (var entry : selected) {
      var at = Coordinates.fromSync(entry.at());
      var state = current.get(at);
      var record = live.remove(at);
      var path = Chunk.of(dimension, entry.at()).path();
      if (state == null
          || record == null
          || !record.equals(numerical(index, entry))
          || !state.result().content().equals(entry.expected())
          || entry.expected().equals(entry.found())) {
        throw refusal(path, "drift selection differs from live evidence at " + at);
      }
      var names = contributors(state);
      if (names.stream().noneMatch(name -> name.startsWith(assembly + "."))) continue;
      if (shared(names)) {
        findings.put(
            at,
            SHARED_DRIFT
                + " "
                + dimension
                + " "
                + at
                + " "
                + String.join(", ", names)
                + ". Put the block back, or change the designs and apply until only one assembly uses this cell."
                + " Then run ae index accept-drift --assembly <assembly> --snapshot <hash>"
                + " for the remaining assembly with a fresh snapshot.");
        continue;
      }
      retired.computeIfAbsent(path, _ -> new ArrayList<>()).add(record);
      records.add(entry);
      rows.put(at, retirement(at, state, entry));
    }
    return new Selection(
        retired, records, List.copyOf(rows.values()), List.copyOf(findings.values()));
  }

  /// Resolve the exact live span using the permanent ID table, including the order of co-owners.
  static IndexRecord numerical(IndexView index, Accepted entry) throws Refusal {
    var manifest = index.manifest();
    var role = manifest.roles().get(entry.role());
    var owner = manifest.elements().get(entry.element());
    if (role == null || owner == null) {
      throw refusal("accepted", "unknown owner or role at " + entry.at());
    }
    var shares = new ArrayList<Integer>();
    int previous = 0;
    for (var name : entry.coOwners()) {
      var id = manifest.elements().get(name);
      if (id == null || id <= previous || id.equals(owner))
        throw refusal("accepted", "invalid co-owner order at " + entry.at());
      shares.add(id);
      previous = id;
    }
    return IndexRecord.live(
        entry.at(), role.id(), owner, Long.parseLong(entry.since().substring(2)), shares);
  }

  /// An ownerless clear still carries its setter. Earlier evidence has only the visible names.
  public static Set<String> contributors(State state) {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    state.claims().forEach(claim -> names.add(claim.setter().name()));
    state.result().owner().ifPresent(owner -> names.add(owner.element()));
    names.addAll(state.result().coOwners());
    return names;
  }

  static boolean shared(Set<String> names) {
    var first = names.iterator().next();
    var prefix = first.substring(0, first.indexOf('.') + 1);
    return names.stream().anyMatch(name -> !name.startsWith(prefix));
  }

  /// Preserve an irreversible refresh boundary, rebasing its empty state on the observed block.
  static HistoryRow retirement(Position at, State state, Accepted entry) {
    var found = entry.found();
    var after =
        state
            .refresh()
            .map(id ->
                new State(
                    found,
                    List.of(),
                    new Result(found, Optional.empty(), List.of()),
                    Optional.empty(),
                    Optional.of(id)));
    return new HistoryRow(at, Optional.of(state), after);
  }
}

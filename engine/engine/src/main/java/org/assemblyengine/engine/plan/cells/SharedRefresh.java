package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.ChunkFile;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.ChunkRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimFiles.Identity;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.StoreLocks;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// Publish a checked change of contributions. Only a change of visible ownership starts or retires
/// a numerical span.
public final class SharedRefresh implements IndexFiles.SharedHistory {
  /// Use the same checked history for both commit and recovery.
  public SharedRefresh() {}

  /// Publish the ordered inventory with the manifest and live companions.
  public record Activation(
      Optional<Fingerprint> previous, Map<String, byte[]> files, boolean removeScope) {}

  /// Prepare the index portion from a whole checked read under the world lock.
  public static Activation prepareActivation(
      OpenedWorld world, IndexView index, List<StoredReceipt> history) throws IOException {
    var path = world.store().resolve("ownership").resolve(IndexManifest.NAME);
    var previous = index.exists() ? Fingerprint.of(HistoryReads.read(path)) : null;
    return prepareActivation(world, index, history, previous);
  }

  /// Recovery has already checked the original fingerprint against the projected manifest.
  public static Activation prepareActivation(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> history,
      @Nullable Fingerprint previous)
      throws IOException {
    var states = ClaimHistory.activation(world, index, history);
    if (!index.exists()) return new Activation(Optional.empty(), Map.of(), false);
    var original = Objects.requireNonNull(previous);
    var features = new ArrayList<>(world.features());
    features.add(WorldFormat.SHARED_CLAIMS);
    var roles = ClaimHistory.roles(index);
    var files = new TreeMap<String, byte[]>();
    states.forEach((dimension, cells) -> {
      var identity = new Identity(world.world(), dimension, features);
      var touched = new TreeSet<String>();
      cells.keySet().forEach(at -> touched.add(path(dimension, at)));
      files.putAll(chunks(identity, cells, touched, roles));
    });
    var before = index.manifest();
    var manifest = SharedOwnership.withCompanions(before, before, files, Set.of());
    // Earlier inverses have no recorded numerical selection. A surviving chunk alone
    // cannot prove which spans they removed or reopened.
    var heads = HistoryInventory.derive(world, index, history, Map.of());
    heads.heads().forEach(head -> files.put(head.path(), head.bytes()));
    manifest = manifest.withHeads(heads.pairs(), heads.last());
    files.put(IndexManifest.NAME, manifest.activationBytes(world, features));
    var imported = world.historyPrefix().flatMap(prefix -> prefix.manifest());
    return new Activation(
        Optional.of(original),
        Collections.unmodifiableMap(files),
        imported.equals(Optional.of(original.text())));
  }

  /// Admit a checked stage zero only when there is a real change to record.
  public static Optional<IndexFiles.SharedChange> prepare(
      OpenedWorld world,
      SharedCells.Checked checked,
      IndexView index,
      List<StoredReceipt> history,
      String server,
      ReceiptStore.Review review)
      throws IOException {
    var plan = checked.plan();
    var verified = SharedCells.current(world, checked, index, history, 0);
    var request = plan.request(OptionalInt.empty());
    if (plan.blocking() || !plan.cells().units().isEmpty() || request.isEmpty()) {
      throw new Refusal(plan.planId(), "Expected a checked index-only change.");
    }
    var changes = ClaimPreflight.changes(checked, 0);
    if (changes.isEmpty()) return Optional.empty();
    var roles = plan.declared().roles();
    var identity = new Identity(world.world(), world.dimension(), world.features());
    var inputs =
        new ReceiptStore.IndexOnlyInputs(
            plan.planId(),
            server,
            world.dimension(),
            ReceiptPlan.confirmChunks(request.orElseThrow()),
            ReceiptPlan.releaseChunks(index.in(world.dimension()), plan.releases()));
    var used = new TreeMap<String, Role>();
    var prepared =
        new ReceiptStore(world)
            .prepareShared(
                inputs,
                review,
                id -> {
                  var bytes = ClaimPreflight.evidence(world, checked, changes, id);
                  used.putAll(
                      ClaimFiles.readForRecovery(identity, world.assembly(), roles, bytes).roles());
                  return bytes;
                });
    var rows = ClaimPreflight.resolve(changes, prepared.id());
    return Optional.of(change(world, identity, index, verified.current(), used, prepared, rows));
  }

  /// Check a sent proposal against the old index. Its rows are available even if its plan is gone.
  public static IndexFiles.SharedChange write(
      OpenedWorld world, IndexView index, List<StoredReceipt> history, StoredReceipt done)
      throws IOException {
    if (done.kind() instanceof StoredReceipt.Kind.Rollback)
      return SharedRollback.write(world, index, history, done);
    var proposal = new ArrayList<>(history);
    proposal.removeLast();
    proposal.add(done.withStatus(new StoredReceipt.Status.FailedUnanswered()));
    var assembly = done.claimEntry().orElseThrow().assembly();
    var dimension = new ReceiptStore(world).walk(done, _ -> {}).dimension();
    var verified =
        ClaimHistory.verify(world, index, proposal, done.planId(), assembly, dimension, Map.of());
    var last = verified.proposals().getLast();
    if (!last.receipt().id().equals(done.id())) {
      throw new Refusal(done.id(), "Missing records of proposed changes.");
    }
    var identity = new Identity(world.world(), dimension, world.features());
    return change(
        world,
        identity,
        index,
        verified.current(),
        last.claims().roles(),
        done,
        last.claims().rows());
  }

  /// Retain unrelated rows, including hidden contributors and empty refresh boundaries.
  private static IndexFiles.SharedChange change(
      OpenedWorld world,
      Identity identity,
      IndexView index,
      Map<Position, State> states,
      Map<String, Role> roles,
      StoredReceipt prepared,
      List<HistoryRow> rows)
      throws IOException {
    var companions = companions(identity, index, states, roles, rows);
    var ownership = new SharedOwnership(index, identity.dimension(), prepared, rows, roles);
    var manifest = ownership.manifest(companions.chunks(), companions.removed());
    companions.chunks().putAll(ownership.files());
    var head =
        new HistoryHeads(world, ClaimHistory.roles(manifest))
            .proposed(prepared, HistoryHeads.Transition.APPLY);
    manifest = HistoryInventory.append(index, manifest, head, companions.chunks());
    return new IndexFiles.SharedChange(
        prepared, manifest, companions.chunks(), companions.removed());
  }

  /// Undo the numerical merge while retaining ids, counters and every unrelated span.
  static IndexFiles.SharedChange inverse(
      OpenedWorld world,
      Identity identity,
      IndexView index,
      Map<Position, State> states,
      StoredReceipt target,
      StoredReceipt receipt,
      ClaimFiles.Receipt claims)
      throws IOException {
    var rows = claims.rows();
    var companions = companions(identity, index, states, claims.roles(), rows);
    var touched =
        rows.stream()
            .filter(HistoryRow::changesOwnership)
            .map(row -> Coordinates.toSync(row.at()))
            .toList();
    var undo = IndexChange.unmergePositions(index, target, receipt, identity.dimension(), touched);
    var manifest =
        SharedOwnership.withCompanions(
            undo.manifest(), index.manifest(), companions.chunks(), companions.removed());
    undo.chunks()
        .forEach((path, records) -> {
          if (records.isEmpty()) companions.removed().add(path);
          else companions.chunks().put(path, ChunkFile.write(records));
        });
    var transition = new HistoryHeads.Transition(Optional.of(target), Optional.empty());
    var head = new HistoryHeads(world, ClaimHistory.roles(manifest)).proposed(receipt, transition);
    manifest = HistoryInventory.append(index, manifest, head, companions.chunks());
    return new IndexFiles.SharedChange(
        receipt, manifest, companions.chunks(), companions.removed());
  }

  /// The changed companions and the paths whose last state disappeared.
  record Companions(Map<String, byte[]> chunks, Set<String> removed) {}

  /// A companion is independent of the numerical chunk, including on reversal.
  static Companions companions(
      Identity identity,
      IndexView index,
      Map<Position, State> states,
      Map<String, Role> roles,
      List<HistoryRow> rows) {
    var current = new TreeMap<>(states);
    var touched = new TreeSet<String>();
    for (var row : rows) {
      touched.add(path(identity.dimension(), row.at()));
      if (row.after().isPresent()) current.put(row.at(), row.after().orElseThrow());
      else current.remove(row.at());
    }
    var allRoles = new TreeMap<>(roles);
    index
        .manifest()
        .roles()
        .forEach((name, role) ->
            allRoles.put(
                name, new Role(name, role.spatialClass(), role.scoped(), role.runningWater())));
    var chunks = chunks(identity, current, touched, allRoles);
    touched.removeAll(chunks.keySet());
    return new Companions(chunks, touched);
  }

  /// Use the same chunk coordinates as the numerical index.
  private static String path(String dimension, Position at) {
    return Chunk.of(dimension, Coordinates.toSync(at)).claimsPath();
  }

  /// Keep every other row in each touched chunk, including hidden contributors.
  private static Map<String, byte[]> chunks(
      Identity identity,
      Map<Position, State> current,
      Set<String> touched,
      Map<String, Role> roles) {
    var grouped = new TreeMap<String, List<ChunkRow>>();
    current.forEach((at, state) -> {
      var path = path(identity.dimension(), at);
      if (touched.contains(path)) {
        grouped.computeIfAbsent(path, _ -> new ArrayList<>()).add(new ChunkRow(at, state));
      }
    });
    var chunks = new TreeMap<String, byte[]>();
    grouped.forEach((path, rows) -> chunks.put(path, ClaimFiles.writeChunk(identity, roles, rows)));
    return chunks;
  }

  @Override
  public void verifyHeads(
      OpenedWorld world, IndexView index, List<StoredReceipt> history, byte @Nullable [] appended)
      throws IOException {
    HistoryInventory.verifyChecked(world, index, history, appended);
  }

  /// A discarded proposal must still have a valid companion and leave the earlier chain intact.
  @Override
  public void verifyHistory(OpenedWorld world, IndexView index, List<StoredReceipt> history)
      throws IOException {
    if (!history.isEmpty()
        && history.getLast().kind() instanceof StoredReceipt.Kind.Rollback
        && history.getLast().status() instanceof StoredReceipt.Status.FailedUnanswered
        && history
            .getLast()
            .claimEntry()
            .flatMap(StoredReceipt.ClaimEntry::fingerprint)
            .isPresent()) {
      SharedRollback.verifyInverse(world, index, history, Map.of());
      return;
    }
    ClaimHistory.read(world, index, history);
  }

  /// The temporary failed status checks the proposal against the earlier index without applying it.
  @Override
  public void verifyProposal(OpenedWorld world, IndexView index, List<StoredReceipt> history)
      throws IOException {
    var last = history.getLast();
    if (last.kind() instanceof StoredReceipt.Kind.Rollback) {
      SharedRollback.verifyInverse(world, index, history, Map.of());
      return;
    }
    var apply = (StoredReceipt.Kind.Apply) last.kind();
    if (!Files.notExists(
        world.root().resolve(PlanPaths.directory(world, last.planId())),
        LinkOption.NOFOLLOW_LINKS)) {
      var assembly = last.claimEntry().orElseThrow().assembly();
      for (var original : OpenedWorld.readAll(world.root())) {
        if (!assembly.equals(original.assembly())) continue;
        try (var _ = StoreLocks.readPublication(original)) {
          var files = SharedCells.files(original, last.planId(), PlanReader.Location.PUBLISHED);
          var checked = SharedCells.historical(original, last.planId(), files);
          SharedCells.checkCurrent(original, checked, index, history, apply.stage().orElse(0));
          return;
        }
      }
    }
    ClaimHistory.read(world, index, history);
  }

  /// A receipt-free decision may touch only the chunks containing accepted cells.
  @Override
  public void verifyAcceptance(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> history,
      Map<String, byte[]> staged,
      Set<String> removed)
      throws IOException {
    var acceptance = index.acceptances().getLast();
    ClaimHistory.verify(
        world, index, history, "", world.assembly(), acceptance.dimension(), staged);
    var touched = new TreeSet<String>();
    for (var record : acceptance.records()) {
      var chunk = Chunk.of(acceptance.dimension(), record.at());
      touched.add(chunk.path());
      touched.add(chunk.claimsPath());
    }
    var named = new TreeSet<>(staged.keySet());
    named.addAll(removed);
    if (!touched.equals(named)) {
      throw new Refusal("accepted", "Pending files differ from the acceptance.");
    }
  }

  /// Replay a proposed index against the entire receipt chain, including an interrupted refresh.
  @Override
  public void verify(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> history,
      Map<String, byte[]> staged,
      Set<String> removed)
      throws IOException {
    var receipt = history.getLast();
    var dimension = new ReceiptStore(world).walk(receipt, _ -> {}).dimension();
    var rows =
        receipt.kind() instanceof StoredReceipt.Kind.Rollback
            ? SharedRollback.verifyInverse(world, index, history, staged).claims().rows()
            : verifyApply(world, index, history, staged, dimension);
    var touched = new TreeSet<String>();
    for (var row : rows) {
      var chunk = Chunk.of(dimension, Coordinates.toSync(row.at()));
      touched.add(chunk.claimsPath());
      if (row.changesOwnership()) touched.add(chunk.path());
    }
    var named = new TreeSet<>(staged.keySet());
    named.addAll(removed);
    if (!touched.equals(named)) {
      throw new Refusal(receipt.id(), "Pending files differ from the receipt.");
    }
  }

  /// A surviving apply opens new spans. An inverse instead reopens its predecessor's spans, checked
  /// against the entire claim chain during replay.
  private static List<HistoryRow> verifyApply(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> history,
      Map<String, byte[]> staged,
      String dimension)
      throws IOException {
    var receipt = history.getLast();
    var assembly = receipt.claimEntry().orElseThrow().assembly();
    var verified = ClaimHistory.verify(world, index, history, receipt.planId(), assembly, staged);
    var commits = verified.commits();
    if (commits.isEmpty() || !commits.getLast().receipt().equals(receipt)) {
      throw new Refusal(receipt.id(), "Missing records of applied changes.");
    }
    var rows = commits.getLast().claims().rows();
    SharedOwnership.verify(index, dimension, receipt, rows);
    return rows;
  }
}

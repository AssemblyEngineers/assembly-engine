package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.ChunkRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimFiles.Identity;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// Commit a checked change of contributions without a transaction. Only a change of visible
/// ownership starts or retires a numerical span.
public final class SharedRefresh implements IndexFiles.SharedHistory {
  /// Use the same checked history for both commit and recovery.
  public SharedRefresh() {}

  /// Admit a checked stage zero only when there is a real change to record.
  public static Optional<IndexFiles.Refresh> prepare(
      OpenedWorld world,
      SharedCells.Checked checked,
      IndexView index,
      List<StoredReceipt> history,
      String server)
      throws IOException {
    var plan = checked.plan();
    var verified = SharedCells.current(world, checked, index, history, 0);
    var request = plan.request(OptionalInt.empty());
    if (plan.blocking() || !plan.cells().units().isEmpty() || request.isEmpty()) {
      throw new Refusal(plan.planId(), "Expected a checked index-only change.");
    }
    var changes = checked.rows().stream().filter(row -> !row.before().equals(row.after())).toList();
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
                id -> {
                  var bytes =
                      ClaimFiles.writeReceipt(
                          identity, world.assembly(), roles, ClaimPreflight.resolve(changes, id));
                  used.putAll(
                      ClaimFiles.readForRecovery(identity, world.assembly(), roles, bytes).roles());
                  return bytes;
                });
    var rows = ClaimPreflight.resolve(changes, prepared.id());
    return Optional.of(change(identity, index, verified.current(), used, prepared, rows));
  }

  /// Retain unrelated rows, including hidden contributors and empty refresh boundaries.
  private static IndexFiles.Refresh change(
      Identity identity,
      IndexView index,
      Map<Position, State> states,
      Map<String, Role> roles,
      StoredReceipt prepared,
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
    var ownership = new SharedOwnership(index, identity.dimension(), prepared, rows, roles);
    var manifest = ownership.manifest(chunks, touched);
    chunks.putAll(ownership.files());
    return new IndexFiles.Refresh(prepared, manifest, chunks, touched);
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

  /// A discarded proposal must still have a valid companion and leave the earlier chain intact.
  @Override
  public void verifyHistory(OpenedWorld world, IndexView index, List<StoredReceipt> history)
      throws IOException {
    ClaimHistory.read(world, index, history);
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
    var assembly = receipt.claimEntry().orElseThrow().assembly();
    var verified = ClaimHistory.verify(world, index, history, receipt.planId(), assembly, staged);
    var commits = verified.commits();
    if (commits.isEmpty() || !commits.getLast().receipt().equals(receipt)) {
      throw new Refusal(receipt.id(), "Missing committed claim evidence.");
    }
    var dimension = ((StoredReceipt.Request.Unsent) receipt.request()).dimension();
    var rows = commits.getLast().claims().rows();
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
    SharedOwnership.verify(index, dimension, receipt, rows);
  }
}

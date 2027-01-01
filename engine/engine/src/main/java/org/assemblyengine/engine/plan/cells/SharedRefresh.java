package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.ChunkRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimFiles.Identity;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// A refresh changes the evidence for an existing visible result. Its numerical ownership span
/// continues through the refresh, including the receipt that established the original.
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
    if (plan.blocking()
        || !plan.cells().units().isEmpty()
        || !plan.cells().confirms().isEmpty()
        || !plan.releases().names().isEmpty()) {
      throw new Refusal(plan.planId(), "Expected an index-only refresh without ownership changes.");
    }
    var changes = checked.rows().stream().filter(row -> !row.before().equals(row.after())).toList();
    if (changes.isEmpty()) return Optional.empty();
    var roles = plan.declared().roles();
    var identity = new Identity(world.world(), world.dimension(), world.features());
    var used = new TreeMap<String, Role>();
    var prepared =
        new ReceiptStore(world)
            .prepareShared(
                plan.planId(),
                server,
                id -> evidence(identity, world.assembly(), roles, changes, id, used));
    var current = new TreeMap<>(verified.current());
    var touched = new TreeSet<String>();
    for (var row : ClaimPreflight.resolve(changes, prepared.id())) {
      touched.add(path(world.dimension(), row.at()));
      current.put(row.at(), row.after().orElseThrow());
    }
    var allRoles = new TreeMap<>(roles);
    index
        .manifest()
        .roles()
        .forEach((name, role) ->
            allRoles.put(
                name, new Role(name, role.spatialClass(), role.scoped(), role.runningWater())));
    var chunks = chunks(identity, current, touched, allRoles);
    return Optional.of(
        new IndexFiles.Refresh(
            prepared, manifest(index.manifest(), prepared.id(), chunks, used), chunks));
  }

  /// Only an unchanged result can keep its numerical span. Check this before preparing a receipt.
  private static byte[] evidence(
      Identity identity,
      String assembly,
      Map<String, Role> roles,
      List<PlanRow> changes,
      String id,
      Map<String, Role> used) {
    var rows = ClaimPreflight.resolve(changes, id);
    for (var row : rows) {
      if (!row.before().map(State::result).equals(row.after().map(State::result))
          || row.after().isEmpty()) {
        throw new IllegalArgumentException("Expected unchanged ownership at " + row.at());
      }
    }
    var bytes = ClaimFiles.writeReceipt(identity, assembly, roles, rows);
    used.putAll(ClaimFiles.readForRecovery(identity, assembly, roles, bytes).roles());
    return bytes;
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

  /// Hidden contributions can introduce a role without adding an owner.
  private static IndexManifest manifest(
      IndexManifest before, String id, Map<String, byte[]> chunks, Map<String, Role> declarations) {
    var claims = new TreeMap<>(before.claims().orElseThrow());
    chunks.forEach((path, bytes) -> claims.put(path, Fingerprint.of(bytes).text()));
    var roles = new TreeMap<>(before.roles());
    int next = before.nextRole();
    for (var role : new TreeMap<>(declarations).values()) {
      if (!roles.containsKey(role.name())) {
        roles.put(
            role.name(),
            new IndexManifest.Role(
                role.spatialClass(), next++, role.scoped(), role.runningWater()));
      }
    }
    return new IndexManifest(
        before.elements(),
        roles,
        before.nextElement(),
        next,
        before.files(),
        Optional.of(id),
        Optional.of(claims));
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
      OpenedWorld world, IndexView index, List<StoredReceipt> history, Map<String, byte[]> staged)
      throws IOException {
    var receipt = history.getLast();
    var assembly = receipt.claimEntry().orElseThrow().assembly();
    var verified = ClaimHistory.verify(world, index, history, receipt.planId(), assembly, staged);
    var commits = verified.commits();
    if (commits.isEmpty() || !commits.getLast().receipt().equals(receipt)) {
      throw new Refusal(receipt.id(), "Missing committed claim evidence.");
    }
    var touched = new TreeSet<String>();
    for (var row : commits.getLast().claims().rows()) {
      if (!row.before().map(State::result).equals(row.after().map(State::result))) {
        throw new Refusal(receipt.id(), "Changed ownership at " + row.at());
      }
      touched.add(path(((StoredReceipt.Request.Unsent) receipt.request()).dimension(), row.at()));
    }
    if (!touched.equals(staged.keySet())) {
      throw new Refusal(receipt.id(), "Pending companions differ from the receipt.");
    }
  }
}

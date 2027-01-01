package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.ChunkFile;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.receipt.StoredReceipt.ConfirmChunk;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// Project the visible part of the claim changes into the permanent numerical tables and spans.
final class SharedOwnership {
  private final IndexManifest before;
  private final StoredReceipt receipt;
  private final TreeMap<String, Integer> elements;
  private final TreeMap<String, IndexManifest.Role> roles;
  private final Map<String, byte[]> files = new TreeMap<>();

  /// Collect the numerical puts by chunk after allocating all new ids in name order.
  SharedOwnership(
      IndexView index,
      String dimension,
      StoredReceipt receipt,
      List<HistoryRow> rows,
      Map<String, Role> declarations) {
    before = index.manifest();
    this.receipt = receipt;
    elements = new TreeMap<>(before.elements());
    roles = new TreeMap<>(before.roles());
    allocate(rows, declarations);
    var changes = new TreeMap<String, Map<Position, HistoryRow>>();
    for (var row : rows) {
      if (!row.changesOwnership()) continue;
      var path = Chunk.of(dimension, Coordinates.toSync(row.at())).path();
      changes.computeIfAbsent(path, _ -> new TreeMap<>()).put(row.at(), row);
    }
    changes.forEach((path, changed) ->
        files.put(path, merge(index.chunks().getOrDefault(path, List.of()), changed)));
  }

  /// Allocate only visible names, but include declarations used by hidden contributions too.
  private void allocate(List<HistoryRow> rows, Map<String, Role> declarations) {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var row : rows) {
      row.after()
          .ifPresent(state -> {
            state.result().owner().ifPresent(owner -> names.add(owner.element()));
            names.addAll(state.result().coOwners());
          });
    }
    for (var name : names) {
      elements.putIfAbsent(name, before.nextElement() + elements.size() - before.elements().size());
    }
    for (var role : new TreeMap<>(declarations).values()) {
      int id = before.nextRole() + roles.size() - before.roles().size();
      roles.putIfAbsent(
          role.name(),
          new IndexManifest.Role(role.spatialClass(), id, role.scoped(), role.runningWater()));
    }
  }

  /// Retire only live spans at changed positions and keep every historical record.
  private byte[] merge(List<IndexRecord> records, Map<Position, HistoryRow> changed) {
    var next = new ArrayList<IndexRecord>();
    for (var record : records) {
      boolean retire =
          record.isLive() && changed.containsKey(Coordinates.fromSync(record.position()));
      next.add(retire ? record.withUntil(receipt.number()) : record);
    }
    for (var row : changed.values()) {
      row.after()
          .ifPresent(state ->
              state
                  .result()
                  .owner()
                  .ifPresent(owner -> {
                    var shares =
                        state.result().coOwners().stream().map(elements::get).sorted().toList();
                    next.add(
                        IndexRecord.live(
                            Coordinates.toSync(row.at()),
                            Objects.requireNonNull(roles.get(owner.role().name())).id(),
                            Objects.requireNonNull(elements.get(owner.element())),
                            receipt.number(),
                            shares));
                  }));
    }
    next.sort(IndexRecord.ORDER);
    return ChunkFile.write(next);
  }

  Map<String, byte[]> files() {
    return files;
  }

  /// Keep every untouched fingerprint and remove companions whose last state has left.
  IndexManifest manifest(Map<String, byte[]> companions, Set<String> removed) {
    var claims = new TreeMap<>(before.claims().orElseGet(TreeMap::new));
    removed.forEach(claims::remove);
    companions.forEach((path, bytes) -> claims.put(path, Fingerprint.of(bytes).text()));
    var numerical = new TreeMap<>(before.files());
    files.forEach((path, bytes) -> numerical.put(path, Fingerprint.of(bytes).text()));
    return new IndexManifest(
        elements,
        roles,
        before.nextElement() + elements.size() - before.elements().size(),
        before.nextRole() + roles.size() - before.roles().size(),
        numerical,
        Optional.of(receipt.id()),
        Optional.of(claims));
  }

  /// The journal must retire and open exactly the spans named by the transition. The full replay
  /// separately checks the owner, role, shares and source of each resulting live record.
  static void verify(
      IndexView index, String dimension, StoredReceipt receipt, List<HistoryRow> rows)
      throws Refusal {
    var retired = new TreeSet<Position>();
    var opened = new TreeSet<Position>();
    for (var records : index.in(dimension).chunks().values()) {
      for (var record : records) {
        var at = Coordinates.fromSync(record.position());
        if (record.until() == receipt.number() && !retired.add(at))
          throw new Refusal(receipt.id(), "Repeated retirement at " + at);
        if (record.since() == receipt.number() && !opened.add(at))
          throw new Refusal(receipt.id(), "Repeated owner at " + at);
      }
    }
    for (var row : rows) {
      if (!row.changesOwnership()) continue;
      if (row.before().map(State::result).flatMap(result -> result.owner()).isPresent()) {
        if (!retired.remove(row.at()))
          throw new Refusal(receipt.id(), "Missing retirement at " + row.at());
      }
      if (row.after().map(State::result).flatMap(result -> result.owner()).isPresent()) {
        if (!opened.remove(row.at()))
          throw new Refusal(receipt.id(), "Missing new owner at " + row.at());
      }
    }
    if (!retired.isEmpty() || !opened.isEmpty())
      throw new Refusal(receipt.id(), "Unexpected ownership spans.");
  }

  /// An unsent apply confirms each new visible result. Only an earlier local owner or share that
  /// has left the contribution set can supply a release chunk.
  static void checkChunks(String dimension, StoredReceipt receipt, List<HistoryRow> rows)
      throws Refusal {
    var confirms =
        new TreeSet<ConfirmChunk>(
            Comparator.comparingLong(ConfirmChunk::cx).thenComparingLong(ConfirmChunk::cz));
    var releases = new TreeSet<>(confirms);
    var prefix = receipt.claimEntry().orElseThrow().assembly() + ".";
    for (var row : rows) {
      if (!row.changesOwnership()) continue;
      var chunk = Chunk.of(dimension, Coordinates.toSync(row.at()));
      var coordinate = new ConfirmChunk(chunk.cx(), chunk.cz());
      if (row.after().map(State::result).flatMap(result -> result.owner()).isPresent())
        confirms.add(coordinate);
      if (row.before().isEmpty()) continue;
      var result = row.before().orElseThrow().result();
      var names = new TreeSet<>(result.coOwners());
      result.owner().ifPresent(owner -> names.add(owner.element()));
      row.after()
          .ifPresent(state -> state.claims().forEach(claim -> names.remove(claim.setter().name())));
      if (names.stream().anyMatch(name -> name.startsWith(prefix))) releases.add(coordinate);
    }
    var apply = (StoredReceipt.Kind.Apply) receipt.kind();
    if (!List.copyOf(confirms).equals(apply.confirmChunks())
        || !releases.containsAll(apply.releaseChunks())) {
      throw new Refusal(receipt.id(), "Receipt chunks differ from the changes.");
    }
  }
}

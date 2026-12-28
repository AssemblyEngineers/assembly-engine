package org.assemblyengine.engine.index;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.jspecify.annotations.Nullable;

/// Reconstruct ownership spans using the merge rules and the checked manifest's permanent IDs. Only
/// live shares at affected cells participate in a merge. Retired spans and the deltas needed for
/// reversals are kept separately, so a long history never rereads an earlier chunk per receipt.
public final class OriginalIndex {
  private final IndexView actual;
  private final Map<Spot, List<IndexRecord>> live = new LinkedHashMap<>();
  private final Map<Integer, Set<Spot>> holders = new LinkedHashMap<>();
  private final Set<Span> retired = new LinkedHashSet<>();
  private final Set<Span> accepted = new LinkedHashSet<>();
  private final Map<String, Map<Spot, Delta>> applied = new LinkedHashMap<>();
  private final Map<Span, Content> contents = new LinkedHashMap<>();
  private final Set<Chunk> uncertain = new LinkedHashSet<>();
  private final Set<Spot> unverified = new LinkedHashSet<>();
  private final Set<Integer> elements = new LinkedHashSet<>();
  private final Set<Integer> roles = new LinkedHashSet<>();
  private boolean missing;

  /// One cell in the dimension of the request, rather than a position shared between dimensions.
  private record Spot(Chunk chunk, Position at) {
    static Spot at(String dimension, Position at) {
      return new Spot(Chunk.of(dimension, at), at);
    }
  }

  /// Distinguishes otherwise identical records in different dimensions.
  private record Span(Spot spot, IndexRecord record) {}

  /// The live shares before and after one merge and the spans it retired.
  private record Delta(
      List<IndexRecord> before, List<IndexRecord> after, List<IndexRecord> ended) {}

  /// The cells for which the checked index establishes coverage.
  public static final class Coverage {
    private final Set<Chunk> chunks;
    private final Set<Spot> cells;

    private Coverage(Set<Chunk> chunks, Set<Spot> cells) {
      this.chunks = Set.copyOf(chunks);
      this.cells = Set.copyOf(cells);
    }

    /// A damaged plan can hide adoptions and releases in its recorded chunks. A checked request
    /// gives more precise coverage for its writes.
    public boolean knows(String dimension, Position at) {
      var spot = Spot.at(dimension, at);
      return !chunks.contains(spot.chunk()) && !cells.contains(spot);
    }
  }

  /// Starts the replay with the checked index against which the spans will be compared.
  public OriginalIndex(IndexView actual) {
    this.actual = actual;
  }

  /// Reconstruct the changes to live ownership, including a release with no transaction.
  public void apply(
      StoredReceipt receipt,
      StoredReceipt.Kind.Apply apply,
      String dimension,
      List<Cell> cells,
      PlanReading.@Nullable Request request) {
    var delta = new LinkedHashMap<Spot, Delta>();
    if (receipt.status() instanceof StoredReceipt.Status.RolledBack)
      applied.put(receipt.id(), delta);
    var touched = new LinkedHashMap<Spot, Content>();
    cells.forEach(cell -> touched.put(Spot.at(dimension, cell.at()), cell.write()));
    if (request == null) {
      obscure(apply, dimension, touched.keySet());
      return;
    }
    request
        .cells()
        .confirms()
        .forEach(confirm -> touched.put(Spot.at(dimension, confirm.at()), confirm.from()));
    var released = actual.elementIds(request.releases().names());
    var affected = new LinkedHashSet<>(touched.keySet());
    for (var id : released) {
      for (var spot : holders.getOrDefault(id, Set.of())) {
        if (spot.chunk().dimension().equals(dimension)) affected.add(spot);
      }
    }
    if (!before(affected).matches(apply, request)) {
      obscure(apply, dimension, affected);
      return;
    }
    if (!IndexChange.rolesAgree(actual.manifest(), request.declared())) throw invalid();
    verifyNames(request);
    var merge = IndexChange.replay(actual.manifest(), request, released, receipt.number());
    for (var spot : affected) {
      var old = live.getOrDefault(spot, List.of());
      var write = touched.get(spot);
      var changed = merge.records(old, write == null ? Set.of() : Set.of(spot.at()));
      var next = changed.stream().filter(IndexRecord::isLive).toList();
      if (old.equals(next)) continue;
      var ended = changed.stream().filter(record -> !record.isLive()).toList();
      delta.put(spot, new Delta(old, next, ended));
      remember(spot, receipt, write, merge.scopedWrites().get(spot.at()), ended, next);
      replace(spot, next);
    }
  }

  /// Every ownership name used by the merge must have a permanent ID in the checked manifest.
  private void verifyNames(PlanReading.Request request) {
    var manifest = actual.manifest();
    for (var owner : request.cells().owners().values()) {
      if (!manifest.roles().containsKey(owner.role().name())
          || !manifest.elements().containsKey(owner.element())) throw invalid();
    }
    for (var names : request.cells().coOwners().values()) {
      if (!manifest.elements().keySet().containsAll(names)) throw invalid();
    }
  }

  /// A missing plan obscures exactly the checked request cells and its coverage chunks.
  private void obscure(StoredReceipt.Kind.Apply apply, String dimension, Set<Spot> affected) {
    missing = true;
    unverified.addAll(affected);
    apply
        .confirmChunks()
        .forEach(chunk -> uncertain.add(new Chunk(dimension, chunk.cx(), chunk.cz())));
    apply
        .releaseChunks()
        .forEach(chunk -> uncertain.add(new Chunk(dimension, chunk.cx(), chunk.cz())));
  }

  /// Only these cells can affect release coverage or the scoped slot of the incoming writes.
  private IndexView before(Set<Spot> affected) {
    var chunks = new TreeMap<String, List<IndexRecord>>();
    for (var spot : affected) {
      var records = live.get(spot);
      if (records != null) {
        chunks.computeIfAbsent(spot.chunk().path(), _ -> new ArrayList<>()).addAll(records);
      }
    }
    return new IndexView(true, actual.manifest(), chunks, List.of());
  }

  /// Keep the exact content of a carried share for a later acceptance.
  private void remember(
      Spot spot,
      StoredReceipt receipt,
      @Nullable Content write,
      @Nullable Integer scopedRole,
      List<IndexRecord> ended,
      List<IndexRecord> next) {
    for (var record : ended) retired.add(new Span(spot, record));
    for (var record : next) {
      if (record.since() != receipt.number()) continue;
      // A simultaneous co-owner release can carry another role through a scoped write.
      var source = scopedRole == null || scopedRole == record.role() ? write : null;
      if (source == null) {
        for (var prior : ended) {
          if (prior.role() == record.role())
            source = contents.get(new Span(spot, prior.withUntil(0)));
        }
      }
      if (source == null) throw invalid();
      contents.put(new Span(spot, record), source);
      elements.add(record.element());
      elements.addAll(record.coOwners());
      roles.add(record.role());
    }
  }

  /// Keep the reverse lookup current so a release visits only its own holders.
  private void replace(Spot spot, List<IndexRecord> next) {
    for (var record : live.getOrDefault(spot, List.of())) {
      Objects.requireNonNull(holders.get(record.element())).remove(spot);
      record.coOwners().forEach(id -> Objects.requireNonNull(holders.get(id)).remove(spot));
    }
    if (next.isEmpty()) live.remove(spot);
    else live.put(spot, next);
    for (var record : next) {
      holders.computeIfAbsent(record.element(), _ -> new LinkedHashSet<>()).add(spot);
      record
          .coOwners()
          .forEach(id -> holders.computeIfAbsent(id, _ -> new LinkedHashSet<>()).add(spot));
    }
  }

  /// A reversal must name a completed apply and restore exactly its own changes.
  public void undo(StoredReceipt receipt, StoredReceipt.Kind.Rollback undo) {
    var changes = applied.remove(undo.rollsBack());
    if (changes == null || !(receipt.status() instanceof StoredReceipt.Status.Done))
      throw invalid();
    changes.forEach((spot, delta) -> {
      var surviving = surviving(spot, delta.after());
      if (!surviving.equals(live.getOrDefault(spot, List.of()))) throw invalid();
      delta.ended().forEach(record -> retired.remove(new Span(spot, record)));
      replace(spot, surviving(spot, delta.before()));
    });
  }

  /// Acceptance removes a share independently of the merge, even if the merge retained it.
  private List<IndexRecord> surviving(Spot spot, List<IndexRecord> records) {
    return records.stream().filter(record -> !accepted.contains(new Span(spot, record))).toList();
  }

  /// Acceptance retires the exact indexed share and names the content it was expected to hold.
  public void accept(IndexAcceptance acceptance) {
    for (var entry : acceptance.records()) {
      var spot = Spot.at(acceptance.dimension(), entry.at());
      if (uncertain.contains(spot.chunk()) || unverified.contains(spot)) continue;
      var record = accepted(entry);
      var records = new ArrayList<>(live.getOrDefault(spot, List.of()));
      if (!records.remove(record) || !entry.expected().equals(contents.get(new Span(spot, record))))
        throw invalid();
      accepted.add(new Span(spot, record));
      replace(spot, records);
    }
  }

  /// Interpret the accepted names using the IDs that survive rollback.
  private IndexRecord accepted(IndexAcceptance.Accepted entry) {
    var manifest = actual.manifest();
    var role = manifest.roles().get(entry.role());
    var owner = manifest.elements().get(entry.element());
    if (role == null || owner == null) throw invalid();
    var shares =
        entry.coOwners().stream()
            .map(name -> {
              var id = manifest.elements().get(name);
              if (id == null) throw invalid();
              return id;
            })
            .toList();
    return IndexRecord.live(
        entry.at(), role.id(), owner, Long.parseLong(entry.since().substring(2)), shares);
  }

  /// Account for every surviving and retired record. A complete history must also account for every
  /// permanent ID, including those of a rolled-back apply.
  public Coverage complete() {
    var coverage = new Coverage(uncertain, unverified);
    var expected = new LinkedHashSet<>(retired);
    live.forEach(
        (spot, records) -> records.forEach(record -> expected.add(new Span(spot, record))));
    actual
        .chunks()
        .forEach((path, records) -> {
          var chunk = Chunk.parse(path).orElseThrow();
          for (var record : records) {
            var spot = new Spot(chunk, record.position());
            if (coverage.knows(chunk.dimension(), spot.at())
                && !expected.remove(new Span(spot, record))) throw invalid();
          }
        });
    for (var span : expected) {
      if (coverage.knows(span.spot().chunk().dimension(), span.spot().at())) throw invalid();
    }
    if (!missing
        && (elements.size() != actual.manifest().elements().size()
            || roles.size() != actual.manifest().roles().size())) throw invalid();
    return coverage;
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("inconsistent ownership evidence");
  }
}

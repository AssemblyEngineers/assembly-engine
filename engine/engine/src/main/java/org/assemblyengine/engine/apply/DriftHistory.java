package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.DriftJudge.drift;
import static org.assemblyengine.engine.apply.DriftJudge.receipt;

import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.core.PlanCell;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.jspecify.annotations.Nullable;

/// Resolves the content left for a covered ownership record. A release can advance its ownership
/// receipt without writing or adopting the cell. Each such step must be the exact co-ownership
/// change the applied stage made to the immediately preceding record of the same cell and role.
final class DriftHistory {
  private final Path site;
  private final ReceiptStore store;
  private final IndexView index;
  private final Map<Long, StoredReceipt> receipts;
  private final String dimension;
  private final Map<IndexRecord, IndexRecord> predecessors = new LinkedHashMap<>();
  private final Map<Long, Set<Position>> wanted = new LinkedHashMap<>();
  private final Map<Long, Writes> writes = new LinkedHashMap<>();
  private final Map<Long, Outcome<AppliedPlan>> plans = new LinkedHashMap<>();

  /// Uses one checked view and receipt store for the lifetime of a snapshot judgment.
  DriftHistory(
      Path site,
      ReceiptStore store,
      IndexView index,
      Map<Long, StoredReceipt> receipts,
      String dimension) {
    this.site = site;
    this.store = store;
    this.index = index;
    this.receipts = receipts;
    this.dimension = dimension;
  }

  /// The receipt that supplies the content can be older than the receipt that owns the record.
  record Expected(StoredReceipt source, Content content) {}

  /// Keep the live receipts' refusal order even when their evidence comes from earlier receipts.
  Outcome<Map<IndexRecord, Expected>> expected(List<IndexRecord> covered) throws EngineIoException {
    covered.forEach(this::traceCandidates);
    var expected = new LinkedHashMap<IndexRecord, Expected>();
    for (IndexRecord record :
        covered.stream().sorted(Comparator.comparingLong(IndexRecord::since)).toList()) {
      switch (resolve(record)) {
        case Outcome.Refused<Expected> refused -> {
          return refused.refusedAs();
        }
        case Outcome.Done<Expected> found -> expected.put(record, found.value());
      }
    }
    return new Outcome.Done<>(expected);
  }

  /// Collect candidate cells before reading any receipts, so each request and needed plan is read
  /// once, with only relevant content kept. A candidate does not prove that a release occurred.
  private void traceCandidates(IndexRecord record) {
    IndexRecord current = record;
    while (true) {
      wanted.computeIfAbsent(current.since(), _ -> new LinkedHashSet<>()).add(current.position());
      Optional<IndexRecord> prior = predecessor(current);
      if (prior.isEmpty()) {
        return;
      }
      predecessors.put(current, prior.get());
      current = prior.get();
    }
  }

  /// The reader guarantees non-overlapping spans ordered by cell, role and since. The adjacent
  /// record must end at this record's since to establish continuity across the release.
  private Optional<IndexRecord> predecessor(IndexRecord record) {
    StoredReceipt since = receipt(receipts, record.since());
    var apply = (StoredReceipt.Kind.Apply) since.kind();
    if (apply.releaseChunks().isEmpty() || !(since.status() instanceof StoredReceipt.Status.Done)) {
      return Optional.empty();
    }
    Chunk chunk = Chunk.of(dimension, record.position());
    if (!apply.releaseChunks().contains(new StoredReceipt.ConfirmChunk(chunk.cx(), chunk.cz()))) {
      return Optional.empty();
    }
    List<IndexRecord> records = index.records(chunk);
    int at = Collections.binarySearch(records, record, IndexRecord.ORDER);
    if (at <= 0) {
      return Optional.empty();
    }
    IndexRecord prior = records.get(at - 1);
    return prior.role() == record.role()
            && prior.position().equals(record.position())
            && prior.until() == record.since()
        ? Optional.of(prior)
        : Optional.empty();
  }

  /// Follow only proven releases. Each predecessor starts earlier, so the walk cannot cycle.
  private Outcome<Expected> resolve(IndexRecord record) throws EngineIoException {
    IndexRecord current = record;
    while (true) {
      StoredReceipt since = receipt(receipts, current.since());
      Writes request = writes.get(since.number());
      if (request == null) {
        request = readWrites(since);
        writes.put(since.number(), request);
      }
      if (!dimension.equals(request.dimension())) {
        return drift(Cause.WRONG_PLAN, since.id());
      }

      Content written = request.cells().get(current.position());
      IndexRecord prior = predecessors.get(current);
      if (written != null && prior == null) {
        return new Outcome.Done<>(new Expected(since, written));
      }

      Outcome<AppliedPlan> read = plans.get(since.number());
      if (read == null) {
        read = readPlan(since);
        plans.put(since.number(), read);
      }
      if (read instanceof Outcome.Refused<AppliedPlan> refused) {
        return refused.refusedAs();
      }
      AppliedPlan plan = ((Outcome.Done<AppliedPlan>) read).value();
      PlannedCell cell = plan.cells().get(current.position());
      if ((written != null) != (cell != null && cell.confirmed().isEmpty())) {
        return drift(Cause.WRONG_PLAN, since.id());
      }
      if (cell != null && cell.replaces(current, index.manifest())) {
        return replacement(since, current, cell, written);
      }
      if (prior == null || !retains(plan, prior, current)) {
        return drift(Cause.WRONG_PLAN, since.id());
      }
      current = prior;
    }
  }

  /// Request content is evidence only for ownership records in the request's dimension.
  private record Writes(String dimension, Map<Position, Content> cells) {}

  /// Scan the fingerprinted request while keeping only writes at positions this judgment needs.
  private Writes readWrites(StoredReceipt since) throws EngineIoException {
    Set<Position> positions = Objects.requireNonNull(wanted.get(since.number()));
    var cells = new LinkedHashMap<Position, Content>();
    ReceiptStore.Walked request =
        store.walk(
            since,
            cell -> {
              if (positions.contains(cell.at())) {
                cells.putIfAbsent(cell.at(), cell.write());
              }
            });
    return new Writes(request.dimension(), cells);
  }

  /// The releases and cells of the stage that contributed to this receipt's merge.
  private record AppliedPlan(
      Set<Integer> released, long through, Map<Position, PlannedCell> cells) {}

  /// Preserve the plan reader's finding when a receipt needs plan evidence.
  private Outcome<AppliedPlan> readPlan(StoredReceipt since) throws EngineIoException {
    return switch (PlanReader.read(site, since.planId())) {
      case Reading.Refused(var refused) ->
          new Outcome.Refused<>(List.of(PlanReader.unreadable(since.planId(), refused.cause())));
      case Reading.Accepted(var whole) -> appliedStage(since, whole);
    };
  }

  /// A later stage's writes and a first stage's releases belong only to their respective receipts.
  private Outcome<AppliedPlan> appliedStage(StoredReceipt since, PlanReading.Accepted whole) {
    var stage = ((StoredReceipt.Kind.Apply) since.kind()).stage();
    Optional<PlanReading.Accepted> applied =
        stage.isPresent() ? whole.forReceipt(stage.getAsInt()) : whole.forReceipt();
    if (applied.isEmpty() || !dimension.equals(whole.dimension())) {
      return drift(Cause.WRONG_PLAN, since.id());
    }
    PlanReading.Accepted plan = applied.get();
    Set<Position> positions = Objects.requireNonNull(wanted.get(since.number()));
    var cells = new LinkedHashMap<Position, PlannedCell>();
    for (List<Cell> unit : plan.cells().units()) {
      for (Cell cell : unit) {
        if (positions.contains(cell.at())) {
          cells.put(cell.at(), plannedCell(plan, cell.at(), null));
        }
      }
    }
    for (PlanReading.Confirm confirm : plan.cells().confirms()) {
      if (positions.contains(confirm.at())) {
        cells.put(confirm.at(), plannedCell(plan, confirm.at(), confirm.from()));
      }
    }
    return new Outcome.Done<>(
        new AppliedPlan(
            index.elementIds(plan.releases().names()), plan.releases().through(), cells));
  }

  /// Project ownership onto touched cells, including writes without an owner.
  private static PlannedCell plannedCell(
      PlanReading.Accepted plan, Position at, @Nullable Content confirmed) {
    return new PlannedCell(
        Optional.ofNullable(plan.cells().owners().get(at)),
        plan.cells().coOwners().getOrDefault(at, List.of()),
        Optional.ofNullable(confirmed));
  }

  /// A cell touched by the applied stage. Only a confirmation supplies content from the plan.
  private record PlannedCell(
      Optional<PlanCell.Owner> owner, List<String> coOwners, Optional<Content> confirmed) {
    /// A scoped write replaces only its own role. A confirmation or other write replaces all roles.
    boolean replaces(IndexRecord record, IndexManifest manifest) {
      return confirmed.isPresent()
          || owner.isEmpty()
          || !owner.get().role().scoped()
          || ownsRole(owner.get(), record, manifest);
    }
  }

  /// A write or confirmation can supply content only for the share it installs.
  private Outcome<Expected> replacement(
      StoredReceipt since, IndexRecord record, PlannedCell cell, @Nullable Content written) {
    PlanCell.Owner owner = cell.owner().orElse(null);
    Content content = cell.confirmed().orElse(written);
    IndexManifest manifest = index.manifest();
    if (content == null
        || owner == null
        || !ownsRole(owner, record, manifest)
        || !Integer.valueOf(record.element()).equals(manifest.elements().get(owner.element()))
        || cell.coOwners().size() != record.coOwners().size()
        || !index.elementIds(cell.coOwners()).containsAll(record.coOwners())) {
      return drift(Cause.WRONG_PLAN, since.id());
    }
    return new Outcome.Done<>(new Expected(since, content));
  }

  private static boolean ownsRole(
      PlanCell.Owner owner, IndexRecord record, IndexManifest manifest) {
    IndexManifest.Role role = manifest.roles().get(owner.role().name());
    return role != null && role.id() == record.role();
  }

  /// A carried share keeps its primary owner and loses exactly the co-owners the stage releases.
  private boolean retains(AppliedPlan plan, IndexRecord prior, IndexRecord current) {
    if (prior.since() > plan.through()
        || prior.element() != current.element()
        || plan.released().contains(prior.element())
        || prior.coOwners().size() <= current.coOwners().size()
        || !(receipt(receipts, prior.since()).status() instanceof StoredReceipt.Status.Done)) {
      return false;
    }
    return prior.coOwners().stream()
        .filter(owner -> !plan.released().contains(owner))
        .toList()
        .equals(current.coOwners());
  }
}

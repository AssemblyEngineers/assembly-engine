package org.assemblyengine.engine.ownership;

import java.nio.file.Path;
import java.util.ArrayList;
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
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.jspecify.annotations.Nullable;

/// Traces an ownership record through releases that advanced its receipt without replacing its
/// share. Each step must match the applied stage's co-ownership change to the immediately preceding
/// record of the same cell and role.
public final class OwnershipHistory {
  private final ReceiptStore store;
  private final IndexView index;
  private final Map<Long, StoredReceipt> receipts;
  private final String dimension;
  private final Map<IndexRecord, IndexRecord> predecessors = new LinkedHashMap<>();
  private final Map<Long, Set<Position>> wanted = new LinkedHashMap<>();
  private final Map<Long, Writes> writes = new LinkedHashMap<>();
  private final Map<Long, Outcome<AppliedPlan>> plans = new LinkedHashMap<>();

  /// Uses one checked view and receipt store for a batch of records in the same dimension.
  public OwnershipHistory(
      Path site,
      ReceiptStore store,
      IndexView index,
      Map<Long, StoredReceipt> receipts,
      String dimension) {
    this(store, index, receipts, dimension);
  }

  /// Read the receipt's plan through the same namespace that supplied the checked history.
  public OwnershipHistory(
      ReceiptStore store, IndexView index, Map<Long, StoredReceipt> receipts, String dimension) {
    this.store = store;
    this.index = index;
    this.receipts = receipts;
    this.dimension = dimension;
  }

  /// A merge either established the share's content or carried a preceding share forward.
  sealed interface MergeEvidence permits Expected, Carried {}

  /// The content established for a share at its write or adoption.
  public sealed interface Expected extends MergeEvidence permits Written, Confirmed {
    /// The receipt that established the content. It may precede the live record's since.
    StoredReceipt source();

    /// The unmasked content, which is also the evidence recorded if drift is accepted.
    Content content();
  }

  /// A write and its equality come from the same fingerprinted request.
  public record Written(StoredReceipt source, Content content, Equality equality)
      implements Expected {}

  /// Adoption establishes content without writing it. The mask lookup stops at this receipt.
  public record Confirmed(StoredReceipt source, Content content) implements Expected {}

  /// A release carried forward its predecessor's share without replacing its content.
  private record Carried(IndexRecord prior) implements MergeEvidence {}

  /// Keep the live receipts' refusal order even when their evidence comes from earlier receipts.
  public Outcome<Map<IndexRecord, Expected>> expected(List<IndexRecord> covered)
      throws EngineIoException {
    covered.forEach(record -> traceCandidates(record, 0));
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

  /// Names records this history will be asked about, before its first judgment. A request is read
  /// once and keeps the cells named by then, so a caller that judges a few records at a time names
  /// them all first.
  public void covering(List<IndexRecord> records) {
    records.forEach(record -> traceCandidates(record, 0));
  }

  /// The content established for each record whose receipts and plan account for it. A record they
  /// refuse has no entry, so one that cannot be judged does not stop the others.
  public Map<IndexRecord, Expected> established(List<IndexRecord> covered)
      throws EngineIoException {
    covered.forEach(record -> traceCandidates(record, 0));
    var established = new LinkedHashMap<IndexRecord, Expected>();
    for (IndexRecord record : covered) {
      if (resolve(record) instanceof Outcome.Done<Expected>(var content)) {
        established.put(record, content);
      }
    }
    return established;
  }

  /// Finds cells whose live shares still belong to the build being checked. A direct record needs
  /// no history. Refused evidence leaves a candidate available for ordinary comparison.
  public Set<Position> retainedFrom(List<IndexRecord> covered, long receipt)
      throws EngineIoException {
    List<IndexRecord> candidates =
        covered.stream()
            .filter(record -> traceCandidates(record, receipt).since() == receipt)
            .toList();
    var retained = new LinkedHashSet<Position>();
    for (IndexRecord record : candidates) {
      if (carriedFrom(record, receipt)) {
        retained.add(record.position());
      }
    }
    return retained;
  }

  /// The build's receipt is already checked. Every newer span must carry its predecessor.
  private boolean carriedFrom(IndexRecord record, long receipt) throws EngineIoException {
    IndexRecord current = record;
    while (current.since() > receipt) {
      if (!(merge(current) instanceof Outcome.Done<MergeEvidence>(Carried(var prior)))) {
        return false;
      }
      current = prior;
    }
    return current.since() == receipt;
  }

  /// Collect candidate cells before reading any receipts, so the writes and plan match for a
  /// receipt can be shared across cells. Stop at the receipt being checked, or trace all the way
  /// back for content judgment.
  private IndexRecord traceCandidates(IndexRecord record, long stopAt) {
    IndexRecord current = record;
    while (current.since() > stopAt) {
      wanted.computeIfAbsent(current.since(), _ -> new LinkedHashSet<>()).add(current.position());
      Optional<IndexRecord> prior = predecessor(current);
      if (prior.isEmpty()) {
        break;
      }
      predecessors.put(current, prior.get());
      current = prior.get();
    }
    return current;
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
  Outcome<Expected> resolve(IndexRecord record) throws EngineIoException {
    IndexRecord current = record;
    while (true) {
      switch (merge(current)) {
        case Outcome.Refused<MergeEvidence> refused -> {
          return refused.refusedAs();
        }
        case Outcome.Done<MergeEvidence>(Expected content) -> {
          return new Outcome.Done<>(content);
        }
        case Outcome.Done<MergeEvidence>(Carried(var prior)) -> current = prior;
      }
    }
  }

  /// What the receipt that a record dates from did to the record's share. An adjoining span makes
  /// the plan necessary to distinguish a release from a replacement.
  Outcome<MergeEvidence> merge(IndexRecord current) throws EngineIoException {
    StoredReceipt since = receipt(receipts, current.since());
    Writes request = request(since);
    if (!dimension.equals(request.dimension())) {
      return wrongPlan(since);
    }

    Cell cell = request.cells().get(current.position());
    Written written = cell == null ? null : new Written(since, cell.write(), request.equality());
    IndexRecord prior = predecessors.get(current);
    if (written != null && prior == null) {
      return new Outcome.Done<>(written);
    }

    Outcome<AppliedPlan> read = plan(since);
    return switch (read) {
      case Outcome.Refused<AppliedPlan> refused -> refused.refusedAs();
      case Outcome.Done<AppliedPlan>(var plan) ->
          plannedMerge(since, current, prior, written, plan);
    };
  }

  /// A direct write proves content without a plan. Excusing a gain also requires the exact compiled
  /// model and primary owner of the matched stage.
  boolean writtenBy(IndexRecord record, StoredReceipt source, String model)
      throws EngineIoException {
    if (!(source.status() instanceof StoredReceipt.Status.Done)
        || !(plan(source) instanceof Outcome.Done<AppliedPlan>(var applied))
        || !applied.model().equals(model)) return false;
    var cell = applied.cells().get(record.position());
    if (cell == null || cell.confirmed().isPresent() || cell.owner().isEmpty()) return false;
    var owner = cell.owner().orElseThrow();
    return ownsRole(owner, record, index.manifest())
        && Integer.valueOf(record.element())
            .equals(index.manifest().elements().get(owner.element()));
  }

  /// Share the archived stage between content and later-apply judgments.
  private Outcome<AppliedPlan> plan(StoredReceipt since) throws EngineIoException {
    var read = plans.get(since.number());
    if (read == null) {
      read = readPlan(since);
      plans.put(since.number(), read);
    }
    return read;
  }

  /// A release cannot carry a share that the same stage replaced, even if both spans meet and their
  /// owners resemble a co-owner release.
  private Outcome<MergeEvidence> plannedMerge(
      StoredReceipt since,
      IndexRecord current,
      @Nullable IndexRecord prior,
      @Nullable Written written,
      AppliedPlan plan) {
    PlannedCell cell = plan.cells().get(current.position());
    if ((written != null) != (cell != null && cell.confirmed().isEmpty())) {
      return wrongPlan(since);
    }
    if (cell != null && cell.replaces(current, index.manifest())) {
      return replacement(since, current, cell, written);
    }
    if (prior == null || !matchesRelease(plan, prior, current)) {
      return wrongPlan(since);
    }
    return new Outcome.Done<>(new Carried(prior));
  }

  /// What the cell held when the receipt wrote it. Only for a write that [#merge] has given.
  Content found(StoredReceipt source, Position at) {
    Writes request = Objects.requireNonNull(writes.get(source.number()));
    return Objects.requireNonNull(request.cells().get(at)).expect();
  }

  /// The masks of a receipt's request.
  Equality equality(StoredReceipt receipt) throws EngineIoException {
    wanted.computeIfAbsent(receipt.number(), _ -> new LinkedHashSet<>());
    return request(receipt).equality();
  }

  /// Request content is evidence only for ownership records in the request's dimension.
  private record Writes(String dimension, Map<Position, Cell> cells, Equality equality) {}

  /// The request of a receipt, read at the first need of it.
  private Writes request(StoredReceipt receipt) throws EngineIoException {
    Writes request = writes.get(receipt.number());
    if (request == null) {
      request = readWrites(receipt);
      writes.put(receipt.number(), request);
    }
    return request;
  }

  /// Scan the fingerprinted request while keeping only writes at positions this judgment needs.
  private Writes readWrites(StoredReceipt since) throws EngineIoException {
    Set<Position> positions = Objects.requireNonNull(wanted.get(since.number()));
    var cells = new LinkedHashMap<Position, Cell>();
    var palette = new LinkedHashMap<Content, Content>();
    ReceiptStore.Walked request =
        store.walk(
            since,
            cell -> {
              if (positions.contains(cell.at())) {
                cells.putIfAbsent(cell.at(), shared(cell, palette));
              }
            });
    return new Writes(request.dimension(), cells, new Equality(request.masks()));
  }

  /// Share repeated contents, including payloads, within a receipt. The palette can go away after
  /// the walk.
  private static Cell shared(Cell cell, Map<Content, Content> palette) {
    var expect = palette.computeIfAbsent(cell.expect(), content -> content);
    var write = palette.computeIfAbsent(cell.write(), content -> content);
    return new Cell(cell.at(), expect, write, cell.runningWaterOf());
  }

  /// The releases and cells of the request that contributed to this receipt's merge.
  private record AppliedPlan(
      String model, Set<Integer> released, long through, Map<Position, PlannedCell> cells) {}

  /// Preserve the plan reader's finding when a receipt needs plan evidence. Only then rescan the
  /// fingerprinted request, since direct writes can supply content without a plan directory.
  private Outcome<AppliedPlan> readPlan(StoredReceipt since) throws EngineIoException {
    return project(since, store.readPlan(since, dimension));
  }

  /// Select only the stage that this receipt applied.
  private Outcome<AppliedPlan> project(StoredReceipt since, Reading<PlanReading.Accepted> reading)
      throws EngineIoException {
    return switch (reading) {
      case Reading.Refused(var refused) ->
          new Outcome.Refused<>(List.of(store.unreadablePlan(since.planId(), refused.cause())));
      case Reading.Accepted(var whole) -> appliedRequest(since, whole);
    };
  }

  /// The archived plan reader used to prove the ownership that a rollback will restore.
  @FunctionalInterface
  interface Archive {
    /// Reads one archived plan by id, including every stage.
    Reading<PlanReading.Accepted> read(String id) throws EngineIoException;
  }

  /// Resolve the batch of candidate records under the index's running-water roles, even for direct
  /// writes. Each plan is read once, including when several stages carry earlier shares forward.
  Set<Position> restoredAir(List<IndexRecord> records, Archive archive) throws EngineIoException {
    covering(records);
    var grouped = new LinkedHashMap<String, List<StoredReceipt>>();
    for (long number : wanted.keySet()) {
      StoredReceipt source = receipt(receipts, number);
      grouped.computeIfAbsent(source.planId(), _ -> new ArrayList<>()).add(source);
    }
    for (var group : grouped.entrySet()) {
      projectStages(archive.read(group.getKey()), group.getValue());
    }

    var positions = new LinkedHashSet<Position>();
    for (var record : records) {
      if (resolve(record) instanceof Outcome.Done<Expected>(var evidence)
          && restoredAir(record, evidence)) {
        positions.add(record.position());
      }
    }
    return positions;
  }

  /// Retain only the requested cells of the matched stages, so no full plan survives this call.
  private void projectStages(Reading<PlanReading.Accepted> reading, List<StoredReceipt> sources)
      throws EngineIoException {
    for (StoredReceipt source : sources) {
      plans.put(source.number(), project(source, reading));
    }
  }

  /// Only an adoption can record a running level as evidence of air. An actual water write keeps
  /// its own state. A direct write also needs a matching owner in the archived stage.
  private boolean restoredAir(IndexRecord record, Expected evidence) {
    if (!(plans.get(evidence.source().number()) instanceof Outcome.Done<AppliedPlan>(var stage))) {
      return false;
    }
    PlannedCell cell = stage.cells().get(record.position());
    if (cell == null || cell.owner().isEmpty()) return false;
    PlanCell.Owner owner = cell.owner().orElseThrow();
    IndexManifest manifest = index.manifest();
    if (!owner.role().runningWater()
        || !ownsRole(owner, record, manifest)
        || !Integer.valueOf(record.element()).equals(manifest.elements().get(owner.element()))) {
      return false;
    }
    Content content =
        evidence instanceof Confirmed
            ? ContentEquality.adopted(evidence.content(), owner.air())
            : evidence.content();
    return WriteCell.AIR.equals(content);
  }

  /// A later stage's writes and a first stage's releases belong only to their respective receipts.
  private Outcome<AppliedPlan> appliedRequest(StoredReceipt since, PlanReading.Accepted whole)
      throws EngineIoException {
    Optional<ReceiptPlan> applied = ReceiptPlan.match(store, since, whole);
    if (applied.isEmpty()) {
      return wrongPlan(since);
    }
    PlanReading.Request request = applied.get().request();
    Set<Position> positions = Objects.requireNonNull(wanted.get(since.number()));
    var cells = new LinkedHashMap<Position, PlannedCell>();
    for (List<Cell> unit : request.cells().units()) {
      for (Cell cell : unit) {
        if (positions.contains(cell.at())) {
          cells.put(cell.at(), plannedCell(request.cells(), cell.at(), null));
        }
      }
    }
    for (PlanReading.Confirm confirm : request.cells().confirms()) {
      if (positions.contains(confirm.at())) {
        cells.put(confirm.at(), plannedCell(request.cells(), confirm.at(), confirm.from()));
      }
    }
    return new Outcome.Done<>(
        new AppliedPlan(
            whole.origin().model(),
            index.elementIds(request.releases().names()),
            request.releases().through(),
            cells));
  }

  /// Project ownership onto touched cells, including writes without an owner.
  private static PlannedCell plannedCell(
      PlanReading.Cells cells, Position at, @Nullable Content confirmed) {
    return new PlannedCell(
        Optional.ofNullable(cells.owners().get(at)),
        cells.coOwners().getOrDefault(at, List.of()),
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
  private Outcome<MergeEvidence> replacement(
      StoredReceipt since, IndexRecord record, PlannedCell cell, @Nullable Written written) {
    PlanCell.Owner owner = cell.owner().orElse(null);
    IndexManifest manifest = index.manifest();
    if (owner == null
        || !ownsRole(owner, record, manifest)
        || !Integer.valueOf(record.element()).equals(manifest.elements().get(owner.element()))
        || cell.coOwners().size() != record.coOwners().size()
        || !index.elementIds(cell.coOwners()).containsAll(record.coOwners())) {
      return wrongPlan(since);
    }
    if (written != null) {
      return new Outcome.Done<>(written);
    }
    return new Outcome.Done<>(new Confirmed(since, cell.confirmed().orElseThrow()));
  }

  private static boolean ownsRole(
      PlanCell.Owner owner, IndexRecord record, IndexManifest manifest) {
    IndexManifest.Role role = manifest.roles().get(owner.role().name());
    return role != null && role.id() == record.role();
  }

  /// A carried share keeps its primary owner and loses exactly the co-owners the stage releases.
  private boolean matchesRelease(AppliedPlan plan, IndexRecord prior, IndexRecord current) {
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

  /// The index reader checked that every ownership span names a stored apply receipt.
  public static StoredReceipt receipt(Map<Long, StoredReceipt> byNumber, long number) {
    StoredReceipt receipt = byNumber.get(number);
    if (receipt == null) {
      throw new EngineFault(
          "index-records-name-stored-receipts", "receipt " + number + " is not in the store");
    }
    return receipt;
  }

  /// A checked receipt and its plan must account for the ownership evidence at the cell.
  private <T> Outcome<T> wrongPlan(StoredReceipt since) {
    var place = new Place.WholeFile(store.directory() + "/" + since.id());
    return new Outcome.Refused<>(
        List.of(new Finding.Named(Code.INDEX_DRIFT, Cause.WRONG_PLAN, place, since.id())));
  }
}

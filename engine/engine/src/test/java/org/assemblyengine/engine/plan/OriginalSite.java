package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Builds checked plans and records their outcomes in a disposable site. The fixture supplies the
/// transaction result independently of the original-state query.
final class OriginalSite {
  static final String DIMENSION = "minecraft:overworld";
  private static final String DIGEST = Fingerprint.of(new byte[0]).text();
  private static final long EXPIRY = 1728600;
  private final Path site;
  private final ReceiptStore store;
  private final List<StoredReceipt> receipts = new ArrayList<>();
  private IndexView index =
      new IndexView(
          false, org.assemblyengine.engine.index.IndexManifest.empty(), new TreeMap<>(), List.of());

  OriginalSite(Path site) {
    this.site = site;
    this.store = new ReceiptStore(site);
  }

  /// The plan contains an actual write, confirmation or release, in the given stages.
  PlanReading.Accepted plan(
      String dimension,
      List<WriteCell> writes,
      List<ConfirmCell> confirms,
      List<String> releases,
      int stageSize)
      throws IOException {
    var elements = new LinkedHashMap<String, Site.Element>();
    var cells = new ArrayList<PlanCell>(writes);
    cells.addAll(confirms);
    for (var cell : cells) {
      cell.owned()
          .ifPresent(owner ->
              elements.put(
                  owner.element(),
                  PlanData.element(owner.element(), "minecraft:stone", cell.at(), cell.at())));
      if (cell instanceof WriteCell write) {
        for (var name : write.coOwners()) {
          elements.put(name, PlanData.element(name, "minecraft:stone", cell.at(), cell.at()));
        }
      }
    }
    var bound =
        new Site(
            dimension,
            PlanData.BOUNDS,
            List.copyOf(elements.values()),
            List.of(),
            List.of(),
            List.of(new Site.ModelFile("site.ae", DIGEST)));
    var source = new PlanFiles.Source(bound, List.of(), DIGEST, registry().toBytes());
    var planned =
        new CellPlanner.Planned(
            writes, confirms, List.of(), List.of(), Collections.emptySortedMap(), List.of());
    var units = writes.stream().map(List::of).toList();
    var stages =
        stageSize == 0
            ? Optional.<Staging>empty()
            : Optional.of(
                ((org.assemblyengine.engine.core.Outcome.Done<Staging>)
                        Staging.split(stageSize, units))
                    .value());
    var planning =
        new PlanFiles.Planning(
            units,
            stages,
            planned,
            new Releases(releases, releases.isEmpty() ? 0 : receipts.size()),
            OptionalInt.empty());
    var built = CompiledPlan.of(source, planning, DIGEST).files();
    var directory = site.resolve(PlanPaths.directory(built.planId()));
    for (var entry : built.files().entrySet()) {
      var path = directory.resolve(entry.getKey());
      Files.createDirectories(path.getParent());
      Files.write(path, entry.getValue());
    }
    return ((Reading.Accepted<PlanReading.Accepted>) PlanReader.read(site, built.planId())).value();
  }

  /// Add the masked blocks of the fixture to the ordinary planning registry.
  private static Registry registry() {
    var base = PlanData.registry();
    var blocks = new LinkedHashMap<>(base.blocks());
    blocks.put(
        "minecraft:oak_log",
        RegistryFixtures.family(
            new Registry.States(Map.of("axis", List.of("x", "y", "z")), Map.of("axis", "y"))));
    blocks.put(
        "minecraft:oak_stairs",
        RegistryFixtures.family(
            new Registry.States(
                Map.of(
                    "shape",
                    List.of("straight", "outer_left"),
                    "half",
                    List.of("bottom", "top"),
                    "facing",
                    List.of("north", "south"),
                    "waterlogged",
                    List.of("false", "true")),
                Map.of(
                    "shape",
                    "straight",
                    "half",
                    "bottom",
                    "facing",
                    "north",
                    "waterlogged",
                    "false"))));
    return new Registry(base.game(), base.mods(), blocks);
  }

  /// Records and merges the selected stage or the entire unstaged plan.
  StoredReceipt apply(PlanReading.Request request, Map<String, Mask> masks, long written)
      throws IOException {
    var prepared = prepare(request, masks);
    var done =
        prepared.indexOnly()
            ? store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()))
            : finish(prepared, written);
    return merge(done, IndexChange.merge(index, done, request));
  }

  /// Uses the same coverage fields as a normal apply, including index-only releases.
  StoredReceipt prepare(PlanReading.Request request, Map<String, Mask> masks) throws IOException {
    var confirms = ReceiptPlan.confirmChunks(request);
    var releases = ReceiptPlan.releaseChunks(index, request.releases());
    var review = new ReceiptStore.Review(Optional.empty());
    if (request.cells().units().isEmpty()) {
      return store.prepareIndexOnly(
          new ReceiptStore.IndexOnlyInputs(
              request.planId(), "sandbox", request.dimension(), confirms, releases),
          review);
    }
    var inputs =
        new ReceiptStore.ApplyInputs(
            request.planId(), "sandbox", confirms, releases, List.of(), Optional.empty());
    ReceiptStore.RequestBuilder build =
        id ->
            new TransactionRequest(
                request.planId() + ":" + id,
                request.dimension(),
                EXPIRY,
                masks,
                request.cells().units());
    return request.stageNumber().isPresent()
        ? store.prepareStage(inputs, request.stageNumber().getAsInt(), review, build)
        : store.prepare(inputs, build);
  }

  /// Record the complete result with the request fingerprint and a distinct finish tick.
  StoredReceipt finish(StoredReceipt receipt, long written) throws IOException {
    var state =
        new TransactionState(
            receipt.sentRequest().key(),
            new TransactionState.Request.Recorded(receipt.requestFingerprint()),
            receipt.request().cellCount(),
            written,
            new Progress.Done(receipt.number()));
    return store.complete(receipt, new StoredReceipt.Status.Done(state));
  }

  /// Merge against the current index without rereading the earlier history for each fixture step.
  StoredReceipt merge(StoredReceipt receipt, IndexChange change) throws IOException {
    receipts.add(receipt);
    try (var lock = IndexFiles.lock(site)) {
      var merged = IndexFiles.commit(lock, site, store, receipts, change);
      receipts.clear();
      receipts.addAll(merged);
    }
    var chunks = new TreeMap<>(index.chunks());
    change
        .chunks()
        .forEach((path, records) -> {
          if (records.isEmpty()) chunks.remove(path);
          else chunks.put(path, records);
        });
    index = new IndexView(true, change.manifest(), chunks, index.acceptances());
    return receipts.getLast();
  }

  /// Reverse a named apply using the checked request's inverse units and the actual unmerge.
  void undo(int number, List<org.assemblyengine.engine.command.RollbackOutcome.LeftCell> left)
      throws IOException {
    var applied = receipts.get(number - 1);
    var extras = new ReceiptStore.RollbackExtras(left, new ReceiptStore.Review(Optional.empty()));
    var prepared =
        left.size() == applied.request().cellCount()
            ? store.prepareUnsentRollback(applied, "sandbox", extras)
            : store.prepareRollback(applied, "sandbox", EXPIRY, Map.of(), extras);
    var done =
        prepared.indexOnly()
            ? store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()))
            : finish(prepared, prepared.request().cellCount());
    var rolled = store.markRolledBack(applied, done);
    receipts.set(number - 1, rolled);
    var plan =
        ((Reading.Accepted<PlanReading.Accepted>) PlanReader.read(site, applied.planId())).value();
    var request = plan.request(((StoredReceipt.Kind.Apply) applied.kind()).stage()).orElseThrow();
    merge(done, IndexChange.unmerge(index, applied, done, IndexChange.chunks(request, applied)));
  }

  /// A failed attempt either restored its only write or left it in the skipped list.
  void fail(PlanReading.Request request, List<org.assemblyengine.sync.protocol.Position> skipped)
      throws IOException {
    var prepared = prepare(request, Map.of());
    var failure =
        new org.assemblyengine.sync.protocol.Failure(
            org.assemblyengine.sync.protocol.FailureCode.STOPPED, "stopped", List.of(), 0);
    var result =
        new TransactionState(
            prepared.sentRequest().key(),
            new TransactionState.Request.Recorded(prepared.requestFingerprint()),
            prepared.request().cellCount(),
            1,
            new Progress.Failed(failure, prepared.number(), skipped));
    receipts.add(store.complete(prepared, new StoredReceipt.Status.Failed(result)));
  }

  /// Retire the original owner through the acceptance log without introducing another write.
  void accept(Position at, Content expected, Content found) throws IOException {
    var chunk = Chunk.of(DIMENSION, org.assemblyengine.world.Coordinates.toSync(at));
    var record =
        index.records(chunk).stream()
            .filter(IndexRecord::isLive)
            .filter(
                share -> share.position().equals(org.assemblyengine.world.Coordinates.toSync(at)))
            .findFirst()
            .orElseThrow();
    var retired = new TreeMap<String, List<IndexRecord>>();
    retired.put(chunk.path(), List.of(record));
    var change = IndexChange.accept(index, retired);
    var entry =
        new IndexAcceptance.Accepted(
            record.position(),
            List.of(),
            "grade",
            expected,
            found,
            PlanCell.Role.BASE.name(),
            receipts.get(Math.toIntExact(record.since()) - 1).id());
    var acceptance =
        new IndexAcceptance(
            Fingerprint.of(change.manifest().bytes()).text(),
            DIMENSION,
            index.manifest().receipt(),
            List.of(entry),
            DIGEST,
            receipts.size() + 1L);
    try (var lock = IndexFiles.lock(site)) {
      IndexFiles.accept(lock, site, store, receipts, change, IndexAcceptance.path(1), acceptance);
    }
    index = ((Reading.Accepted<IndexView>) IndexReader.whole(site, receipts)).value();
  }
}

package org.assemblyengine.engine.index;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.ownership.OwnershipHistory;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Shared plans for index tests, and sites whose receipts the ownership index has merged: a plan
/// made from a receipt's request, and the merge `ae apply` makes once the receipt is done.
public final class IndexSites {
  private static final String OVERWORLD = "minecraft:overworld";

  private IndexSites() {}

  /// Install the first checked apply and its live chunk from the shared history fixtures.
  public static void installSharedApply(Path root) throws IOException {
    var fixtures = Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims");
    var heads = Files.readAllLines(fixtures.resolve("heads.jsonl"));
    var claims = Files.readAllLines(fixtures.resolve("first.jsonl"));
    var store = root.resolve(".ae-world");
    var receipt = Files.createDirectories(store.resolve("history/entries/r-000000000001"));
    Files.writeString(receipt.resolve("request.json"), heads.getFirst());
    Files.writeString(receipt.resolve("receipt.json"), heads.get(1));
    Files.writeString(receipt.resolve("claims.json"), claims.get(1));
    var index = store.resolve("ownership");
    Files.createDirectories(index.resolve("heads"));
    Files.writeString(index.resolve("heads/r-000000000001.json"), heads.get(2));
    Files.writeString(index.resolve("manifest.json"), heads.get(3));
    var at = new Position(1, 1, 1);
    var chunk = Chunk.of(OVERWORLD, at);
    Files.createDirectories(index.resolve(chunk.path()).getParent());
    Files.writeString(index.resolve(chunk.claimsPath()), claims.get(2));
    Files.write(
        index.resolve(chunk.path()), ChunkFile.write(List.of(IndexRecord.live(at, 1, 1, 1))));
  }

  static PlanReading.Accepted planOf(
      String planId,
      List<List<Cell>> units,
      List<PlanReading.Confirm> confirms,
      Set<String> elements,
      Map<String, PlanCell.Role> roles,
      Map<Position, PlanCell.Owner> owners) {
    return planOf(planId, units, confirms, elements, roles, owners, Map.of());
  }

  static PlanReading.Accepted planOf(
      String planId,
      List<List<Cell>> units,
      List<PlanReading.Confirm> confirms,
      Set<String> elements,
      Map<String, PlanCell.Role> roles,
      Map<Position, PlanCell.Owner> owners,
      Map<Position, List<String>> coOwners) {
    return new PlanReading.Accepted(
        planId,
        OVERWORLD,
        new PlanReading.Origin("sha256:" + "0".repeat(64), "sha256:" + "0".repeat(64)),
        false,
        new PlanReading.Cells(units, confirms, List.of(), new LinkedHashMap<>(owners), coOwners),
        new PlanReading.Declared(new TreeSet<>(elements), new TreeMap<>(roles)),
        new PlanReading.Supports(List.of(), List.of()),
        Optional.empty(),
        new PlanReading.Releases(List.of(), 0),
        Set.of(),
        new PlanReading.PlanMetadata(new TreeMap<>(), List.of(), List.of()));
  }

  static Map<String, PlanCell.Role> base() {
    return Map.of(PlanCell.Role.BASE.name(), PlanCell.Role.BASE);
  }

  static PlanCell.Owner owner(String element) {
    return new PlanCell.Owner(element, PlanCell.Role.BASE);
  }

  static Map<String, PlanCell.Role> withScoped(String... scoped) {
    var roles = new TreeMap<>(base());
    for (String name : scoped) {
      roles.put(name, scoped(name));
    }
    return roles;
  }

  /// The scoped role of class `surface` with the name.
  static PlanCell.Role scoped(String name) {
    return new PlanCell.Role(name, "surface", true);
  }

  /// A plan whose write cells are the request's cells, each owned by the element under `core:base`,
  /// the kernel's role of class `body` that is not scoped.
  public static PlanReading.Accepted plan(
      String planId, TransactionRequest request, String element) {
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        owners.put(cell.at(), owner(element));
      }
    }
    return plan(planId, request, owners);
  }

  /// A plan like [#plan(String, TransactionRequest, String)] that also adopts the cells `adopted`,
  /// which hold stone, owning each under `core:base`.
  public static PlanReading.Accepted adopting(
      String planId, TransactionRequest request, String element, List<Position> adopted) {
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        owners.put(cell.at(), owner(element));
      }
    }

    var stone = new Content.Plain("minecraft:stone", Map.of());
    var confirms = new ArrayList<PlanReading.Confirm>();
    for (Position at : adopted) {
      owners.put(at, owner(element));
      confirms.add(new PlanReading.Confirm(at, stone, element));
    }
    return plan(planId, request, confirms, owners);
  }

  /// A plan whose write cells are the request's cells and that owns none of them, so its merge only
  /// retires the records of those cells.
  public static PlanReading.Accepted unowned(String planId, TransactionRequest request) {
    return plan(planId, request, Map.of());
  }

  /// A plan whose write cells are the request's cells, each owned by the element under the scoped
  /// role `role` of class `surface`, so each is a scoped claim.
  public static PlanReading.Accepted claiming(
      String planId, TransactionRequest request, String element, String role) {
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        owners.put(cell.at(), new PlanCell.Owner(element, scoped(role)));
      }
    }
    return new PlanReading.Accepted(
        planId,
        request.dimension(),
        new PlanReading.Origin("sha256:" + "0".repeat(64), "sha256:" + "0".repeat(64)),
        false,
        new PlanReading.Cells(request.units(), List.of(), List.of(), owners, Map.of()),
        new PlanReading.Declared(
            new TreeSet<>(List.of(element)), new TreeMap<>(Map.of(role, scoped(role)))),
        new PlanReading.Supports(List.of(), List.of()),
        Optional.empty(),
        new PlanReading.Releases(List.of(), 0),
        Set.of(),
        new PlanReading.PlanMetadata(new TreeMap<>(), List.of(), List.of()));
  }

  /// The plan that also releases the elements: the same plan with `releases` in its manifest.
  public static PlanReading.Accepted releasing(PlanReading.Accepted plan, List<String> releases) {
    return releasing(plan, releases, 0);
  }

  /// The same, released through the receipt number given.
  public static PlanReading.Accepted releasing(
      PlanReading.Accepted plan, List<String> releases, long through) {
    return new PlanReading.Accepted(
        plan.planId(),
        plan.dimension(),
        plan.origin(),
        plan.blocking(),
        plan.cells(),
        plan.declared(),
        plan.supports(),
        plan.staging(),
        new PlanReading.Releases(releases, through),
        plan.floating(),
        plan.metadata());
  }

  private static PlanReading.Accepted plan(
      String planId, TransactionRequest request, Map<Position, PlanCell.Owner> owners) {
    return plan(planId, request, List.of(), owners);
  }

  // The plan's site has the elements that own its cells and no other.
  private static PlanReading.Accepted plan(
      String planId,
      TransactionRequest request,
      List<PlanReading.Confirm> confirms,
      Map<Position, PlanCell.Owner> owners) {
    var elements = new TreeSet<String>();
    owners.values().forEach(owner -> elements.add(owner.element()));
    return new PlanReading.Accepted(
        planId,
        request.dimension(),
        new PlanReading.Origin("sha256:" + "0".repeat(64), "sha256:" + "0".repeat(64)),
        false,
        new PlanReading.Cells(request.units(), confirms, List.of(), owners, Map.of()),
        new PlanReading.Declared(elements, new TreeMap<>(base())),
        new PlanReading.Supports(List.of(), List.of()),
        Optional.empty(),
        new PlanReading.Releases(List.of(), 0),
        Set.of(),
        new PlanReading.PlanMetadata(new TreeMap<>(), List.of(), List.of()));
  }

  /// A block that an apply writes, named by plain values, so that a test of another module can say
  /// it without the types of the sync protocol.
  ///
  /// @param payload the block's payload in base64, or empty for a block that has none
  public record Block(
      int x, int y, int z, String block, Map<String, String> properties, Optional<String> payload) {
    private Position at() {
      return new Position(x, y, z);
    }

    private Content content() {
      return payload.isPresent()
          ? new Content.WithPayload(block, properties, payload.orElseThrow())
          : new Content.Plain(block, properties);
    }
  }

  /// What one element writes in an applied plan.
  ///
  /// @param claim the scoped role the element holds its cells under, or empty for `core:base`
  public record Share(String element, Optional<String> claim, List<Block> writes) {}

  /// How far an apply of a plan got, from its receipt to the ownership index.
  public enum Merge {
    MERGED,
    UNMERGED,
    /// The merge stopped with its change committed and not made, as [#leavePendingMerge] leaves it.
    PENDING,
    /// The apply did not end, so its receipt is prepared and has no result.
    NOT_ENDED
  }

  /// What an applied plan's request does beside the writes of its elements.
  ///
  /// @param found what each written cell held before, for those that did not hold air
  /// @param unowned the blocks the request writes that no element owns
  /// @param released the elements the plan releases, whose records are all in chunks that the
  ///   request writes
  public record Ground(List<Block> found, List<Block> unowned, List<String> released) {
    /// Writes of elements alone, over air.
    public static final Ground AIR = new Ground(List.of(), List.of(), List.of());
  }

  /// Records an applied plan in the site: a receipt of one request that writes the cells of the
  /// shares over air, under the masks of `masked`, `done` and merged into the ownership index as
  /// far as `merge` says.
  ///
  /// @param masked the properties that the request's mask of each block ignores
  public static void applied(
      Path site,
      String planId,
      String dimension,
      Map<String, List<String>> masked,
      List<Share> shares,
      Merge merge)
      throws IOException {
    applied(site, planId, dimension, masked, shares, Ground.AIR, merge);
  }

  /// The same, over the ground given.
  public static void applied(
      Path site,
      String planId,
      String dimension,
      Map<String, List<String>> masked,
      List<Share> shares,
      Ground ground,
      Merge merge)
      throws IOException {
    var found = new LinkedHashMap<Position, Content>();
    ground.found().forEach(block -> found.put(block.at(), block.content()));
    var air = new Content.Plain("minecraft:air", Map.of());
    var cells = new ArrayList<Cell>();
    var owners = new LinkedHashMap<Position, PlanCell.Owner>();
    var roles = new TreeMap<>(base());
    for (Share share : shares) {
      PlanCell.Role role = share.claim().map(IndexSites::scoped).orElse(PlanCell.Role.BASE);
      roles.put(role.name(), role);
      for (Block block : share.writes()) {
        cells.add(new Cell(block.at(), found.getOrDefault(block.at(), air), block.content()));
        owners.put(block.at(), new PlanCell.Owner(share.element(), role));
      }
    }
    for (Block block : ground.unowned()) {
      cells.add(new Cell(block.at(), found.getOrDefault(block.at(), air), block.content()));
    }

    var masks = new LinkedHashMap<String, Mask>();
    masked.forEach(
        (block, properties) -> masks.put(block, new Mask(properties, List.of(), List.of())));
    ReceiptStore.RequestBuilder request =
        id ->
            new TransactionRequest(
                planId + ":" + id, dimension, 1728600, masks, List.of(List.copyOf(cells)));
    if (merge == Merge.NOT_ENDED) {
      prepared(new ReceiptStore(site), planId, List.of(), List.of(), request);
      return;
    }
    List<StoredReceipt.ConfirmChunk> releaseChunks =
        ground.released().isEmpty() ? List.of() : chunks(cells);
    StoredReceipt receipt = done(site, planId, List.of(), releaseChunks, request);
    PlanReading.Accepted plan =
        releasing(
            declaring(planId, dimension, cells, owners, roles),
            ground.released(),
            receipt.number() - 1);
    if (merge == Merge.MERGED) {
      merge(site, receipt, plan);
    } else if (merge == Merge.PENDING) {
      leavePendingMerge(site, receipt, plan);
    }
  }

  private static List<StoredReceipt.ConfirmChunk> chunks(List<Cell> cells) {
    return cells.stream()
        .map(cell -> new StoredReceipt.ConfirmChunk(cell.at().x() >> 4, cell.at().z() >> 4))
        .distinct()
        .sorted(
            Comparator.comparingLong(StoredReceipt.ConfirmChunk::cx)
                .thenComparingLong(StoredReceipt.ConfirmChunk::cz))
        .toList();
  }

  private static PlanReading.Accepted declaring(
      String planId,
      String dimension,
      List<Cell> cells,
      Map<Position, PlanCell.Owner> owners,
      SortedMap<String, PlanCell.Role> roles) {
    var elements = new TreeSet<String>();
    owners.values().forEach(owner -> elements.add(owner.element()));
    return new PlanReading.Accepted(
        planId,
        dimension,
        new PlanReading.Origin("sha256:" + "0".repeat(64), "sha256:" + "0".repeat(64)),
        false,
        new PlanReading.Cells(List.of(List.copyOf(cells)), List.of(), List.of(), owners, Map.of()),
        new PlanReading.Declared(elements, roles),
        new PlanReading.Supports(List.of(), List.of()),
        Optional.empty(),
        new PlanReading.Releases(List.of(), 0),
        Set.of(),
        new PlanReading.PlanMetadata(new TreeMap<>(), List.of(), List.of()));
  }

  /// Each live record of a dimension of the site, by y, z and x, as its cell, its element, whether
  /// the element wrote or adopted the block, and the receipt the record dates from.
  public static List<String> records(Path site, String dimension) throws IOException {
    var store = new ReceiptStore(site);
    var receipts = ((Outcome.Done<List<StoredReceipt>>) store.checked()).value();
    var view =
        ((Reading.Accepted<IndexView>)
                IndexReader.partWithDimension(site, receipts, List.of(), dimension))
            .value();
    return records(store, receipts, view, dimension);
  }

  /// Read the world index and its evidence from the same namespace as the applied plans.
  public static List<String> records(WorldLayout layout, String dimension) throws IOException {
    var store = new ReceiptStore(layout);
    var receipts = ((Outcome.Done<List<StoredReceipt>>) store.checked()).value();
    var view =
        ((Reading.Accepted<IndexView>)
                IndexReader.partWithDimension(layout, receipts, List.of(), dimension))
            .value();
    return records(store, receipts, view, dimension);
  }

  private static List<String> records(
      ReceiptStore store, List<StoredReceipt> receipts, IndexView view, String dimension)
      throws IOException {
    var byNumber = new TreeMap<Long, StoredReceipt>();
    receipts.forEach(receipt -> byNumber.put(receipt.number(), receipt));
    var names = new LinkedHashMap<Integer, String>();
    view.manifest().elements().forEach((name, id) -> names.put(id, name));
    var live =
        view.chunks().values().stream()
            .flatMap(List::stream)
            .filter(IndexRecord::isLive)
            .sorted(
                Comparator.comparingLong((IndexRecord record) -> record.position().y())
                    .thenComparingLong(record -> record.position().z())
                    .thenComparingLong(record -> record.position().x()))
            .toList();
    var evidence = new OwnershipHistory(store, view, byNumber, dimension).established(live);
    return live.stream()
        .map(record ->
            "%d,%d,%d %s %s r-%012d"
                .formatted(
                    record.position().x(),
                    record.position().y(),
                    record.position().z(),
                    names.get(record.element()),
                    evidence.get(record) instanceof OwnershipHistory.Written
                        ? "written"
                        : "adopted",
                    record.since()))
        .toList();
  }

  /// Prepares an apply receipt of the plan with the request and completes it `done`, as a mod that
  /// accepted its body and wrote each of its cells answers it. The index does not merge it.
  public static StoredReceipt done(Path site, String planId, ReceiptStore.RequestBuilder request)
      throws IOException {
    return done(site, planId, List.of(), request);
  }

  /// The same, of a plan whose confirm cells are in the chunks `confirmChunks`, which the receipt
  /// keeps.
  public static StoredReceipt done(
      Path site,
      String planId,
      List<StoredReceipt.ConfirmChunk> confirmChunks,
      ReceiptStore.RequestBuilder request)
      throws IOException {
    return done(site, planId, confirmChunks, List.of(), request);
  }

  /// The same, of a plan whose releases retire records in the chunks `releaseChunks`, which the
  /// receipt keeps.
  public static StoredReceipt done(
      Path site,
      String planId,
      List<StoredReceipt.ConfirmChunk> confirmChunks,
      List<StoredReceipt.ConfirmChunk> releaseChunks,
      ReceiptStore.RequestBuilder request)
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared = prepared(store, planId, confirmChunks, releaseChunks, request);

    var recorded = new TransactionState.Request.Recorded(prepared.requestFingerprint());
    long cells = prepared.request().cellCount();
    var state =
        new TransactionState(
            prepared.sentRequest().key(), recorded, cells, cells, new Progress.Done(2));
    return store.complete(prepared, new StoredReceipt.Status.Done(state));
  }

  private static StoredReceipt prepared(
      ReceiptStore store,
      String planId,
      List<StoredReceipt.ConfirmChunk> confirmChunks,
      List<StoredReceipt.ConfirmChunk> releaseChunks,
      ReceiptStore.RequestBuilder request)
      throws IOException {
    return store.prepare(
        new ReceiptStore.ApplyInputs(
            planId, "sandbox", confirmChunks, releaseChunks, List.of(), Optional.empty()),
        request);
  }

  /// Selects the only request of a fixture plan built without a stage layout.
  static PlanReading.Request unstaged(PlanReading.Accepted plan) {
    return plan.request(OptionalInt.empty()).orElseThrow();
  }

  /// Merges a fixture plan that already describes the entire request.
  public static StoredReceipt merge(Path site, StoredReceipt applied, PlanReading.Accepted plan)
      throws IOException {
    return merge(site, applied, unstaged(plan));
  }

  /// Merges the selected request, as `ae apply` does once the store holds the receipt `done`, and
  /// returns the receipt with its `index`.
  public static StoredReceipt merge(Path site, StoredReceipt applied, PlanReading.Request request)
      throws IOException {
    var store = new ReceiptStore(site);
    var receipts = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      List<StoredReceipt> current = IndexFiles.completePending(lock, site, store, receipts);
      var view =
          ((Reading.Accepted<IndexView>)
                  IndexReader.part(site, current, IndexChange.chunks(request, applied)))
              .value();

      List<StoredReceipt> merged =
          IndexFiles.commit(lock, site, store, current, IndexChange.merge(view, applied, request));
      return merged.stream()
          .filter(receipt -> receipt.id().equals(applied.id()))
          .findFirst()
          .orElseThrow();
    }
  }

  /// Leaves the merge of the done apply receipt into an empty index as a stop after `pending.json`
  /// reached its place does: the files are staged under `.ae/index/staged/`, none is in the index,
  /// and the receipt has no `index`.
  public static void leavePendingMerge(Path site, StoredReceipt done, PlanReading.Accepted plan)
      throws IOException {
    IndexChange change =
        IndexChange.merge(
            new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
            done,
            unstaged(plan));
    var files = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    byte[] manifest = change.manifest().bytes();
    files.put(IndexManifest.NAME, stage(site, manifest));
    for (var chunk : change.chunks().entrySet()) {
      files.put(chunk.getKey(), stage(site, ChunkFile.write(chunk.getValue())));
    }

    var pending = new StringBuilder("{\"after\":\"" + Fingerprint.of(manifest).text() + "\",");
    pending.append("\"files\":{");
    String separator = "";
    for (var file : files.entrySet()) {
      pending.append(separator).append('"').append(file.getKey()).append("\":\"");
      pending.append(file.getValue()).append('"');
      separator = ",";
    }

    pending.append("},\"receipt\":\"").append(done.id()).append("\"}");
    Path file = site.resolve(IndexReader.PENDING);
    Files.createDirectories(file.getParent());
    Files.writeString(file, pending, StandardCharsets.UTF_8);
  }

  // Stages the bytes under `.ae/index/staged/` and returns their fingerprint.
  private static String stage(Path site, byte[] bytes) throws IOException {
    String print = Fingerprint.of(bytes).text();
    Path file = site.resolve(".ae/index/staged/" + print.substring("sha256:".length()));
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);

    return print;
  }

  /// Gives the receipt the index that the manifest alone makes, as a change with no chunk file
  /// does, so a test starts from tables that the merges it makes would not give. Returns the
  /// receipt with its `index`.
  public static StoredReceipt hold(Path site, StoredReceipt receipt, IndexManifest manifest)
      throws IOException {
    var store = new ReceiptStore(site);
    var receipts = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      List<StoredReceipt> current = IndexFiles.completePending(lock, site, store, receipts);
      var change = IndexChange.of(manifest.with(manifest.files(), receipt.id()), new TreeMap<>());
      return IndexFiles.commit(lock, site, store, current, change).stream()
          .filter(held -> held.id().equals(receipt.id()))
          .findFirst()
          .orElseThrow();
    }
  }

  /// The whole index of the site, which the reader must accept with the site's receipts.
  public static IndexView view(Path site) throws IOException {
    var receipts = ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(site).read()).value();
    return switch (IndexReader.whole(site, receipts)) {
      case Reading.Accepted<IndexView> accepted -> accepted.value();
      case Reading.Refused<IndexView> refused ->
          throw new AssertionError(
              refused.refusal().cause().text() + ": " + refused.refusal().reason());
    };
  }
}

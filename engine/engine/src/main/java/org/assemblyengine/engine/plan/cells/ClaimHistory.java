package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimFiles.Identity;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.receipt.ReceiptIdentity;
import org.assemblyengine.engine.receipt.ReceiptMetadata;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// Read the exact files vouched for by the checked index and receipt sequence. The planner holds
/// the world lock throughout. Keep dimensions separate until the entire comparison succeeds.
public final class ClaimHistory {
  private final OpenedWorld world;
  private final IndexView index;
  private final ReceiptStore store;
  private final @Nullable SharedRollback scan;
  private final Map<String, Role> roles = new TreeMap<>();
  private final Map<String, Map<Position, State>> states = new TreeMap<>();

  /// Only retain the requested plan's surviving applies, after checking the full chain.
  record Commit(StoredReceipt receipt, ClaimFiles.Receipt claims, Set<Position> writes) {}

  /// Proposals include failed and reversed applies. Only surviving commits advance a stage.
  record Verified(Map<Position, State> current, List<Commit> commits, List<Commit> proposals) {}

  /// The numerical role table supplies declarations even for hidden contributions.
  ClaimHistory(OpenedWorld world, IndexView index, @Nullable SharedRollback scan) {
    this.world = world;
    this.index = index;
    this.scan = scan;
    store = new ReceiptStore(world);
    roles.putAll(roles(index));
  }

  /// Use the permanent declarations for both receipt and acceptance evidence.
  static Map<String, Role> roles(IndexView index) {
    return roles(index.manifest());
  }

  /// Resolve the role table before the proposed manifest has a history fingerprint.
  static Map<String, Role> roles(IndexManifest manifest) {
    var roles = new TreeMap<String, Role>();
    manifest
        .roles()
        .forEach((name, role) ->
            roles.put(
                name, new Role(name, role.spatialClass(), role.scoped(), role.runningWater())));
    return roles;
  }

  /// World-wide component checks need every surviving state, including cells with no live span. The
  /// caller holds the world lock throughout the read and the decision that uses it.
  public static List<State> applied(
      OpenedWorld world, IndexView index, List<StoredReceipt> receipts) throws IOException {
    var history = new ClaimHistory(world, index, null);
    history.verify(receipts, "", world.assembly(), world.dimension(), Map.of());
    return history.states.values().stream().flatMap(cells -> cells.values().stream()).toList();
  }

  /// Each surviving state represents one position in one dimension. A clear owns no block, and
  /// several owners in the same assembly still count as one block.
  public static long ownedBlocks(
      OpenedWorld world, IndexView index, List<StoredReceipt> receipts, String assembly)
      throws IOException {
    String prefix = assembly + ".";
    return applied(world, index, receipts).stream()
        .map(State::result)
        .filter(result ->
            result.owner().stream().anyMatch(owner -> owner.element().startsWith(prefix))
                || result.coOwners().stream().anyMatch(owner -> owner.startsWith(prefix)))
        .count();
  }

  /// Return the selected dimension only after checking the complete history.
  static Map<Position, State> read(OpenedWorld world, IndexView index, List<StoredReceipt> receipts)
      throws IOException {
    return verify(world, index, receipts, "").current();
  }

  /// Failures have no head. Add their checked paths to the seeds before closing the selection.
  static Set<Chunk> failedChunks(OpenedWorld world, IndexView index, List<StoredReceipt> selected)
      throws IOException {
    return SelectedHistory.failedChunks(world, index, selected);
  }

  /// The locked planner supplies checked bodies in receipt order, the complete checked inventory of
  /// heads and the ordinary prefix length from all metadata. Use full replay if any required
  /// evidence cannot be bounded. Only the selected chunks in the acting dimension are returned.
  static Map<Position, State> readSelected(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> selected,
      List<HistoryHead> heads,
      HistorySelection selection,
      int earlierLimit)
      throws IOException {
    var history = new ClaimHistory(world, index, null);
    history.readChunks(Map.of(), selection.paths()::contains);
    return history.replaySelected(selected, heads, selection, earlierLimit, Use.REPLAY);
  }

  /// The inventory already verified every companion. Keep only cells in reached chunks, including
  /// dependencies in other dimensions. An omitted companion must never seed replay.
  static Map<Position, State> readSelected(
      OpenedWorld world,
      HistoryInventory.Planning inventory,
      List<StoredReceipt> selected,
      HistorySelection selection)
      throws IOException {
    var history = new ClaimHistory(world, inventory.index(), null);
    inventory
        .states()
        .forEach((dimension, cells) ->
            cells.forEach((at, state) -> {
              var path = Chunk.of(dimension, Coordinates.toSync(at)).path();
              if (selection.paths().contains(path)) {
                history.states.computeIfAbsent(dimension, _ -> new TreeMap<>()).put(at, state);
              }
            }));
    // A later footprint extension can require the same receipt again. The planning scope owns
    // its bytes until all comparisons finish.
    return history.replaySelected(
        selected, inventory.heads(), selection, inventory.earlierLimit(), Use.HEAD);
  }

  /// Verify the selected projections and compare replay against all reached stored cells.
  private Map<Position, State> replaySelected(
      List<StoredReceipt> selected,
      List<HistoryHead> heads,
      HistorySelection selection,
      int earlierLimit,
      Use use)
      throws IOException {
    SelectedHistory.verify(world, index, selected, heads, selection, earlierLimit);
    var scope =
        new ClaimReplay.Scope(earlierLimit, selection.ids()::contains, selection.paths()::contains);
    var earlier = selected.stream().filter(receipt -> receipt.number() <= earlierLimit).toList();
    var shared = selected.subList(earlier.size(), selected.size());
    var replay = new ClaimReplay(world, index, store, roles, earlier, shared, scope);
    for (var receipt : shared) readReceipt(replay, receipt, use);
    replay.check(states);
    return states.getOrDefault(world.dimension(), Map.of());
  }

  /// Check the same boundary that replay will reconstruct after activation, across all dimensions.
  static Map<String, Map<Position, State>> activation(
      OpenedWorld world, IndexView index, List<StoredReceipt> receipts) throws IOException {
    if (world.features().contains(WorldFormat.SHARED_CLAIMS)
        || index.manifest().claims().isPresent()
        || index.acceptances().stream().anyMatch(a -> a.claims().isPresent())
        || receipts.stream().anyMatch(r -> r.claimEntry().isPresent())) {
      throw refusal(IndexReader.directory(world), "Expected single-assembly history.");
    }
    var history = new ClaimHistory(world, index, null);
    var earlier = history.earlier(receipts);
    var ownership =
        new ClaimOwnership(
            index, history.roles, IndexReader.directory(world) + "/", world.assembly());
    ownership.seed(history.store, earlier, history.states);
    ownership.check(history.states);
    return history.states;
  }

  /// An empty plan ID selects no commits during planning.
  static Verified verify(
      OpenedWorld world, IndexView index, List<StoredReceipt> receipts, String planId)
      throws IOException {
    return verify(world, index, receipts, planId, world.assembly(), Map.of());
  }

  /// A pending change can supply a companion from staging before the destination is replaced.
  static Verified verify(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> receipts,
      String planId,
      String assembly,
      Map<String, byte[]> staged)
      throws IOException {
    return verify(world, index, receipts, planId, assembly, world.dimension(), staged);
  }

  /// A sibling can recover a write in the dimension recorded by its original request.
  static Verified verify(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> receipts,
      String planId,
      String assembly,
      String dimension,
      Map<String, byte[]> staged)
      throws IOException {
    return new ClaimHistory(world, index, null)
        .verify(receipts, planId, assembly, dimension, staged);
  }

  /// Inspect the same checked transitions as recovery, including inverses and other assemblies.
  static Map<Position, State> checkRollback(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> receipts,
      SharedRollback rollback,
      String dimension,
      Map<String, byte[]> staged)
      throws IOException {
    return new ClaimHistory(world, index, rollback)
        .verify(receipts, "", world.assembly(), dimension, staged)
        .current();
  }

  /// Keep the requested plan projection separate from the complete world replay.
  private Verified verify(
      List<StoredReceipt> receipts,
      String planId,
      String assembly,
      String dimension,
      Map<String, byte[]> staged)
      throws IOException {
    var prefix = earlier(receipts);
    readChunks(staged);
    var shared = receipts.subList(prefix.size(), receipts.size());
    var replay = new ClaimReplay(world, index, store, roles, prefix, shared);
    var commits = new TreeMap<String, Commit>();
    var proposals = new ArrayList<Commit>();
    for (var receipt : shared) {
      var commit = readReceipt(replay, receipt, Use.REPLAY);
      boolean selected =
          receipt.kind() instanceof StoredReceipt.Kind.Apply
              && planId.equals(receipt.planId())
              && receipt.claimEntry().orElseThrow().assembly().equals(assembly);
      if (selected) proposals.add(commit);
      if (!(receipt.status() instanceof StoredReceipt.Status.Done)
          || receipt.indexAfter().isEmpty()) continue;
      // A committed inverse can precede the update to its target's status.
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback) {
        commits.remove(rollback.rollsBack());
      } else if (selected) {
        commits.put(receipt.id(), commit);
      }
    }
    replay.check(states);
    return new Verified(
        states.getOrDefault(dimension, Map.of()),
        List.copyOf(commits.values()),
        List.copyOf(proposals));
  }

  /// Only the initial single-assembly history can predate the feature. A missing declaration inside
  /// the shared sequence cannot turn a recorded contribution into an earlier gap.
  private List<StoredReceipt> earlier(List<StoredReceipt> receipts) throws Refusal {
    return receipts.subList(0, prefix(receipts));
  }

  /// Count only the initial records from before shared claims were enabled.
  int prefix(List<? extends ReceiptIdentity> receipts) throws Refusal {
    String assembly = "";
    int limit = 0;
    for (var receipt : receipts) {
      String path = store.directory() + "/" + receipt.id() + "/receipt.json";
      var entry = entry(receipt, path);
      boolean failed =
          receipt.status() instanceof StoredReceipt.Status.Failed
              || receipt.status() instanceof StoredReceipt.Status.FailedUnanswered;
      if (!failed && receipt.indexAfter().isEmpty()) throw refusal(path, "unsettled receipt");
      if (entry.fingerprint().isPresent()) continue;
      if (limit != receipt.number() - 1
          || (!assembly.isEmpty() && !assembly.equals(entry.assembly()))) {
        throw refusal(path, "missing records of applied changes");
      }
      assembly = entry.assembly();
      limit++;
    }
    if (index.manifest().writtenBy().isPresent()
        && receipts.stream().noneMatch(r -> r.id().equals(index.manifest().receipt()))) {
      throw refusal(
          IndexReader.directory(world) + "/manifest.json",
          "Missing receipt " + index.manifest().receipt());
    }
    if (!index.exists() && receipts.stream().anyMatch(r -> r.indexAfter().isPresent())) {
      throw refusal(IndexReader.directory(world) + "/manifest.json", "missing ownership manifest");
    }
    return limit;
  }

  /// Ordinary receipts were checked against the sole assembly before activation.
  private StoredReceipt.ClaimEntry entry(ReceiptIdentity receipt, String path) throws Refusal {
    if (!world.features().contains(WorldFormat.SHARED_CLAIMS))
      return new StoredReceipt.ClaimEntry(world.assembly(), Optional.empty());
    return receipt.claimEntry().orElseThrow(() -> refusal(path, "missing checked receipt"));
  }

  /// Keep the checked companion records after releasing their payload bytes. Replay must compare
  /// against these states without reopening the files or changing the recorded boundary.
  Map<String, Map<Position, State>> checkedStates() {
    var result = new TreeMap<String, Map<Position, State>>();
    states.forEach((dimension, cells) -> result.put(dimension, Map.copyOf(cells)));
    return Map.copyOf(result);
  }

  /// Each companion must identify the dimension and contain only cells in its named chunk.
  void readChunks(Map<String, byte[]> staged) throws Refusal {
    readChunks(staged, _ -> true);
  }

  /// Validate every installed companion, retaining only cells that replay must account for.
  private void readChunks(Map<String, byte[]> staged, Predicate<String> includes) throws Refusal {
    if (!index.exists()) return;
    String directory = IndexReader.directory(world) + "/";
    var files =
        index
            .manifest()
            .claims()
            .orElseThrow(() ->
                refusal(directory + "manifest.json", "missing list of files for applied changes"));
    for (var file : files.entrySet()) {
      String path = directory + file.getKey();
      var chunk =
          Chunk.parseClaims(file.getKey()).orElseThrow(() -> refusal(path, "invalid chunk path"));
      var bytes = staged.get(file.getKey());
      if (bytes == null) bytes = checked(world, path, file.getValue(), Use.REPLAY);
      else if (!Fingerprint.of(bytes).text().equals(file.getValue())) {
        throw refusal(path, "wrong staged fingerprint");
      }
      try {
        var rows = ClaimFiles.readChunk(identity(chunk.dimension()), roles, bytes);
        if (rows.isEmpty()) throw refusal(path, "empty file of applied changes");
        var cells =
            includes.test(chunk.path())
                ? states.computeIfAbsent(chunk.dimension(), _ -> new TreeMap<>())
                : new TreeMap<Position, State>();
        for (var row : rows) {
          if (!chunk.holds(Coordinates.toSync(row.at()))
              || cells.putIfAbsent(row.at(), row.state()) != null) {
            throw refusal(path, "misplaced or repeated record at " + row.at());
          }
        }
      } catch (Abort | IllegalArgumentException e) {
        throw refusal(path, String.valueOf(e.getMessage()));
      }
    }
  }

  /// A failed proposal may introduce a role that never reached the index.
  void failed(ReceiptMetadata record) throws IOException {
    var receipt = store.readFailed(record);
    var entry = receipt.claimEntry().orElseThrow();
    if (entry.fingerprint().isEmpty()) return;
    var path = store.directory() + "/" + receipt.id() + "/claims.json";
    var bytes = checked(world, path, entry.fingerprint().orElseThrow(), Use.HEAD);
    var writes = new LinkedHashMap<Position, Cell>();
    var dimension =
        store.walk(receipt, cell -> writes.put(Coordinates.fromSync(cell.at()), cell)).dimension();
    if (writes.size() != receipt.request().cellCount())
      throw refusal(path, "repeated position in request");
    try {
      var claims = ClaimFiles.readForRecovery(identity(dimension), entry.assembly(), roles, bytes);
      ClaimReplay.checkProposal(path, receipt, claims.rows(), writes);
    } catch (Abort | IllegalArgumentException e) {
      throw refusal(path, String.valueOf(e.getMessage()));
    }
  }

  /// Check the complete receipt evidence and advance replay only for an indexed change.
  private Commit readReceipt(ClaimReplay replay, StoredReceipt receipt, Use use)
      throws IOException {
    var entry = receipt.claimEntry().orElseThrow();
    String path = store.directory() + "/" + receipt.id() + "/claims.json";
    byte[] bytes = checked(world, path, entry.fingerprint().orElseThrow(), use);
    var writes = new LinkedHashMap<Position, Cell>();
    var request = store.walk(receipt, cell -> writes.put(Coordinates.fromSync(cell.at()), cell));
    if (writes.size() != receipt.request().cellCount())
      throw refusal(path, "repeated position in request");
    try {
      var claims =
          ClaimFiles.readForRecovery(identity(request.dimension()), entry.assembly(), roles, bytes);
      if (receipt.indexAfter().isPresent()
          && !roles.keySet().containsAll(claims.roles().keySet())) {
        throw refusal(path, "missing indexed role declaration");
      }
      var rollback = scan;
      if (rollback != null && receipt.indexAfter().isPresent()) {
        rollback.record(receipt, request.dimension(), claims, writes.keySet());
      }
      var positions = Set.copyOf(writes.keySet());
      replay.accept(path, receipt, request.dimension(), claims, writes);
      return new Commit(receipt, claims, positions);
    } catch (Abort | IllegalArgumentException e) {
      throw refusal(path, String.valueOf(e.getMessage()));
    }
  }

  private Identity identity(String dimension) {
    return new Identity(world.world(), dimension, world.features());
  }

  /// The head projection can precede replay. Only replay can release the checked payload.
  enum Use {
    HEAD,
    REPLAY
  }

  /// Check the path and bytes before parsing a companion, including for a failed receipt.
  static byte[] checked(OpenedWorld world, String path, String expected, Use use) throws Refusal {
    var file = world.root().resolve(path);
    try {
      OpenedWorld.checkManagedParent(world.root(), file);
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
        throw refusal(path, "missing regular file");
      byte[] bytes = HistoryReads.read(file);
      var digest =
          use == Use.REPLAY
              ? HistoryReads.fingerprintAndRelease(file, bytes)
              : Fingerprint.of(bytes);
      if (!digest.text().equals(expected)) throw refusal(path, "wrong fingerprint");
      return bytes;
    } catch (Refusal e) {
      throw e;
    } catch (IOException e) {
      throw refusal(path, "cannot read the records of applied changes");
    }
  }

  static Refusal refusal(String path, String why) {
    return new Refusal(path, why);
  }
}

package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.ClaimHistory.refusal;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// Eligibility, inverse evidence and reversal under the world lock.
public final class SharedRollback {
  /// Only a clear history can supply evidence for an inverse.
  public sealed interface Result permits Blocked, Ready {}

  /// The last tie breaker for distinct causes at one position in a receipt.
  public enum Cause {
    WRITE,
    CLAIM,
    SUPPORT,
    UNIT,
    LATER_STAGE,
    REFRESH,
    ACCEPTANCE
  }

  /// Retained marks evidence that survives the receipt's own reversal.
  public record Blocker(
      String receiptId,
      String assembly,
      String dimension,
      Position at,
      Cause cause,
      boolean retained) {}

  /// A partial reversal or an undone refresh cannot be undone again.
  public record Blocked(String targetAssembly, List<Blocker> blockers) implements Result {
    public Blocked {
      blockers = List.copyOf(blockers);
    }

    /// Undo the latest surviving apply before its predecessors.
    public Optional<String> firstToUndo() {
      var last = blockers.getLast();
      return last.retained() ? Optional.empty() : Optional.of(last.receiptId());
    }

    /// Include the recorded identity even for an assembly with no remaining design.
    public String message() {
      var message = new StringBuilder("AE4408").append(" Rollback blocked.");
      for (var blocker : blockers) {
        message
            .append(" ")
            .append(blocker.receiptId())
            .append(" ")
            .append(blocker.assembly())
            .append(" ")
            .append(blocker.dimension())
            .append(" ")
            .append(blocker.at())
            .append(" ")
            .append(
                switch (blocker.cause()) {
                  case WRITE -> "a later apply changed the block";
                  case CLAIM -> "a later apply changed which elements use this cell";
                  case SUPPORT -> "a later block needs this support";
                  case UNIT -> "a later apply changed these blocks together";
                  case LATER_STAGE -> "a later stage was applied";
                  case REFRESH ->
                      "applying this assembly again prevents undo of earlier changes here";
                  case ACCEPTANCE -> "drift was accepted here";
                })
            .append(".");
      }
      firstToUndo()
          .ifPresentOrElse(
              id ->
                  message
                      .append(" Undo ")
                      .append(id)
                      .append(" first. Run ae rollback ")
                      .append(id)
                      .append(" --servers <file> --server <name>."),
              () ->
                  message
                      .append(" Change the design and run ae plan --assembly ")
                      .append(targetAssembly)
                      .append(" --snapshot <hash> --registry <hash>."));
      return message.toString();
    }
  }

  /// Retain only checked evidence. A live selection can omit complete transaction units.
  public static final class Ready implements Result {
    private final ClaimFiles.Identity identity;
    private final String assembly;
    private final ClaimFiles.Receipt claims;
    private final Set<Position> writes;
    private final List<List<Position>> units;

    /// Capture the original unit partition before the caller chooses the skipped cells.
    private Ready(OpenedWorld world, ReceiptStore store, Change target, String dimension)
        throws IOException {
      identity = new ClaimFiles.Identity(world.world(), dimension, world.features());
      assembly = assembly(target.receipt());
      claims = target.claims();
      writes = target.writes();
      units =
          target.receipt().indexOnly()
              ? List.of()
              : store.request(target.receipt()).units().stream()
                  .map(unit -> unit.stream().map(cell -> Coordinates.fromSync(cell.at())).toList())
                  .toList();
    }

    /// Omit only complete units left by the live reversal.
    public byte[] inverse(Set<Position> left) throws Refusal {
      var remaining = new TreeSet<>(left);
      for (var unit : units) {
        if (unit.stream().noneMatch(left::contains)) continue;
        if (!left.containsAll(unit)) throw refusal("claims.json", "split request unit " + unit);
        remaining.removeAll(unit);
      }
      if (!remaining.isEmpty()) throw refusal("claims.json", "unknown skipped cells " + remaining);
      try {
        return serialize(claims.inverse(left));
      } catch (IllegalArgumentException e) {
        throw refusal("claims.json", String.valueOf(e.getMessage()));
      }
    }

    private byte[] serialize(ClaimFiles.Receipt inverse) {
      return ClaimFiles.writeReceipt(identity, assembly, inverse.roles(), inverse.rows());
    }

    /// The recorded writer and restored state govern exceptions even when a sibling opens the
    /// world.
    public ProtectionWrites protectionWrites(Set<Position> left) {
      var inverse =
          claims.rows().stream()
              .filter(row -> writes.contains(row.at()) && !left.contains(row.at()))
              .map(row ->
                  new PlanRow(
                      row.at(),
                      0,
                      List.of(),
                      Optional.empty(),
                      List.of(),
                      /* before= */ row.after(),
                      /* after= */ row.before()))
              .toList();
      return new ProtectionWrites(assembly, identity.dimension(), inverse);
    }

    /// A restored air write inherits its permission from the preceding recorded owner.
    public Set<org.assemblyengine.sync.protocol.Position> restoredWater() {
      var restored = new LinkedHashSet<org.assemblyengine.sync.protocol.Position>();
      for (var row : claims.rows()) {
        if (row.before()
            .flatMap(state -> state.result().owner())
            .filter(owner -> owner.role().runningWater())
            .isPresent()) restored.add(Coordinates.toSync(row.at()));
      }
      return restored;
    }
  }

  /// Request positions distinguish block writes from changes confined to the claim file.
  private record Change(StoredReceipt receipt, ClaimFiles.Receipt claims, Set<Position> writes) {}

  private final ReceiptStore store;
  private final StoredReceipt target;
  private final String dimension;
  private final Set<Position> affected = new TreeSet<>();
  private final Map<Position, List<Dependent>> restored = new TreeMap<>();
  private final Map<String, Change> changes = new TreeMap<>();
  private final Map<String, Set<Position>> retained = new TreeMap<>();
  private final Map<String, Set<Position>> refreshes = new TreeMap<>();
  private final TreeMap<Long, List<Blocker>> accepted = new TreeMap<>();

  private SharedRollback(ReceiptStore store, StoredReceipt target, String dimension) {
    this.store = store;
    this.target = target;
    this.dimension = dimension;
  }

  /// Require settlement and the entire checked world, including siblings with missing headers.
  public static Result check(OpenedWorld world, String id) throws IOException {
    return inspect(world, id).result();
  }

  /// Keep the exact checked index and states for publication under the same lock.
  private record Checked(
      Result result, StoredReceipt target, IndexView index, Map<Position, State> current) {}

  /// The sender must hold the lock until the inverse is committed or its outcome is unknown.
  public record Sent(StoredReceipt target, IndexView index, Ready ready) {}

  /// The apply's original scope and the inverse writes subject to current protections.
  public record ProtectionWrites(String assembly, String dimension, List<PlanRow> inverse) {}

  /// Check the entire history before a server read or a new receipt.
  public static Sent sent(IndexFiles.SharedLock lock, String id) throws IOException {
    return select(lock, id).sent();
  }

  /// Restore a shared index-only apply without reading a plan, a design or a server.
  public static StoredReceipt offline(OpenedWorld world, String id, FileDurability durability)
      throws IOException {
    try (var lock = IndexFiles.sharedLock(world, durability)) {
      return select(lock, id).offline();
    }
  }

  /// Select the route only after checking the complete history under the caller's lock.
  public static Selection select(IndexFiles.SharedLock lock, String id) throws IOException {
    var selection = inspectLocked(lock, id);
    if (selection.result() instanceof Blocked blocked) throw new Refusal(blocked.message());
    return selection;
  }

  /// Keep structured blocker evidence for the command that reports the refusal.
  public static Selection inspectLocked(IndexFiles.SharedLock lock, String id) throws IOException {
    return new Selection(lock, inspect(lock.world(), id));
  }

  /// Keep the checked states and the lock together until the selected inverse is prepared.
  public static final class Selection {
    private final IndexFiles.SharedLock lock;
    private final Checked checked;

    private Selection(IndexFiles.SharedLock lock, Checked checked) {
      this.lock = lock;
      this.checked = checked;
    }

    /// The unreversed apply identified by the checked history.
    public StoredReceipt target() {
      return checked.target();
    }

    /// The checked decision for the selected receipt.
    public Result result() {
      return checked.result();
    }

    /// Select the sent inverse for the caller's protection and server checks.
    public Sent sent() throws IOException {
      if (target().indexOnly()) throw refusal(target().id(), "expected a sent apply");
      var ready = requireReady();
      return new Sent(target(), checked.index(), ready);
    }

    private Ready requireReady() throws Refusal {
      if (checked.result() instanceof Blocked blocked) throw new Refusal(blocked.message());
      return (Ready) checked.result();
    }

    /// Commit an inverse of the recorded ownership changes without contacting a server.
    public StoredReceipt offline() throws IOException {
      if (!target().indexOnly()) throw refusal(target().id(), "expected an index-only apply");
      var world = lock.world();
      var ready = requireReady();
      var inverse = ready.claims.inverse(Set.of());
      var receipt =
          new ReceiptStore(world).prepareSharedInverse(target(), ready.serialize(inverse));
      var change =
          SharedRefresh.inverse(
              world,
              ready.identity,
              checked.index(),
              checked.current(),
              target(),
              receipt,
              inverse);
      return lock.commit(change, new SharedRefresh());
    }
  }

  /// Read the named receipt's status only after checking settlement and the receipt sequence.
  public static List<StoredReceipt> receipts(IndexFiles.SharedLock lock) throws IOException {
    return receipts(lock.world());
  }

  /// A missing companion is damaged shared evidence, even before the target is identified.
  private static List<StoredReceipt> receipts(OpenedWorld world) throws IOException {
    try {
      var pending = PendingOperation.read(world);
      if (pending.isPresent()) throw refusal(pending.orElseThrow().path(), "unsettled world");
    } catch (PendingOperation.InvalidReceipt invalid) {
      throw refusal(invalid.path(), invalid.reason());
    } catch (NoSuchFileException missing) {
      throw refusal(
          SiteDirectory.relative(world.root(), Path.of(missing.getFile())), "missing evidence");
    }
    var store = new ReceiptStore(world);
    return checked(store.read(), store.directory());
  }

  /// Check settlement before loading the index and identifying the unreversed target.
  private static Checked inspect(OpenedWorld world, String id) throws IOException {
    var store = new ReceiptStore(world);
    var receipts = receipts(world);
    var index = checked(IndexReader.shared(world, receipts), IndexReader.directory(world));
    HistoryInventory.verifyChecked(world, index, receipts, null);
    var target = target(store, receipts, id);
    if (!(target.kind() instanceof StoredReceipt.Kind.Apply)
        || !(target.status() instanceof StoredReceipt.Status.Done)
        || receipts.stream()
            .anyMatch(r ->
                r.kind() instanceof StoredReceipt.Kind.Rollback undo
                    && undo.rollsBack().equals(id)
                    && r.status() instanceof StoredReceipt.Status.Done)) {
      throw refusal(id, "expected an unreversed done apply");
    }
    var scan = new SharedRollback(store, target, store.walk(target, _ -> {}).dimension());
    if (target.claimEntry().isEmpty()) throw refusal(id, "missing checked shared receipt");
    if (target.claimEntry().orElseThrow().fingerprint().isEmpty()) scan.earlier(index);
    var current =
        ClaimHistory.checkRollback(world, index, receipts, scan, scan.dimension, Map.of());
    scan.checkAcceptances(index, Long.MAX_VALUE);
    return new Checked(scan.result(world), target, index, current);
  }

  /// A missing target cannot be inferred from the current ownership.
  private static StoredReceipt target(ReceiptStore store, List<StoredReceipt> receipts, String id)
      throws Refusal {
    return receipts.stream()
        .filter(r -> r.id().equals(id))
        .findFirst()
        .orElseThrow(() -> refusal(store.directory(), "missing apply " + id));
  }

  /// Check the inverse against the unchanged index before staging any replacement files.
  static IndexFiles.SharedChange write(
      OpenedWorld world, IndexView index, List<StoredReceipt> history, StoredReceipt done)
      throws IOException {
    var proposal = new ArrayList<>(history);
    proposal.removeLast();
    proposal.add(done.withStatus(new StoredReceipt.Status.FailedUnanswered()));
    var checked = verifyInverse(world, index, proposal, Map.of());
    return SharedRefresh.inverse(
        world,
        checked.identity(),
        index,
        checked.current(),
        checked.target(),
        done,
        checked.claims());
  }

  /// The checked selection and current states in the target's dimension.
  record Inverse(
      ClaimFiles.Identity identity,
      StoredReceipt target,
      Map<Position, State> current,
      ClaimFiles.Receipt claims) {}

  /// Inspect the surviving changes immediately before the inverse, even if the target is already
  /// marked undone when a pending publication resumes.
  static Inverse verifyInverse(
      OpenedWorld world, IndexView index, List<StoredReceipt> receipts, Map<String, byte[]> staged)
      throws IOException {
    var inverse = receipts.getLast();
    var undo = (StoredReceipt.Kind.Rollback) inverse.kind();
    var store = new ReceiptStore(world);
    var target = target(store, receipts, undo.rollsBack());
    if (target.status() instanceof StoredReceipt.Status.RolledBack
        && inverse.indexAfter().isEmpty()) {
      throw refusal(target.id(), "uncommitted inverse cannot have reversed its target");
    }
    var scan = new SharedRollback(store, target, store.walk(target, _ -> {}).dimension());
    var current = ClaimHistory.checkRollback(world, index, receipts, scan, scan.dimension, staged);
    scan.checkAcceptances(index, inverse.number());
    var result = scan.result(world);
    if (result instanceof Blocked blocked) throw new Refusal(blocked.message());
    var ready = (Ready) result;
    return new Inverse(ready.identity, target, current, ready.claims.inverse(skipped(undo)));
  }

  /// Project the skipped request cells into the coordinate system of the claim file.
  static Set<Position> skipped(StoredReceipt.Kind.Rollback undo) {
    var left = new TreeSet<Position>();
    for (var cell : undo.left()) left.add(new Position(cell.x(), cell.y(), cell.z()));
    return left;
  }

  /// Preserve the source of a failed comparison in the shared history finding.
  private static <T> T checked(Reading<T> reading, String directory) throws Refusal {
    return switch (reading) {
      case Reading.Accepted<T> accepted -> accepted.value();
      case Reading.Refused<T> refused ->
          throw refusal(refused.refusal().file().orElse(directory), refused.refusal().reason());
    };
  }

  /// A pre-feature receipt can touch a refresh through an adoption or release outside its request.
  private void earlier(IndexView index) throws IOException {
    store.walk(target, cell -> affected.add(Coordinates.fromSync(cell.at())));
    for (var acceptance : index.acceptances()) {
      if (!acceptance.dimension().equals(dimension)) continue;
      for (var record : acceptance.records()) {
        if (record.since().equals(target.id())) affected.add(Coordinates.fromSync(record.at()));
      }
    }
    for (var records : index.in(dimension).chunks().values()) {
      for (var record : records) {
        if (record.since() == target.number() || record.until() == target.number())
          affected.add(Coordinates.fromSync(record.position()));
      }
    }
  }

  /// Only indexed changes reach this scan. Record the immutable refresh boundary before removing an
  /// undone apply from the surviving changes.
  void record(
      StoredReceipt receipt,
      String recordedDimension,
      ClaimFiles.Receipt claims,
      Set<Position> writes) {
    if (!dimension.equals(recordedDimension) || receipt.number() < target.number()) return;
    if (receipt.kind() instanceof StoredReceipt.Kind.Rollback undo) {
      if (undo.rollsBack().equals(target.id())) return;
      var left = skipped(undo);
      if (left.isEmpty() && !refreshes.containsKey(undo.rollsBack())) {
        changes.remove(undo.rollsBack());
        return;
      }
      retained.put(undo.rollsBack(), left);
      return;
    }
    changes.put(receipt.id(), new Change(receipt, claims, Set.copyOf(writes)));
    for (var row : claims.rows()) {
      if (receipt.id().equals(target.id())) affected(row);
      if (row.before().flatMap(State::legacy).isPresent()
          && row.after().flatMap(State::refresh).equals(Optional.of(receipt.id()))) {
        refreshes.computeIfAbsent(receipt.id(), _ -> new TreeSet<>()).add(row.at());
      }
    }
  }

  /// An inverse can bring a dependent back at a cell the target released. Its support can be
  /// outside the entire target footprint.
  private record Dependent(Position at, Contribution claim) {}

  /// Remember the original contribution, including a share's own conditions and provenance.
  private void affected(HistoryRow row) {
    affected.add(row.at());
    if (row.before().isEmpty()) return;
    var before = row.before().orElseThrow();
    for (var claim : before.claims()) {
      if (!before.visible(claim)) continue;
      for (var support : claim.supports())
        restored
            .computeIfAbsent(support, _ -> new ArrayList<>())
            .add(new Dependent(row.at(), claim));
    }
  }

  /// An inverse cannot restore a predecessor across a permanent acceptance. When replaying an
  /// inverse, only retirements before that inverse can have blocked it.
  private void checkAcceptances(IndexView index, long inverse) {
    long number = 0;
    for (var acceptance : index.acceptances()) {
      String id = IndexAcceptance.id(++number);
      long pointer = Long.parseLong(acceptance.receipt().substring(2));
      if (pointer < target.number()
          || pointer >= inverse
          || !acceptance.dimension().equals(dimension)) continue;
      var positions = new TreeMap<Position, Blocker>();
      for (var record : acceptance.records()) {
        var at = Coordinates.fromSync(record.at());
        if (affected.contains(at))
          positions.put(
              at,
              new Blocker(
                  id,
                  ClaimComposition.assembly(record.element()),
                  dimension,
                  at,
                  Cause.ACCEPTANCE,
                  true));
      }
      accepted.computeIfAbsent(pointer, _ -> new ArrayList<>()).addAll(positions.values());
    }
  }

  /// Expand higher stages in receipt order, even when only their predecessor touched the target.
  private Result result(OpenedWorld world) throws IOException {
    var blockers = new ArrayList<Blocker>();
    var stages = new ArrayList<StoredReceipt>();
    stages.add(target);
    for (var change : changes.values()) {
      var receipt = change.receipt();
      if (receipt.number() <= target.number()) continue;
      var earlier = accepted.headMap(receipt.number(), false);
      earlier.values().forEach(blockers::addAll);
      earlier.clear();
      var causes = causes(change);
      if (stages.stream().anyMatch(first -> laterStage(first, receipt))) {
        for (var row : surviving(change)) add(causes, row.at(), Cause.LATER_STAGE);
      }
      if (causes.isEmpty()) continue;
      if (receipt.kind() instanceof StoredReceipt.Kind.Apply apply && apply.stage().isPresent())
        stages.add(receipt);
      causes.forEach((at, reasons) ->
          reasons.forEach(cause ->
              blockers.add(
                  new Blocker(
                      receipt.id(),
                      assembly(receipt),
                      dimension,
                      at,
                      cause,
                      retained.containsKey(receipt.id())))));
    }
    accepted.values().forEach(blockers::addAll);
    if (!blockers.isEmpty()) return new Blocked(assembly(target), blockers);
    var change = changes.get(target.id());
    if (change == null) throw refusal(target.id(), "missing shared inverse evidence");
    return new Ready(world, store, change, dimension);
  }

  private static String assembly(StoredReceipt receipt) {
    return receipt.claimEntry().orElseThrow().assembly();
  }

  /// Stages on a different server or in a different plan have independent order.
  private static boolean laterStage(StoredReceipt first, StoredReceipt next) {
    return first.planId().equals(next.planId())
        && first.server().equals(next.server())
        && first.kind() instanceof StoredReceipt.Kind.Apply a
        && next.kind() instanceof StoredReceipt.Kind.Apply b
        && a.stage().isPresent()
        && b.stage().isPresent()
        && b.stage().getAsInt() > a.stage().getAsInt();
  }

  /// After a partial inverse, only the skipped units keep their claims.
  private List<HistoryRow> surviving(Change change) {
    var left = retained.get(change.receipt().id());
    if (left == null) return change.claims().rows();
    return change.claims().rows().stream().filter(row -> left.contains(row.at())).toList();
  }

  /// A hidden contribution can depend on a support even when no transaction recorded it.
  private Map<Position, Set<Cause>> causes(Change change) throws IOException {
    var causes = new TreeMap<Position, Set<Cause>>();
    var receipt = change.receipt();
    for (var row : surviving(change)) {
      if (affected.contains(row.at()))
        add(causes, row.at(), change.writes().contains(row.at()) ? Cause.WRITE : Cause.CLAIM);
      for (var dependent : restored.getOrDefault(row.at(), List.of())) {
        if (!row.supports(dependent.at(), dependent.claim())) add(causes, row.at(), Cause.SUPPORT);
      }
      dependencies(receipt, row, causes);
    }
    if (!retained.containsKey(receipt.id()) || !retained.get(receipt.id()).isEmpty()) {
      store.supports(
          receipt,
          position -> {
            var at = Coordinates.fromSync(position);
            if (affected.contains(at)) add(causes, at, Cause.SUPPORT);
          });
    }
    for (var at : refreshes.getOrDefault(receipt.id(), Set.of())) {
      if (affected.contains(at)) add(causes, at, Cause.REFRESH);
    }
    return causes;
  }

  /// A handover can expose an older hidden claim without a write or a new contribution source.
  /// Attribute the new dependency to the handover, keeping the original source intact.
  private void dependencies(
      StoredReceipt receipt, HistoryRow row, Map<Position, Set<Cause>> causes) {
    for (var claim : row.after().map(State::claims).orElse(List.of())) {
      boolean introduced = claim.source().equals(Optional.of(receipt.id()));
      boolean exposed =
          row.after().orElseThrow().visible(claim)
              && row.before().filter(state -> state.visible(claim)).isEmpty();
      if (!introduced && !exposed) continue;
      for (var at : claim.supports()) if (affected.contains(at)) add(causes, at, Cause.SUPPORT);
      for (var at : claim.unit()) {
        if (!at.equals(row.at()) && affected.contains(at)) add(causes, at, Cause.UNIT);
      }
    }
  }

  private static void add(Map<Position, Set<Cause>> causes, Position at, Cause cause) {
    causes.computeIfAbsent(at, _ -> new TreeSet<>()).add(cause);
  }
}

package org.assemblyengine.engine.receipt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.conversion.evidence.ConversionInventory;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.RestorationComparison.Receipt;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.CellSource;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.jspecify.annotations.Nullable;

/// Persists transaction requests and outcomes in the site's `receipts/` directory. A prepared
/// receipt provides the key and exact request bytes for submission and later reconciliation.
/// Recording an outcome and recording the ownership index change are separate durable steps.
///
/// Apply and rollback hold the index lock while allocating receipt ids. The directory move also
/// checks that the destination is absent. If an empty directory appears between that check and the
/// rename, the rename can replace it.
///
/// [ReceiptDirectory] forces the files in a staging directory before moving the directory into the
/// store. The move makes the complete receipt visible. Preparation returns only after forcing the
/// store directory and, for a new store, its entry in the site directory.
public final class ReceiptStore {
  /// The store's directory in the site.
  public static final String RECEIPTS = "receipts";

  /// The single world receipt sequence.
  public static String directory(WorldView layout) {
    return layout.store().getFileName() + "/history/entries";
  }

  private static final String REVIEW = "review.json";
  private static final String CLAIMS = "claims.json";

  private final Path site;
  private final String entriesPath;
  private final @Nullable WorldView layout;
  private final ReceiptDirectory files;

  /// The receipt store of the site directory.
  public ReceiptStore(Path site) {
    this.site = site;
    this.entriesPath = RECEIPTS;
    this.layout = null;
    this.files = new ReceiptDirectory(site.resolve(".ae"));
  }

  /// Opens the one sequence of both imported and newly recorded world operations.
  public ReceiptStore(WorldView layout) {
    this.site = layout.root();
    this.entriesPath = directory(layout);
    this.layout = layout;
    this.files = new ReceiptDirectory(layout.store());
  }

  static boolean imported(WorldView layout, String id) {
    long last = layout.historyPrefix().map(WorldView.LegacyHistory::receipts).orElse(0L);
    return Long.parseLong(id.substring(2)) <= last;
  }

  /// The world-relative location used for placement and recovery diagnostics.
  public String directory() {
    return entriesPath;
  }

  /// Resolve a plan named by this history in its own namespace, including the imported archive.
  public Reading<PlanReading.Accepted> readPlan(String id) throws EngineIoException {
    return layout == null ? PlanReader.read(site, id) : PlanReader.read(layout, id);
  }

  /// A historical confirmation is scoped by its receipt, independently of the open header.
  public Reading<PlanReading.Accepted> readPlan(StoredReceipt receipt, String dimension)
      throws EngineIoException {
    if (layout == null || receipt.claimEntry().isEmpty()) return readPlan(receipt.planId());
    return PlanReader.readHistorical(
        layout, receipt.planId(), receipt.claimEntry().orElseThrow().assembly(), dimension);
  }

  /// A plan refusal names the evidence this history actually tried to read.
  public Finding unreadablePlan(String id, Cause cause) {
    return layout == null
        ? PlanReader.unreadable(id, cause)
        : PlanReader.unreadable(layout, id, cause);
  }

  /// Builds the request of a receipt, given the receipt's id, which its key holds.
  @FunctionalInterface
  public interface RequestBuilder {
    /// The request that the receipt with this id sends.
    TransactionRequest build(String receiptId);
  }

  /// Request metadata returned after walking the cells of a receipt.
  ///
  /// @param dimension the dimension of the cells, and of the chunks of an index-only receipt
  /// @param masks the masks of the receipt's request, and none for an index-only receipt
  public record Walked(String dimension, Map<String, Mask> masks) {
    public Walked {
      masks = Collections.unmodifiableMap(new LinkedHashMap<>(masks));
    }
  }

  /// The inspection record to keep with a receipt, when a live gate supplied one.
  public record Review(Optional<byte[]> bytes) {}

  /// What a rollback on a live server adds to its receipt.
  ///
  /// @param left the cells of the named request it does not write back, ascending by y, then z,
  ///   then x, which are whole units
  /// @param review the record the gate read
  /// @param expectations running water found at marked writes
  /// @param restored cells whose earlier owner admits running water
  /// @param runningWater whether the server can check this inverse against the completed apply
  public record RollbackExtras(
      List<RollbackOutcome.LeftCell> left,
      Review review,
      Map<Position, Content> expectations,
      Set<Position> restored,
      boolean runningWater) {
    /// A rollback using exact observations at the marked air writes.
    public RollbackExtras(
        List<RollbackOutcome.LeftCell> left,
        Review review,
        Map<Position, Content> expectations,
        Set<Position> restored) {
      this(left, review, expectations, restored, false);
    }

    /// A rollback with ordinary expectations and restoration checks.
    public RollbackExtras(List<RollbackOutcome.LeftCell> left, Review review) {
      this(left, review, Map.of(), Set.of());
    }

    private static final RollbackExtras NONE =
        new RollbackExtras(List.of(), new Review(Optional.empty()));

    /// Copies the cells left.
    public RollbackExtras {
      left = List.copyOf(left);
      expectations = Map.copyOf(expectations);
      restored = Set.copyOf(restored);
    }

    /// The positions of the cells left.
    private Set<Position> positions() {
      var positions = new LinkedHashSet<Position>();
      for (RollbackOutcome.LeftCell cell : left) {
        positions.add(new Position(cell.x(), cell.y(), cell.z()));
      }

      return positions;
    }
  }

  /// The inputs for preparing a sent receipt. The order is that of an apply receipt, and is ignored
  /// for a rollback receipt, which has none.
  private record SentPreparation(
      StoredReceipt.Kind kind,
      List<Position> supports,
      Optional<List<Integer>> rollbackOrder,
      String planId,
      String server,
      Review review,
      Predicate<Position> runningWater,
      RequestBuilder builder) {
    private SentPreparation {
      supports = List.copyOf(supports);
      rollbackOrder = rollbackOrder.map(List::copyOf);
    }
  }

  /// Reads the store without opening any plan. Validation failures become refusals. I/O failures
  /// propagate as [EngineIoException].
  public Reading<List<StoredReceipt>> read() throws EngineIoException {
    try {
      return new Reading.Accepted<>(readStore(ReportAt.STORE));
    } catch (Abort e) {
      Refusal refusal = e.refusal();
      if (layout == null) return new Reading.Refused<>(refusal);
      return new Reading.Refused<>(
          new Refusal(refusal.cause(), refusal.reason(), Optional.of(entriesPath)));
    }
  }

  /// Shared evidence checks need the offending file rather than the store-wide AE6008 location.
  public Reading<List<StoredReceipt>> readEvidence() throws EngineIoException {
    try {
      return new Reading.Accepted<>(readStore(ReportAt.ENTRY));
    } catch (EngineIoException failure) {
      if (!(failure.getCause() instanceof NoSuchFileException)) throw failure;
      return new Reading.Refused<>(
          new Refusal(Cause.WRONG_FILES, "is missing", Optional.of(failure.path())));
    } catch (Abort abort) {
      var problem = abort.refusal();
      if (problem.file().isPresent() && !problem.file().orElseThrow().equals(RECEIPTS))
        return new Reading.Refused<>(problem);
      return new Reading.Refused<>(
          new Refusal(problem.cause(), problem.reason(), Optional.of(entriesPath)));
    }
  }

  /// Reads the store as [#read] does, and refuses with the `AE6008` finding when it breaks a rule.
  public Outcome<List<StoredReceipt>> checked() throws EngineIoException {
    return switch (read()) {
      case Reading.Refused<List<StoredReceipt>> refused ->
          new Outcome.Refused<>(List.of(refused.refusal().finding(Code.APPLY_RECEIPTS)));
      case Reading.Accepted<List<StoredReceipt>> accepted -> new Outcome.Done<>(accepted.value());
    };
  }

  /// Reads receipts in directory order, then checks relationships across the complete store.
  private List<StoredReceipt> readStore(ReportAt reportAt) throws EngineIoException {
    Path receipts = site.resolve(entriesPath);
    List<String> names = names(receipts);
    var read = new ArrayList<StoredReceipt>();
    for (int i = 0; i < names.size(); i++) {
      String name = names.get(i);
      checkDirectory(receipts, name, i + 1, reportAt);
      try {
        read.add(readOne(receipts.resolve(name), name));
      } catch (Abort abort) {
        var problem = abort.refusal();
        if (reportAt == ReportAt.STORE || !problem.file().equals(Optional.of(RECEIPTS)))
          throw abort;
        var path = entriesPath + "/" + name + "/" + ReceiptFiles.RECEIPT;
        throw new Abort(new Refusal(problem.cause(), problem.reason(), Optional.of(path)), abort);
      }
    }

    return checkedBodies(read);
  }

  /// The selected sequence keeps the store's IDs even when earlier entries were skipped.
  private List<StoredReceipt> checkedBodies(List<StoredReceipt> read) throws EngineIoException {
    CrossReceiptRules.check(read, this::cells, this::rollbackOrder)
        .ifPresent(broken -> {
          throw new Abort(broken);
        });

    if (layout != null) projectReversals(layout, read);
    return List.copyOf(read);
  }

  /// The shared planner checks both trees before calling this reader.
  public List<ReceiptMetadata> planningMetadata() throws EngineIoException {
    var world = layout;
    if (world == null || !world.features().contains(WorldFormat.SHARED_CLAIMS))
      throw new IllegalArgumentException("Expected shared_claims.");
    Path receipts = site.resolve(entriesPath);
    var names = sequenceNames(receipts);
    var sequence = new ArrayList<ReceiptMetadata>();
    for (int i = 0; i < names.size(); i++) {
      var id = names.get(i);
      checkDirectory(receipts, id, i + 1, ReportAt.ENTRY);
      var present = receiptEntries(receipts.resolve(id), id);
      var record =
          ReceiptFiles.declarations(
              scopedReceiptBytes(id),
              present.contains(ReceiptFiles.REQUEST)
                  ? ReceiptFiles.RequestPresence.SENT
                  : ReceiptFiles.RequestPresence.UNSENT,
              new ReceiptReading.Context(entriesPath + "/" + id + ": ", world, id));
      checkClaims(id, present, record);
      if (record.status() instanceof StoredReceipt.Status.Prepared
          || (record.indexAfter().isEmpty()
              && !(record.status() instanceof StoredReceipt.Status.Failed
                  || record.status() instanceof StoredReceipt.Status.FailedUnanswered)))
        throw new Abort(
            ReceiptReading.refusal(Cause.PENDING, entriesPath + "/" + id + ": unsettled receipt"));
      sequence.add(record);
    }
    var imported = world.historyPrefix().map(WorldView.LegacyHistory::receipts).orElse(0L);
    if (imported > 0) checkImportedEntries(world, sequence);
    CrossReceiptRules.metadata(sequence, imported)
        .ifPresent(reason -> {
          throw new Abort(reason);
        });
    return List.copyOf(sequence);
  }

  /// Use the same locked [HistoryReads] scope as the inventory and replay. Recheck the complete
  /// sequence against its captured records, even when the caller selects no indexed receipt.
  /// ClaimHistory checks the separate claims files against the returned requests and declarations.
  public List<StoredReceipt> selected(List<ReceiptMetadata> sequence, Set<String> ids)
      throws EngineIoException {
    var checked = planningMetadata();
    if (!checked.equals(sequence)) {
      throw new Abort(
          ReceiptReading.refusal(Cause.INCONSISTENT, entriesPath + " differs from the inventory"));
    }
    var required = new LinkedHashSet<>(ids);
    for (var record : checked) {
      if (record.indexAfter().isEmpty()) required.add(record.id());
      if (required.contains(record.id())
          && record.kind() instanceof StoredReceipt.Kind.Rollback inverse) {
        required.add(inverse.rollsBack());
      }
    }
    // A selected apply can owe its status to an indexed inverse, including across conversion.
    var read = new ArrayList<StoredReceipt>();
    var receipts = site.resolve(entriesPath);
    for (var record : checked) {
      if (record.kind() instanceof StoredReceipt.Kind.Rollback inverse
          && required.contains(inverse.rollsBack())) {
        required.add(record.id());
      }
      if (required.contains(record.id())) {
        read.add(selectedBody(receipts, record));
      }
    }
    if (read.size() != required.size()) {
      throw new Abort(
          ReceiptReading.refusal(Cause.INCONSISTENT, entriesPath + " lacks a selected receipt"));
    }
    return checkedBodies(read);
  }

  /// Metadata and file declarations have already passed. A sent receipt now adds its request bytes,
  /// so report that file when the body reader rejects the transaction.
  private StoredReceipt selectedBody(Path receipts, ReceiptMetadata record)
      throws EngineIoException {
    try {
      return readOne(receipts.resolve(record.id()), record.id());
    } catch (Abort abort) {
      if (record.request().isEmpty()) throw abort;
      var failure = abort.refusal();
      var path = entriesPath + "/" + record.id() + "/" + ReceiptFiles.REQUEST;
      throw new Abort(new Refusal(failure.cause(), failure.reason(), Optional.of(path)), abort);
    }
  }

  /// Failed proposals have no heads. A failed inverse also needs the request it tried to undo.
  public StoredReceipt readFailed(ReceiptMetadata record) throws EngineIoException {
    if (record.indexAfter().isPresent() || !isReceiptId(record.id()))
      throw new IllegalArgumentException("Expected failed proposal.");
    var receipts = site.resolve(entriesPath);
    var failed = readOne(receipts.resolve(record.id()), record.id());
    if (failed.kind() instanceof StoredReceipt.Kind.Rollback inverse) {
      var target = readOne(receipts.resolve(inverse.rollsBack()), inverse.rollsBack());
      CrossReceiptRules.against(failed, target, this::cells, this::rollbackOrder)
          .ifPresent(reason -> {
            throw new Abort(reason);
          });
    }
    return failed;
  }

  /// A completed reversal is the only evidence allowed to change an imported apply's status.
  private static void projectReversals(WorldView layout, List<StoredReceipt> receipts) {
    var positions = new LinkedHashMap<String, Integer>();
    for (int i = 0; i < receipts.size(); i++) {
      positions.put(receipts.get(i).id(), i);
    }
    for (StoredReceipt reversal : receipts) {
      if (!(reversal.kind() instanceof StoredReceipt.Kind.Rollback rollback)
          || !(reversal.status() instanceof StoredReceipt.Status.Done)
          || reversal.indexAfter().isEmpty()
          || !imported(layout, rollback.rollsBack())) continue;
      int index = Objects.requireNonNull(positions.get(rollback.rollsBack()));
      StoredReceipt target = receipts.get(index);
      if (target.status() instanceof StoredReceipt.Status.Done done) {
        receipts.set(index, target.withStatus(new StoredReceipt.Status.RolledBack(done.result())));
      }
    }
  }

  /// Missing imported entries are evidence gaps, never a reason to reuse a historical ID.
  private List<String> names(Path receipts) throws EngineIoException {
    var names = sequenceNames(receipts);
    var world = layout;
    if (world != null
        && world.historyPrefix().map(WorldView.LegacyHistory::receipts).orElse(0L) > 0) {
      checkImportedEntries(world, List.of());
    }
    return names;
  }

  /// Both readers require the entire imported prefix before checking its file declarations.
  private List<String> sequenceNames(Path receipts) throws EngineIoException {
    var world = layout;
    if (world != null
        && (Files.isSymbolicLink(receipts.getParent()) || Files.isSymbolicLink(receipts))) {
      throw new Abort(ReceiptReading.refusal(Cause.WRONG_FILES, entriesPath + " is linked"));
    }
    List<String> names =
        Files.notExists(receipts, LinkOption.NOFOLLOW_LINKS) ? List.of() : entries(receipts);
    if (world != null
        && names.size() < world.historyPrefix().map(WorldView.LegacyHistory::receipts).orElse(0L)) {
      throw new Abort(
          ReceiptReading.refusal(Cause.WRONG_FILES, entriesPath + " is missing imported receipts"));
    }
    return names;
  }

  /// Match the entire immutable prefix, including the presence or absence of requests and reviews.
  private void checkImportedEntries(WorldView world, List<ReceiptMetadata> declarations)
      throws EngineIoException {
    var inventory =
        ConversionInventory.read(world)
            .orElseThrow(() ->
                new Abort(
                    ReceiptReading.refusal(
                        Cause.INCONSISTENT, "Missing checked conversion inventory")));
    long count = world.historyPrefix().orElseThrow().receipts();
    for (int number = 1; number <= count; number++) {
      String directory = entriesPath + "/" + idOf(number);
      Path entry = site.resolve(directory);
      if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)
          || !inventory.directories().contains(directory)) {
        throw new Abort(ReceiptReading.refusal(Cause.WRONG_FILES, directory + " is missing"));
      }
      var files = receiptEntries(entry, idOf(number));
      for (String name : List.of(ReceiptFiles.RECEIPT, ReceiptFiles.REQUEST, REVIEW)) {
        String path = directory + "/" + name;
        String expected = inventory.files().get(path);
        if (files.contains(name) != (expected != null)
            || (expected != null
                && !importedFingerprint(entry, name, path, declarations, number)
                    .equals(expected))) {
          throw new Abort(
              ReceiptReading.refusal(
                  Cause.INCONSISTENT, path + " differs from the conversion inventory"));
        }
      }
    }
  }

  /// The sealed receipt binds the imported request to the conversion inventory. Only planning can
  /// defer checking its bytes until the request is selected.
  private static String importedFingerprint(
      Path entry, String name, String path, List<ReceiptMetadata> declarations, int number)
      throws EngineIoException {
    if (name.equals(ReceiptFiles.REQUEST) && !declarations.isEmpty()) {
      return declarations.get(number - 1).request().orElseThrow().text();
    }
    return ReceiptFiles.fingerprint(readFile(entry.resolve(name), path));
  }

  /// A receipt's path and sequence number agree before any file inside it can be trusted.
  private void checkDirectory(Path receipts, String name, int number) {
    checkDirectory(receipts, name, number, ReportAt.STORE);
  }

  /// The location a reader can report for an invalid directory in the receipt sequence.
  private enum ReportAt {
    STORE,
    ENTRY
  }

  /// Planning reports the offending path separately. The ordinary reader includes it in the reason
  /// because it locates the finding at the receipt store as a whole.
  private void checkDirectory(Path receipts, String name, int number, ReportAt reportAt) {
    var path = entriesPath + "/" + name;
    if (!Files.isDirectory(receipts.resolve(name), LinkOption.NOFOLLOW_LINKS)
        || !ReceiptFiles.ID.matcher(name).matches()) {
      throw directoryFailure(path, Cause.WRONG_FILES, "is not a receipt directory", reportAt);
    }

    if (Long.parseLong(name, 2, name.length(), 10) != number) {
      throw directoryFailure(path, Cause.MISNAMED, "is not the id " + idOf(number), reportAt);
    }
  }

  /// Keep the directory name and its diagnosis together in the caller's expected format.
  private static Abort directoryFailure(
      String path, Cause cause, String reason, ReportAt reportAt) {
    return new Abort(
        reportAt == ReportAt.ENTRY
            ? new Refusal(cause, reason, Optional.of(path))
            : ReceiptReading.refusal(cause, path + " " + reason));
  }

  /// Establishes the receipt identities for a read-only comparison without opening any requests.
  RollbackReceiptScope reversalScope(List<Receipt> claims) throws EngineIoException {
    var scope = new RollbackReceiptScope(claims);
    Path receipts = site.resolve(entriesPath);
    List<String> names = names(receipts);
    for (int i = 0; i < names.size(); i++) {
      String name = names.get(i);
      checkDirectory(receipts, name, i + 1);
      scope.scan(
          name,
          scopedReceiptBytes(name),
          new ReceiptReading.Context(entriesPath + "/" + name + ": ", layout, name));
    }
    scope.requireComplete();
    return scope;
  }

  /// Both receipts have passed the file reader. The order comes from the exact apply bytes it read.
  record ReversalPair(
      StoredReceipt reversal, StoredReceipt original, Optional<List<Integer>> rollbackOrder) {}

  /// Loads the two receipt files and their requests only after their identities are scoped.
  ReversalPair readReversalPair(RollbackReceiptScope scope, Receipt claim)
      throws EngineIoException {
    StoredReceipt reversal = readSelected(scope, claim.id(), scopedReceiptBytes(claim.id()));
    byte[] originalBytes = scopedReceiptBytes(claim.rollsBack());
    StoredReceipt original = readSelected(scope, claim.rollsBack(), originalBytes);
    if (layout != null
        && imported(layout, original.id())
        && reversal.kind() instanceof StoredReceipt.Kind.Rollback rollback
        && rollback.rollsBack().equals(original.id())
        && reversal.status() instanceof StoredReceipt.Status.Done
        && reversal.indexAfter().isPresent()
        && original.status() instanceof StoredReceipt.Status.Done done) {
      original = original.withStatus(new StoredReceipt.Status.RolledBack(done.result()));
    }
    Optional<List<Integer>> order =
        reversal.indexOnly() || original.indexOnly()
            ? Optional.empty()
            : ReceiptFiles.rollbackOrder(originalBytes);
    return new ReversalPair(reversal, original, order);
  }

  /// The receipt read for cross-checking must be the one whose identity was scanned.
  private StoredReceipt readSelected(RollbackReceiptScope scope, String id, byte[] bytes)
      throws EngineIoException {
    scope.verify(id, bytes);
    Path directory = site.resolve(entriesPath).resolve(id);
    return readOne(directory, id, receiptEntries(directory, id), bytes);
  }

  /// A missing identity prevents ruling out a competitor, just as a malformed identity does.
  private byte[] scopedReceiptBytes(String id) throws EngineIoException {
    String shown = entriesPath + "/" + id + "/" + ReceiptFiles.RECEIPT;
    try {
      return readFile(site.resolve(shown), shown);
    } catch (EngineIoException unreadable) {
      if (unreadable.getCause() instanceof NoSuchFileException) {
        throw new Abort(ReceiptReading.refusal(Cause.WRONG_FILES, shown + " is missing"));
      }
      throw unreadable;
    }
  }

  /// The header of the request accepted by the pair rules. Unit sizes were needed only there.
  record ReversalHeader(String dimension, Map<String, Mask> masks, Purpose purpose) {}

  /// Checks just this association. Its position budget must be checked before indexing either side.
  Optional<ReversalHeader> checkReversalPair(ReversalPair pair, long positions)
      throws EngineIoException {
    StoredReceipt reversal = pair.reversal();
    // A valid reversal accounts for the whole apply, so the budget also bounds the index.
    if (pair.original().request().cellCount() != positions) {
      throw new Abort(
          ReceiptReading.disagreement(reversal.id(), "does not account for every original cell"));
    }

    var requests = new ReversalRequests(reversal.id());
    CrossReceiptRules.against(reversal, pair.original(), requests, _ -> pair.rollbackOrder())
        .ifPresent(broken -> {
          throw new Abort(broken);
        });
    return Optional.ofNullable(requests.header);
  }

  /// Captures the checked reversal header on its existing cross-receipt walk. Comparison opens a
  /// fresh fingerprint-checked stream for the same request, so no pair leaves its bytes here.
  private final class ReversalRequests implements CrossReceiptRules.Requests {
    private final String reversal;
    private @Nullable ReversalHeader header;

    ReversalRequests(String reversal) {
      this.reversal = reversal;
    }

    @Override
    public CellSource of(StoredReceipt receipt) throws EngineIoException {
      CellSource source = cells(receipt);
      if (!receipt.id().equals(reversal)) {
        return source;
      }
      return visitor -> {
        var outline = source.walk(visitor);
        header = new ReversalHeader(outline.dimension(), outline.masks(), outline.purpose());
        return outline;
      };
    }
  }

  /// Reads one receipt directory, carrying its path to every failure source.
  private StoredReceipt readOne(Path directory, String name) throws EngineIoException {
    Set<String> present = receiptEntries(directory, name);
    byte[] receipt =
        readFile(
            directory.resolve(ReceiptFiles.RECEIPT), entriesPath + "/" + name + "/receipt.json");
    return readOne(directory, name, present, receipt);
  }

  /// Checks the allowed file names. Validation of the request's presence needs the declaration in
  /// `receipt.json`.
  private Set<String> receiptEntries(Path directory, String name) throws EngineIoException {
    String shown = entriesPath + "/" + name;
    List<String> present = entries(directory);
    boolean shared = layout != null && layout.features().contains(WorldFormat.SHARED_CLAIMS);
    boolean allowsClaims = layout != null && shared && !imported(layout, name);
    if (shared && !present.contains(ReceiptFiles.RECEIPT)) {
      throw new Abort(
          new Refusal(
              Cause.WRONG_FILES, "is missing", Optional.of(shown + "/" + ReceiptFiles.RECEIPT)));
    }
    boolean expected =
        present.contains(ReceiptFiles.RECEIPT)
            && present.stream()
                .allMatch(file ->
                    file.equals(ReceiptFiles.RECEIPT)
                        || file.equals(ReceiptFiles.REQUEST)
                        || file.equals(REVIEW)
                        || (allowsClaims && file.equals(CLAIMS)));
    if (!expected) {
      throw new Abort(
          ReceiptReading.refusal(
              Cause.WRONG_FILES,
              shown
                  + " does not hold receipt.json, request.json when it sends one, and no other file"));
    }
    if (shared) {
      for (var file : present) {
        if (!Files.isRegularFile(directory.resolve(file), LinkOption.NOFOLLOW_LINKS))
          throw new Abort(
              ReceiptReading.refusal(
                  Cause.WRONG_FILES, shown + "/" + file + " is not a regular file"));
      }
    }
    return Set.copyOf(present);
  }

  /// Checks that the request belongs to exactly the receipt bytes supplied by the caller.
  private StoredReceipt readOne(Path directory, String name, Set<String> present, byte[] receipt)
      throws EngineIoException {
    String shown = entriesPath + "/" + name;
    Optional<byte[]> request =
        present.contains(ReceiptFiles.REQUEST)
            ? Optional.of(
                readFile(directory.resolve(ReceiptFiles.REQUEST), shown + "/request.json"))
            : Optional.empty();

    var checked =
        ReceiptFiles.read(
            name,
            receipt,
            new ReceiptFiles.RequestBytes(request),
            new ReceiptReading.Context(shown + ": ", layout, name));
    checkClaims(name, present, checked);
    return checked;
  }

  /// A claim file requires a matching declaration, including for failed proposals.
  private void checkClaims(String name, Set<String> present, ReceiptIdentity checked) {
    if (present.contains(CLAIMS)
        != checked.claimEntry().flatMap(StoredReceipt.ClaimEntry::fingerprint).isPresent()) {
      var path = entriesPath + "/" + name + "/claims.json";
      throw new Abort(
          new Refusal(
              Cause.WRONG_FILES, path + " must match the receipt declaration", Optional.of(path)));
    }
  }

  /// Checks for `review.json` by name. A live apply keeps its inspection record here so rollback
  /// can detect it without reading the review.
  public boolean holdsReview(StoredReceipt receipt) throws EngineIoException {
    return entries(site.resolve(entriesPath).resolve(receipt.id())).contains(REVIEW);
  }

  /// Durably prepares an apply receipt before submission. The caller must have read a valid store.
  /// Supply the plan's confirm chunks once each in `cx`, then `cz` order. This overload records
  /// plain reverse rollback order, which is suitable for requests without liquids.
  public StoredReceipt prepare(
      String planId,
      String server,
      List<StoredReceipt.ConfirmChunk> confirmChunks,
      RequestBuilder builder)
      throws EngineIoException {
    return prepare(
        new ApplyInputs(planId, server, confirmChunks, List.of(), List.of(), Optional.empty()),
        builder);
  }

  /// The plan and its receipt's server, chunks, supports and the order a rollback sends the units.
  ///
  /// @param rollbackOrder the zero-based request unit indices in undo order. An empty value selects
  ///   plain reverse order, suitable for requests without liquids.
  /// @param runningWater whether the owner of a position admits running water
  public record ApplyInputs(
      String planId,
      String server,
      List<StoredReceipt.ConfirmChunk> confirmChunks,
      List<StoredReceipt.ConfirmChunk> releaseChunks,
      List<Position> supports,
      Optional<List<Integer>> rollbackOrder,
      Predicate<Position> runningWater) {
    /// An apply without marked air writes.
    public ApplyInputs(
        String planId,
        String server,
        List<StoredReceipt.ConfirmChunk> confirmChunks,
        List<StoredReceipt.ConfirmChunk> releaseChunks,
        List<Position> supports,
        Optional<List<Integer>> rollbackOrder) {
      this(planId, server, confirmChunks, releaseChunks, supports, rollbackOrder, _ -> false);
    }

    /// Copies the chunks, the supports and the order.
    public ApplyInputs {
      confirmChunks = List.copyOf(confirmChunks);
      releaseChunks = List.copyOf(releaseChunks);
      supports = List.copyOf(supports);
      rollbackOrder = rollbackOrder.map(List::copyOf);
    }
  }

  /// The plan and its index-only receipt's server, dimension and chunks.
  public record IndexOnlyInputs(
      String planId,
      String server,
      String dimension,
      List<StoredReceipt.ConfirmChunk> confirmChunks,
      List<StoredReceipt.ConfirmChunk> releaseChunks) {
    public IndexOnlyInputs {
      confirmChunks = List.copyOf(confirmChunks);
      releaseChunks = List.copyOf(releaseChunks);
    }
  }

  /// Prepares an apply receipt with its support positions and release chunks. The caller lists each
  /// support outside the request once, in y, z, then x order, and supplies the chunks that held the
  /// ownership records retired by releases.
  public StoredReceipt prepare(ApplyInputs inputs, RequestBuilder builder)
      throws EngineIoException {
    return prepareSent(
        new SentPreparation(
            new StoredReceipt.Kind.Apply(
                inputs.confirmChunks(), OptionalInt.empty(), inputs.releaseChunks()),
            inputs.supports(),
            inputs.rollbackOrder(),
            inputs.planId(),
            inputs.server(),
            new Review(Optional.empty()),
            inputs.runningWater(),
            builder));
  }

  /// Writes the next receipt of the store as `prepare` does, for stage `stage` of a plan made with
  /// `--stage`, which the receipt keeps as `stage`. `confirmChunks`, `releaseChunks` and `supports`
  /// are those of the stage's request alone, and `review` is the record of a live apply's gate,
  /// which each stage's receipt keeps.
  public StoredReceipt prepareStage(
      ApplyInputs inputs, int stage, Review review, RequestBuilder builder)
      throws EngineIoException {
    return prepareSent(
        new SentPreparation(
            new StoredReceipt.Kind.Apply(
                inputs.confirmChunks(), OptionalInt.of(stage), inputs.releaseChunks()),
            inputs.supports(),
            inputs.rollbackOrder(),
            inputs.planId(),
            inputs.server(),
            review,
            inputs.runningWater(),
            builder));
  }

  /// Writes the next receipt of the store as `prepare` does, for a live apply: the receipt's
  /// directory also holds `review.json` with the bytes of the inspection record the live gate read,
  /// written before the directory moves into the store.
  public StoredReceipt prepareLive(ApplyInputs inputs, byte[] review, RequestBuilder builder)
      throws EngineIoException {
    return prepareSent(
        new SentPreparation(
            new StoredReceipt.Kind.Apply(
                inputs.confirmChunks(), OptionalInt.empty(), inputs.releaseChunks()),
            inputs.supports(),
            inputs.rollbackOrder(),
            inputs.planId(),
            inputs.server(),
            new Review(Optional.of(review)),
            inputs.runningWater(),
            builder));
  }

  /// Writes the next receipt of the store as an index-only receipt, in the state `prepared`, the
  /// same way `prepare` does but with no `request.json`: it sends no transaction, so the receipt
  /// names the `dimension` of its chunks instead. `confirmChunks` and `releaseChunks` are those of
  /// the plan, and `review` is the record of a live apply's gate.
  public StoredReceipt prepareIndexOnly(IndexOnlyInputs inputs, Review review)
      throws EngineIoException {
    return store(
        new StoredReceipt(
            nextId(),
            new StoredReceipt.Kind.Apply(
                inputs.confirmChunks(), OptionalInt.empty(), inputs.releaseChunks()),
            inputs.planId(),
            inputs.server(),
            new StoredReceipt.Request.Unsent(inputs.dimension()),
            new StoredReceipt.Status.Prepared(),
            Optional.empty()),
        new ReceiptFiles.RequestBytes(Optional.empty()),
        ReceiptFiles.Unkept.NONE,
        review);
  }

  /// Allocate the source ID under the world lock before serializing the companion that names it.
  public StoredReceipt prepareShared(
      IndexOnlyInputs inputs, Review review, Function<String, byte[]> evidence)
      throws EngineIoException {
    var world = sharedWorld(inputs.dimension());
    var id = nextId();
    var claims = evidence.apply(id);
    var receipt =
        new StoredReceipt(
            id,
            new StoredReceipt.Kind.Apply(
                inputs.confirmChunks(), OptionalInt.empty(), inputs.releaseChunks()),
            inputs.planId(),
            inputs.server(),
            new StoredReceipt.Request.Unsent(world.dimension()),
            new StoredReceipt.Status.Prepared(),
            Optional.empty(),
            Optional.of(claimEntry(world, claims)));
    return storeShared(
        world,
        receipt,
        new ReceiptFiles.RequestBytes(Optional.empty()),
        ReceiptFiles.Unkept.NONE,
        review,
        claims);
  }

  /// An offline inverse belongs to the recorded apply, even when a sibling opens the world.
  public StoredReceipt prepareSharedInverse(StoredReceipt target, byte[] claims)
      throws EngineIoException {
    if (!target.indexOnly()) throw new IllegalArgumentException("Expected an index-only apply.");
    return prepareSharedUnsent(target, RollbackExtras.NONE, claims);
  }

  /// The live read may leave every unit. The remaining claim changes still need a decision.
  public StoredReceipt prepareSharedUnsent(
      StoredReceipt target, RollbackExtras extras, byte[] claims) throws EngineIoException {
    var world = sharedInverseWorld(target);
    if (extras.left().size() != target.request().cellCount()) {
      throw new IllegalArgumentException("Expected every request cell to stay.");
    }
    var receipt =
        new StoredReceipt(
            nextId(),
            new StoredReceipt.Kind.Rollback(target.id(), extras.left()),
            target.planId(),
            target.server(),
            new StoredReceipt.Request.Unsent(walk(target, _ -> {}).dimension()),
            new StoredReceipt.Status.Prepared(),
            Optional.empty(),
            Optional.of(inverseEntry(target, claims)));
    return storeShared(
        world,
        receipt,
        new ReceiptFiles.RequestBytes(Optional.empty()),
        ReceiptFiles.Unkept.NONE,
        extras.review(),
        claims);
  }

  /// Only an indexed apply with its recorded companion can supply a shared inverse.
  private OpenedWorld sharedInverseWorld(StoredReceipt target) throws EngineIoException {
    if (!(layout instanceof OpenedWorld world)
        || !(target.kind() instanceof StoredReceipt.Kind.Apply)
        || !(target.status() instanceof StoredReceipt.Status.Done)
        || target.indexAfter().isEmpty()
        || target.claimEntry().flatMap(StoredReceipt.ClaimEntry::fingerprint).isEmpty()) {
      throw new IllegalArgumentException("Expected an indexed shared apply.");
    }
    OpenedWorld.requireSharedPublication(world);
    return world;
  }

  private static StoredReceipt.ClaimEntry inverseEntry(StoredReceipt target, byte[] claims) {
    return new StoredReceipt.ClaimEntry(
        target.claimEntry().orElseThrow().assembly(), Optional.of(Fingerprint.of(claims).text()));
  }

  /// Only the acting assembly can prepare evidence in its own dimension.
  private OpenedWorld sharedWorld(String dimension) throws EngineIoException {
    if (!(layout instanceof OpenedWorld world) || !world.dimension().equals(dimension))
      throw new IllegalArgumentException("Expected a shared world.");
    OpenedWorld.requireSharedPublication(world);
    return world;
  }

  private static StoredReceipt.ClaimEntry claimEntry(OpenedWorld world, byte[] claims) {
    return new StoredReceipt.ClaimEntry(
        world.assembly(), Optional.of(Fingerprint.of(claims).text()));
  }

  /// Check the actual serialized files before publishing any part of the receipt.
  private StoredReceipt storeShared(
      OpenedWorld world,
      StoredReceipt receipt,
      ReceiptFiles.RequestBytes request,
      ReceiptFiles.Unkept unkept,
      Review review,
      byte[] claims)
      throws EngineIoException {
    var id = receipt.id();
    var bytes =
        ReceiptFiles.receiptBytes(receipt, unkept.withVersion(ReceiptVersion.current()), world);
    var context = new ReceiptReading.Context(entriesPath + "/" + id + "/", world, id);
    try {
      ReceiptFiles.read(id, bytes, request, context);
    } catch (Abort invalid) {
      throw new EngineIoException(
          entriesPath, "preparing a shared receipt", new IOException(invalid.refusal().reason()));
    }
    return store(receipt, request, unkept, review, claims);
  }

  /// Allocate one ID for the transaction key and every newly introduced claim source.
  public StoredReceipt prepareSharedWrite(
      ApplyInputs inputs,
      OptionalInt stage,
      Review review,
      RequestBuilder builder,
      Function<String, byte[]> evidence)
      throws EngineIoException {
    var preparation =
        new SentPreparation(
            new StoredReceipt.Kind.Apply(inputs.confirmChunks(), stage, inputs.releaseChunks()),
            inputs.supports(),
            inputs.rollbackOrder(),
            inputs.planId(),
            inputs.server(),
            review,
            inputs.runningWater(),
            builder);
    var id = nextId();
    var request = builder.build(id);
    var world = sharedWorld(request.dimension());
    var claims = evidence.apply(id);
    var bytes = request.toBytes();
    var receipt = sentReceipt(preparation, id, request, bytes, claimEntry(world, claims));
    return storeShared(
        world,
        receipt,
        new ReceiptFiles.RequestBytes(Optional.of(bytes)),
        metadata(preparation, request),
        review,
        claims);
  }

  /// Bind the decision across receipt states, excluding the informational release label.
  public String preparedFingerprint(StoredReceipt receipt) throws EngineIoException {
    var read = CanonicalJson.read(receiptBytes(receipt));
    if (!(read instanceof ReadResult.Accepted(var value))
        || !(value instanceof JsonObject object)) {
      throw noLongerValid(receipt);
    }
    var fields = new LinkedHashMap<>(object.members());
    fields.remove("index");
    fields.remove("result");
    fields.remove(ReceiptFiles.VERSION);
    fields.put("state", new JsonString("prepared"));
    return Fingerprint.of(CanonicalJson.write(new JsonObject(fields))).text();
  }

  /// Durably prepares the inverse of a done apply receipt. It uses the recorded undo order or plain
  /// reverse order for an older receipt, with `posts` added to the request masks as a server that
  /// takes no `predicted` reads them. The request expires after `notAfterTick`. The caller must
  /// check for competing rollbacks.
  public StoredReceipt prepareRollback(
      StoredReceipt applied, String server, long notAfterTick, Map<String, String> posts)
      throws EngineIoException {
    return prepareRollback(applied, server, notAfterTick, posts, RollbackExtras.NONE);
  }

  /// Writes the rollback of `applied` as the overload without `extras` does, without the units that
  /// hold the cells `extras` leaves and with the inspection record `extras` holds.
  public StoredReceipt prepareRollback(
      StoredReceipt applied,
      String server,
      long notAfterTick,
      Map<String, String> posts,
      RollbackExtras extras)
      throws EngineIoException {
    return prepareRollback(
        applied,
        server,
        notAfterTick,
        posts,
        Map.of(),
        RequestMasks.Form.WITHOUT_PREDICTED,
        extras);
  }

  /// Writes the rollback of `applied` as the overload without `corners` does, with the corner
  /// property that `corners` gives a block. A [RequestMasks.Form#PREDICTING] server is given each
  /// post and corner property as predicted. To any other, the corner property is masked only where
  /// no cell the rollback sends writes a block over the same block.
  public StoredReceipt prepareRollback(
      StoredReceipt applied,
      String server,
      long notAfterTick,
      Map<String, String> posts,
      Map<String, String> corners,
      RequestMasks.Form form,
      RollbackExtras extras)
      throws EngineIoException {
    return rollbackWithin(
            applied, server, notAfterTick, posts, corners, form, extras, Integer.MAX_VALUE)
        .orElseThrow()
        .publish();
  }

  /// A sized inverse waiting for the caller to choose the units it will send. Publish under the
  /// same index lock that assigned its receipt id.
  @FunctionalInterface
  public interface PendingRollback {
    /// Publishes the prepared receipt with the bytes that passed the size check.
    StoredReceipt publish() throws EngineIoException;
  }

  /// Tries the actual inverse for the next receipt id, including masks and omitted units. If the
  /// body would be too large, no receipt has been published and a caller may choose an exact
  /// inverse instead.
  public Optional<PendingRollback> rollbackWithin(
      StoredReceipt applied,
      String server,
      long notAfterTick,
      Map<String, String> posts,
      Map<String, String> corners,
      RequestMasks.Form form,
      RollbackExtras extras,
      int limit)
      throws EngineIoException {
    return rollbackWithin(applied, server, notAfterTick, posts, corners, form, extras, limit, null);
  }

  /// Stage the exact reversed companion with the sized request under the same receipt ID.
  public Optional<PendingRollback> rollbackWithin(
      StoredReceipt applied,
      String server,
      long notAfterTick,
      Map<String, String> posts,
      Map<String, String> corners,
      RequestMasks.Form form,
      RollbackExtras extras,
      int limit,
      byte @Nullable [] claims)
      throws EngineIoException {
    requireDoneApply(applied);

    TransactionRequest appliedRequest = request(applied);
    List<Integer> order =
        rollbackOrder(applied)
            .orElseGet(() -> RollbackRequest.plainReverse(appliedRequest.units().size()));
    Set<Position> left = extras.positions();

    var preparation =
        new SentPreparation(
            new StoredReceipt.Kind.Rollback(applied.id(), extras.left()),
            List.of(),
            Optional.empty(),
            applied.planId(),
            server,
            extras.review(),
            extras.restored()::contains,
            id ->
                RollbackRequest.of(
                    new RollbackRequest.Input(
                        applied,
                        appliedRequest,
                        id,
                        notAfterTick,
                        posts,
                        corners,
                        form,
                        left,
                        extras.expectations(),
                        extras.runningWater(),
                        order)));
    String id = nextId();
    TransactionRequest inverse = preparation.builder().build(id);
    var bytes = inverse.bytesWithin(limit);
    if (bytes.isEmpty()) {
      return Optional.empty();
    }
    var requestBytes = bytes.orElseThrow();
    if (claims == null) {
      return Optional.of(() -> prepareSent(preparation, id, inverse, requestBytes));
    }
    var world = sharedInverseWorld(applied);
    if (!applied.server().equals(server)) throw new IllegalArgumentException("Wrong server.");
    var receipt =
        sentReceipt(preparation, id, inverse, requestBytes, inverseEntry(applied, claims));
    return Optional.of(() ->
        storeShared(
            world,
            receipt,
            new ReceiptFiles.RequestBytes(Optional.of(requestBytes)),
            metadata(preparation, inverse),
            preparation.review(),
            claims));
  }

  /// Prepares a rollback with no transaction. It records the selected server and the original
  /// apply's dimension. The original must be a done apply, and the caller must account for every
  /// cell in its request through `extras` if it sent one.
  public StoredReceipt prepareUnsentRollback(
      StoredReceipt applied, String server, RollbackExtras extras) throws EngineIoException {
    requireDoneApply(applied);

    String dimension =
        switch (applied.request()) {
          case StoredReceipt.Request.Unsent unsent -> unsent.dimension();
          case StoredReceipt.Request.Sent _ -> walk(applied, _ -> {}).dimension();
        };

    return store(
        new StoredReceipt(
            nextId(),
            new StoredReceipt.Kind.Rollback(applied.id(), extras.left()),
            applied.planId(),
            server,
            new StoredReceipt.Request.Unsent(dimension),
            new StoredReceipt.Status.Prepared(),
            Optional.empty()),
        new ReceiptFiles.RequestBytes(Optional.empty()),
        ReceiptFiles.Unkept.NONE,
        extras.review());
  }

  /// The masks a live rollback finds the changed cells by: the request's, with the post property of
  /// each block in `posts` added to that block's mask. The request it then sends ignores what these
  /// do, and may ignore a corner property too, so no cell found unchanged fails the mod's
  /// expectation for a property that only the judgment ignored. The one exception is a predicted
  /// property of the receipt that goes to a server that takes no `predicted` in a request that
  /// writes the block over itself.
  public static Map<String, Mask> judgingMasks(
      TransactionRequest request, Map<String, String> posts) {
    return RollbackRequest.withAdded(request.masks(), posts);
  }

  /// Faults on a receipt that is not a done apply receipt, which no rollback may name.
  private static void requireDoneApply(StoredReceipt applied) {
    if (!(applied.kind() instanceof StoredReceipt.Kind.Apply)
        || !(applied.status() instanceof StoredReceipt.Status.Done)) {
      throw new EngineFault(
          "rollback-names-a-done-apply-receipt",
          applied.id() + " is not a done apply receipt, so a rollback cannot name it");
    }
  }

  /// Writes the next receipt of the store, of the kind, in the state `prepared`, with the request
  /// the builder makes for its id, the supports and the rollback order of an apply and the review
  /// when there is one.
  private StoredReceipt prepareSent(SentPreparation preparation) throws EngineIoException {
    String id = nextId();
    TransactionRequest request = preparation.builder().build(id);
    return prepareSent(preparation, id, request, request.toBytes());
  }

  /// Publishes exactly the bytes whose size and identity were checked before this call.
  private StoredReceipt prepareSent(
      SentPreparation preparation, String id, TransactionRequest request, byte[] requestBytes)
      throws EngineIoException {
    return store(
        sentReceipt(preparation, id, request, requestBytes, null),
        new ReceiptFiles.RequestBytes(Optional.of(requestBytes)),
        metadata(preparation, request),
        preparation.review());
  }

  /// Bind the original bytes and water permissions to the same apply or inverse.
  private static StoredReceipt sentReceipt(
      SentPreparation preparation,
      String id,
      TransactionRequest request,
      byte[] requestBytes,
      StoredReceipt.@Nullable ClaimEntry entry) {
    return new StoredReceipt(
        id,
        preparation.kind(),
        preparation.planId(),
        preparation.server(),
        StoredReceipt.Request.Sent.of(
            request,
            ReceiptFiles.fingerprint(requestBytes),
            WaterWrites.of(request.units(), preparation.runningWater())),
        new StoredReceipt.Status.Prepared(),
        Optional.empty(),
        Optional.ofNullable(entry));
  }

  private static ReceiptFiles.Unkept metadata(
      SentPreparation preparation, TransactionRequest request) {
    return new ReceiptFiles.Unkept(preparation.supports(), rollbackOrderOf(preparation, request));
  }

  /// The `rollback_order` an apply receipt keeps, which is the order given or plain reverse order,
  /// and none for a rollback receipt. An order that is not every position of the request's units
  /// once is a fault, since the reader would refuse the receipt that keeps it.
  private static Optional<List<Integer>> rollbackOrderOf(
      SentPreparation preparation, TransactionRequest request) {
    if (!(preparation.kind() instanceof StoredReceipt.Kind.Apply)) {
      return Optional.empty();
    }

    int units = request.units().size();
    List<Integer> order =
        preparation.rollbackOrder().orElseGet(() -> RollbackRequest.plainReverse(units));
    if (order.size() != units
        || order.stream().distinct().count() != units
        || order.stream().anyMatch(position -> position < 0 || position >= units)) {
      throw new EngineFault(
          "rollback-order-is-a-permutation",
          "the rollback order is not every position of the request's " + units + " units once");
    }

    return Optional.of(order);
  }

  /// The id of the next receipt, the number after the store's count of receipts.
  private String nextId() throws EngineIoException {
    Path receipts = site.resolve(entriesPath);
    if (layout == null) return idOf(Files.exists(receipts) ? entries(receipts).size() + 1 : 1);
    List<String> names = names(receipts);
    if (names.isEmpty()) return idOf(1);
    String last = names.getLast();
    if (!ReceiptFiles.ID.matcher(last).matches() || last.equals("r-999999999999")) {
      throw new EngineIoException(
          entriesPath,
          "allocating a receipt",
          new IOException("Invalid or exhausted receipt sequence"));
    }
    return String.format(Locale.ROOT, "r-%012d", Long.parseLong(last.substring(2)) + 1);
  }

  /// Publishes a complete receipt directory, then forces the directory entries. A sync failure
  /// after the move can leave a visible receipt even though preparation throws.
  private StoredReceipt store(
      StoredReceipt receipt,
      ReceiptFiles.RequestBytes requestBytes,
      ReceiptFiles.Unkept unkept,
      Review review)
      throws EngineIoException {
    return store(receipt, requestBytes, unkept, review, null);
  }

  /// Install the companion inside the same directory move as its prepared receipt.
  private StoredReceipt store(
      StoredReceipt receipt,
      ReceiptFiles.RequestBytes requestBytes,
      ReceiptFiles.Unkept unkept,
      Review review,
      byte @Nullable [] claims)
      throws EngineIoException {
    Path receipts = site.resolve(entriesPath);
    boolean firstReceipt = !Files.exists(receipts);
    String id = receipt.id();
    Path directory = receipts.resolve(id);
    String shown = entriesPath + "/" + id;
    if (layout != null
        && receipt.kind() instanceof StoredReceipt.Kind.Apply
        && PlanPaths.imported(layout, receipt.planId())) {
      throw new EngineIoException(
          shown, "preparing the receipt", new IOException("Cannot apply an imported plan"));
    }
    Path temporary = files.scratchDirectory(shown);

    try {
      if (requestBytes.bytes().isPresent()) {
        files.place(temporary, ReceiptFiles.REQUEST, requestBytes.bytes().get(), shown);
      }
      if (claims != null) files.place(temporary, CLAIMS, claims, shown);
      files.place(
          temporary,
          ReceiptFiles.RECEIPT,
          ReceiptFiles.receiptBytes(
              receipt,
              layout == null ? unkept : unkept.withVersion(ReceiptVersion.current()),
              layout),
          shown);
      if (review.bytes().isPresent()) {
        files.place(temporary, REVIEW, review.bytes().get(), shown);
      }

      ReceiptDirectory.moveIntoStore(temporary, receipts, directory, shown);
    } catch (EngineIoException e) {
      ReceiptDirectory.discard(temporary.resolve(ReceiptFiles.REQUEST), e);
      if (claims != null) ReceiptDirectory.discard(temporary.resolve(CLAIMS), e);
      ReceiptDirectory.discard(temporary.resolve(ReceiptFiles.RECEIPT), e);
      ReceiptDirectory.discard(temporary.resolve(REVIEW), e);
      ReceiptDirectory.discard(temporary, e);
      throw e;
    }

    ReceiptDirectory.syncDirectory(receipts, entriesPath);
    if (firstReceipt) {
      var world = layout;
      if (world != null) {
        ReceiptDirectory.syncDirectory(
            world.store().resolve("history"), world.store().getFileName() + "/history");
        ReceiptDirectory.syncDirectory(world.store(), world.store().getFileName().toString());
      }
      // The site's own entry for `receipts/` is new, and without this a stop after the request is
      // sent can lose the whole store while the transaction ran.
      ReceiptDirectory.syncDirectory(site, ".");
    }

    return receipt;
  }

  /// The bytes of the `request.json` that `prepare` stored for the receipt, which are the bytes the
  /// request is sent as.
  public byte[] requestBytes(StoredReceipt receipt) throws EngineIoException {
    if (receipt.indexOnly()) {
      throw new EngineFault(
          "index-only-receipt-has-no-request",
          receipt.id() + " sends no transaction, so it has no request.json");
    }

    String shown = entriesPath + "/" + receipt.id() + "/" + ReceiptFiles.REQUEST;
    return readFile(
        site.resolve(entriesPath).resolve(receipt.id()).resolve(ReceiptFiles.REQUEST), shown);
  }

  /// Loads the full request after checking its fingerprint. Use [#cells] to visit cells one at a
  /// time when the full request model is unnecessary.
  public TransactionRequest request(StoredReceipt receipt) throws EngineIoException {
    byte[] bytes = unchangedBytes(receipt);

    return switch (TransactionRequest.read(bytes)) {
      case Parsed.Accepted<TransactionRequest> accepted -> accepted.value();
      case Parsed.Invalid<TransactionRequest> _ -> throw noLongerValid(receipt);
    };
  }

  /// Captures fingerprint-checked request bytes. Each walk parses them cell by cell and returns the
  /// outline after validation. The source retains the bytes for subsequent walks.
  public CellSource cells(StoredReceipt receipt) throws EngineIoException {
    byte[] bytes = unchangedBytes(receipt);

    return consumer ->
        switch (TransactionRequest.scan(bytes, consumer)) {
          case Parsed.Accepted<TransactionRequest.Outline> accepted -> accepted.value();
          case Parsed.Invalid<TransactionRequest.Outline> _ -> throw noLongerValid(receipt);
        };
  }

  /// Gives each cell of the receipt's request to the consumer, as [#cells] does, and says which
  /// dimension they are in and which masks the request has. A receipt that sends no transaction has
  /// no cells and no masks, and names its dimension itself.
  public Walked walk(StoredReceipt receipt, Consumer<Cell> cells) throws EngineIoException {
    return switch (receipt.request()) {
      case StoredReceipt.Request.Unsent unsent -> new Walked(unsent.dimension(), Map.of());
      case StoredReceipt.Request.Sent _ -> {
        TransactionRequest.Outline outline = cells(receipt).walk(cells);
        yield new Walked(outline.dimension(), outline.masks());
      }
    };
  }

  /// Whether the request has a cell at one of the positions in the given dimension. A sent request
  /// is fingerprinted and validated in full even when a match is already known.
  public boolean hasCellIn(StoredReceipt receipt, String dimension, Set<Position> positions)
      throws EngineIoException {
    if (receipt.request() instanceof StoredReceipt.Request.Unsent) {
      return false;
    }

    byte[] bytes = unchangedBytes(receipt);

    return switch (TransactionRequest.scan(
        bytes, false, (found, cell) -> found || positions.contains(cell.at()))) {
      case Parsed.Accepted<TransactionRequest.Scanned<Boolean>> accepted ->
          accepted.value().result() && accepted.value().outline().dimension().equals(dimension);
      case Parsed.Invalid<TransactionRequest.Scanned<Boolean>> _ -> throw noLongerValid(receipt);
    };
  }

  /// Checks that the request still matches the accepted receipt before using its contents. A
  /// fingerprint mismatch is an [EngineFault].
  private byte[] unchangedBytes(StoredReceipt receipt) throws EngineIoException {
    byte[] bytes = requestBytes(receipt);

    if (!ReceiptFiles.fingerprint(bytes).equals(receipt.requestFingerprint())) {
      throw new EngineFault(
          "receipt-request-unchanged-since-read",
          shown(receipt) + " is no longer the request that the reader fingerprinted");
    }

    return bytes;
  }

  private EngineFault noLongerValid(StoredReceipt receipt) {
    return new EngineFault(
        "receipt-request-was-read-valid",
        shown(receipt) + " no longer holds a transaction request that the reader accepted");
  }

  private String shown(StoredReceipt receipt) {
    return entriesPath + "/" + receipt.id() + "/" + ReceiptFiles.REQUEST;
  }

  /// Whether any `supports` of the receipt is one of the positions. A receipt holds none in memory,
  /// so that the memory of reading the store follows no count of them: they are read from
  /// `receipt.json` here, one at a time, and none is kept. A rollback receipt has none.
  public boolean hasSupportIn(StoredReceipt receipt, Set<Position> positions)
      throws EngineIoException {
    var found = new AtomicBoolean();
    supports(
        receipt,
        at -> {
          if (positions.contains(at)) {
            found.set(true);
          }
        });

    return found.get();
  }

  /// Visits only the supports recorded by the checked receipt, in their original order.
  public void supports(StoredReceipt receipt, Consumer<Position> visitor) throws EngineIoException {
    ReceiptFiles.supports(receiptBytes(receipt), visitor);
  }

  /// The metadata reader has checked the support list independently of the request.
  public void supports(ReceiptMetadata receipt, Consumer<Position> visitor)
      throws EngineIoException {
    ReceiptFiles.supports(receiptBytes(receipt), visitor);
  }

  /// Durably records a prepared receipt as `done` or `failed`. Local completion and unanswered
  /// failures may have no server result. Index completion is recorded separately.
  public StoredReceipt complete(StoredReceipt prepared, StoredReceipt.Status ended)
      throws EngineIoException {
    boolean allowed =
        prepared.status() instanceof StoredReceipt.Status.Prepared
            && (ended instanceof StoredReceipt.Status.Done
                || ended instanceof StoredReceipt.Status.Failed
                || ended instanceof StoredReceipt.Status.FailedUnanswered);
    if (!allowed) {
      throw new EngineFault(
          "receipt-state-moves-as-the-contract-allows",
          "a receipt moves from prepared to done or failed, not from "
              + prepared.status().text()
              + " to "
              + ended.text());
    }

    return rewrite(prepared.withStatus(ended), prepared);
  }

  /// Durably marks an apply receipt `rolled_back` while preserving its original result. Both
  /// receipts must be `done`, and the rollback must name this apply. The ownership change is
  /// recorded separately.
  public StoredReceipt markRolledBack(StoredReceipt applied, StoredReceipt rollback)
      throws EngineIoException {
    boolean allowed =
        applied.status() instanceof StoredReceipt.Status.Done
            && rollback.status() instanceof StoredReceipt.Status.Done
            && rollback.kind() instanceof StoredReceipt.Kind.Rollback named
            && named.rollsBack().equals(applied.id());
    if (!allowed) {
      throw new EngineFault(
          "receipt-state-moves-as-the-contract-allows",
          applied.id()
              + " moves to rolled_back only from done, and only for a done rollback that names it");
    }

    var done = (StoredReceipt.Status.Done) applied.status();
    if (layout != null && imported(layout, applied.id())) {
      return applied.withStatus(new StoredReceipt.Status.RolledBack(done.result()));
    }
    return rewrite(applied.withStatus(new StoredReceipt.Status.RolledBack(done.result())), applied);
  }

  /// Records the manifest fingerprint once the caller has made the ownership change durable. A
  /// matching fingerprint makes replay a no-op. An existing different fingerprint is an
  /// [EngineFault]. A new fingerprint can be added only to a `done` or `rolled_back` receipt.
  public StoredReceipt markIndexed(StoredReceipt receipt, String after) throws EngineIoException {
    if (receipt.indexAfter().equals(Optional.of(after))) {
      return receipt;
    }

    boolean allowed =
        receipt.indexAfter().isEmpty()
            && (receipt.status() instanceof StoredReceipt.Status.Done
                || receipt.status() instanceof StoredReceipt.Status.RolledBack);
    if (!allowed) {
      throw new EngineFault(
          "receipt-gains-index-once",
          receipt.id() + " gains index only once, and only when done or rolled_back");
    }

    return rewrite(receipt.withIndexAfter(after), receipt);
  }

  /// Reloads supports and rollback order from disk so the atomic metadata replacement preserves
  /// fields the in-memory receipt omits.
  private StoredReceipt rewrite(StoredReceipt changed, StoredReceipt replaced)
      throws EngineIoException {
    String shown = entriesPath + "/" + changed.id();
    if (layout != null && imported(layout, changed.id())) {
      throw new EngineIoException(
          shown, "updating the receipt", new IOException("Imported history is immutable"));
    }
    Path directory = site.resolve(entriesPath).resolve(changed.id());
    ReceiptFiles.Unkept unkept = ReceiptFiles.unkept(receiptBytes(replaced));

    files.place(
        directory, ReceiptFiles.RECEIPT, ReceiptFiles.receiptBytes(changed, unkept, layout), shown);

    return changed;
  }

  /// The order in which a rollback of the apply receipt sends the units of its request, read from
  /// its `receipt.json`, or none for a receipt that has no `rollback_order`.
  Optional<List<Integer>> rollbackOrder(StoredReceipt receipt) throws EngineIoException {
    return ReceiptFiles.rollbackOrder(receiptBytes(receipt));
  }

  /// The bytes of the receipt's `receipt.json` as it is on disk.
  private byte[] receiptBytes(ReceiptIdentity receipt) throws EngineIoException {
    String shown = entriesPath + "/" + receipt.id() + "/" + ReceiptFiles.RECEIPT;
    return readFile(
        site.resolve(entriesPath).resolve(receipt.id()).resolve(ReceiptFiles.RECEIPT), shown);
  }

  /// The release that prepared this entry, or unknown for a receipt without a label.
  public String aeVersion(StoredReceipt receipt) throws EngineIoException {
    return ReceiptFiles.version(receiptBytes(receipt));
  }

  /// The complete checked receipt for a history prefix. Its original bytes may include supports and
  /// undo order that the in-memory receipt deliberately omits.
  public JsonObject prefixReceipt(StoredReceipt receipt) throws EngineIoException {
    if (!(CanonicalJson.read(receiptBytes(receipt))
        instanceof ReadResult.Accepted(JsonObject object))) {
      throw noLongerValid(receipt);
    }
    boolean rolledBack = receipt.status() instanceof StoredReceipt.Status.RolledBack;
    if (!rolledBack && !object.members().containsKey(ReceiptFiles.VERSION)) return object;
    var members = new LinkedHashMap<>(object.members());
    members.remove(ReceiptFiles.VERSION);
    if (rolledBack) members.put("state", new JsonString("done"));
    return new JsonObject(members);
  }

  /// Checks the spelling of a receipt id independently of its position in the sequence.
  public static boolean isReceiptId(String id) {
    return ReceiptFiles.ID.matcher(id).matches();
  }

  /// The id with a sequence number: `r-` and 12 decimal digits.
  public static String idOf(int number) {
    return String.format(Locale.ROOT, "r-%012d", number);
  }

  /// The names of the entries of a directory, in code point order.
  private List<String> entries(Path directory) throws EngineIoException {
    try (Stream<Path> listed = Files.list(directory)) {
      return listed
          .map(entry -> entry.getFileName().toString())
          .sorted(CodePointOrder.INSTANCE)
          .toList();
    } catch (IOException e) {
      throw new EngineIoException(entriesPath, "listing the receipts", e);
    }
  }

  /// The bytes of a file of a receipt, with its path in the site for a failure.
  private static byte[] readFile(Path file, String shown) throws EngineIoException {
    try {
      if (Files.isSymbolicLink(file)) throw new IOException("Linked receipt file");
      return HistoryReads.read(file);
    } catch (IOException e) {
      throw new EngineIoException(shown, "reading the receipt", e);
    }
  }
}

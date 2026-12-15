package org.assemblyengine.engine.receipt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.RestorationComparison.Receipt;
import org.assemblyengine.engine.core.RollbackOutcome;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.CellSource;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.jspecify.annotations.Nullable;

/// The site's receipt store, the directory `receipts/`: it reads the store, allocates the id of the
/// next receipt, writes a receipt before its request is sent, and moves it to the state the mod's
/// answer gives. A rollback receipt is written from the apply receipt it undoes, and that receipt
/// moves to `rolled_back` once the rollback is done. The file mechanics are in [ReceiptDirectory].
///
/// Apply and rollback allocate an id while they hold the index lock. The move of the receipt's
/// directory into the store is a second guard: it checks that the directory is absent and then
/// renames, so it fails on a receipt that holds files but replaces an empty directory created
/// between the two.
///
/// Every write keeps the same order: the receipt's files are written and forced to disk before the
/// receipt becomes visible in the store, and the request is sent only after that. A stop leaves the
/// store either without the receipt or with all its files, and never with a directory that the
/// reader refuses.
public final class ReceiptStore {
  /// The store's directory in the site.
  public static final String RECEIPTS = "receipts";

  private static final String REVIEW = "review.json";

  private final Path site;
  private final ReceiptDirectory files;

  /// The receipt store of the site directory.
  public ReceiptStore(Path site) {
    this.site = site;
    this.files = new ReceiptDirectory(site);
  }

  /// Builds the request of a receipt, given the receipt's id, which its key holds.
  @FunctionalInterface
  public interface RequestBuilder {
    /// The request that the receipt with this id sends.
    TransactionRequest build(String receiptId);
  }

  /// What a walk of a receipt's cells found beside the cells.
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
  public record RollbackExtras(List<RollbackOutcome.LeftCell> left, Review review) {
    private static final RollbackExtras NONE =
        new RollbackExtras(List.of(), new Review(Optional.empty()));

    /// Copies the cells left.
    public RollbackExtras {
      left = List.copyOf(left);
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
      RequestBuilder builder) {
    private SentPreparation {
      supports = List.copyOf(supports);
      rollbackOrder = rollbackOrder.map(List::copyOf);
    }
  }

  /// Reads the store and refuses it exactly when it breaks one of the rules of the receipt reader,
  /// which the refusal names. It needs no plan.
  public Reading<List<StoredReceipt>> read() throws EngineIoException {
    try {
      return new Reading.Accepted<>(readStore());
    } catch (Abort e) {
      return new Reading.Refused<>(e.refusal());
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
  private List<StoredReceipt> readStore() throws EngineIoException {
    Path receipts = site.resolve(RECEIPTS);
    if (!Files.exists(receipts)) {
      return List.of();
    }

    List<String> names = entries(receipts);
    var read = new ArrayList<StoredReceipt>();
    for (int i = 0; i < names.size(); i++) {
      String name = names.get(i);
      checkDirectory(receipts, name, i + 1);
      read.add(readOne(receipts.resolve(name), name));
    }

    CrossReceiptRules.check(read, this::cells, this::rollbackOrder)
        .ifPresent(broken -> {
          throw new Abort(broken);
        });

    return List.copyOf(read);
  }

  /// A receipt's path and sequence number agree before any file inside it can be trusted.
  private static void checkDirectory(Path receipts, String name, int number) {
    if (!Files.isDirectory(receipts.resolve(name)) || !ReceiptFiles.ID.matcher(name).matches()) {
      throw new Abort(
          ReceiptReading.refusal(
              Cause.WRONG_FILES, RECEIPTS + "/" + name + " is not a receipt directory"));
    }

    if (Long.parseLong(name, 2, name.length(), 10) != number) {
      throw new Abort(
          ReceiptReading.refusal(
              Cause.MISNAMED, RECEIPTS + "/" + name + " is not the id " + idOf(number)));
    }
  }

  /// Establishes the receipt identities for a read-only comparison without opening any requests.
  RollbackReceiptScope reversalScope(List<Receipt> claims) throws EngineIoException {
    var scope = new RollbackReceiptScope(claims);
    Path receipts = site.resolve(RECEIPTS);
    List<String> names = Files.exists(receipts) ? entries(receipts) : List.of();
    for (int i = 0; i < names.size(); i++) {
      String name = names.get(i);
      checkDirectory(receipts, name, i + 1);
      scope.scan(name, scopedReceiptBytes(name));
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
    Path directory = site.resolve(RECEIPTS).resolve(id);
    return readOne(directory, id, receiptEntries(directory, id), bytes);
  }

  /// A missing identity prevents ruling out a competitor, just as a malformed identity does.
  private byte[] scopedReceiptBytes(String id) throws EngineIoException {
    String shown = RECEIPTS + "/" + id + "/" + ReceiptFiles.RECEIPT;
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
        readFile(directory.resolve(ReceiptFiles.RECEIPT), RECEIPTS + "/" + name + "/receipt.json");
    return readOne(directory, name, present, receipt);
  }

  /// The request's presence must agree with the receipt. Review bytes are outside this read.
  private static Set<String> receiptEntries(Path directory, String name) throws EngineIoException {
    String shown = RECEIPTS + "/" + name;
    Set<String> present = Set.copyOf(entries(directory));
    // A receipt that sends no transaction has no `request.json`; whether it should have one is
    // decided by `receipt.json`, which names a request or does not.
    boolean expected =
        present.contains(ReceiptFiles.RECEIPT)
            && present.stream()
                .allMatch(file ->
                    file.equals(ReceiptFiles.RECEIPT)
                        || file.equals(ReceiptFiles.REQUEST)
                        || file.equals(REVIEW));
    if (!expected) {
      throw new Abort(
          ReceiptReading.refusal(
              Cause.WRONG_FILES,
              shown
                  + " does not hold receipt.json, request.json when it sends one, and no other file"));
    }
    return present;
  }

  /// Checks that the request belongs to exactly the receipt bytes supplied by the caller.
  private static StoredReceipt readOne(
      Path directory, String name, Set<String> present, byte[] receipt) throws EngineIoException {
    String shown = RECEIPTS + "/" + name;
    Optional<byte[]> request =
        present.contains(ReceiptFiles.REQUEST)
            ? Optional.of(
                readFile(directory.resolve(ReceiptFiles.REQUEST), shown + "/request.json"))
            : Optional.empty();

    return ReceiptFiles.read(
        name,
        receipt,
        new ReceiptFiles.RequestBytes(request),
        new ReceiptReading.Context(shown + ": "));
  }

  /// Whether the receipt's directory holds `review.json`, which only a live apply writes there. The
  /// entry is found by its name, as the reader finds it, and is not read.
  public boolean holdsReview(StoredReceipt receipt) throws EngineIoException {
    return entries(site.resolve(RECEIPTS).resolve(receipt.id())).contains(REVIEW);
  }

  /// Writes the next receipt of the store, an apply receipt in the state `prepared`, and makes both
  /// its files durable before it returns, so that the request is sent only after that. The id is
  /// the number after the store's count of receipts. Both files are written in a directory under
  /// `.ae` that is then moved into the store by a move that fails when the receipt's directory
  /// exists, after which nothing more is written. So a stop leaves the store either without the
  /// receipt or with both its files, and never with a directory that the reader refuses. The
  /// receipt records `server`, the name in `servers.json` of the server its request is sent to. The
  /// caller has read the store and found it accepted. `confirmChunks` are the chunks of the plan's
  /// `confirm` cells, once each and in ascending order of `cx` and then `cz`, which the receipt
  /// keeps as `confirm_chunks`. The receipt has no `supports`, and its `rollback_order` is plain
  /// reverse order, which is right only for a request that holds no liquid.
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
  /// @param rollbackOrder the positions of the request's units, counted from 0, in the order a
  ///   rollback sends their undos, which the receipt keeps as `rollback_order`; empty for plain
  ///   reverse order, which is right only for a request that holds no liquid
  public record ApplyInputs(
      String planId,
      String server,
      List<StoredReceipt.ConfirmChunk> confirmChunks,
      List<StoredReceipt.ConfirmChunk> releaseChunks,
      List<Position> supports,
      Optional<List<Integer>> rollbackOrder) {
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

  /// Writes the next receipt of the store as the overload without `supports` does, for a plan whose
  /// blocks stand on `supports`: the cells outside the request that they stand on, hang from or are
  /// attached to, once each and in ascending order of y, then z, then x, which the receipt keeps as
  /// `supports`, and whose releases retire records in `releaseChunks`, which the receipt keeps as
  /// `release_chunks`.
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

  /// Writes the next receipt of the store as the rollback of `applied`, sent to `server`, in the
  /// state `prepared`, the same way `prepare` does. Its request is built from the store and `posts`
  /// alone: the reverse of `applied`'s request, expiring after `notAfterTick`, with the post
  /// property of each block in `posts` added to that block's mask. `applied` must be a done apply
  /// receipt; whether another rollback of it is live is for the caller to have checked in the store
  /// it read.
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
    requireDoneApply(applied);

    TransactionRequest appliedRequest = request(applied);
    List<Integer> order =
        rollbackOrder(applied)
            .orElseGet(() -> RollbackRequest.plainReverse(appliedRequest.units().size()));
    Set<Position> left = extras.positions();

    return prepareSent(
        new SentPreparation(
            new StoredReceipt.Kind.Rollback(applied.id(), extras.left()),
            List.of(),
            Optional.empty(),
            applied.planId(),
            server,
            extras.review(),
            id ->
                RollbackRequest.of(
                    new RollbackRequest.Input(
                        applied, appliedRequest, id, notAfterTick, posts, left, order))));
  }

  /// Writes a rollback of `applied` that sends no transaction, in the state `prepared`, recorded as
  /// sent to `server` and naming the dimension of the cells `applied` wrote, or of its chunks when
  /// it wrote none. Either `applied` sent none either, or `extras` leaves every cell of its
  /// request. `applied` must be a done apply receipt.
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

  /// The masks a rollback of the request sends: its masks with the post property of each block in
  /// `posts` added to that block's mask.
  public static Map<String, Mask> rollbackMasks(
      TransactionRequest request, Map<String, String> posts) {
    return RollbackRequest.withPosts(request.masks(), posts);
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
    byte[] requestBytes = request.toBytes();
    Optional<List<Integer>> order = rollbackOrderOf(preparation, request);

    var receipt =
        new StoredReceipt(
            id,
            preparation.kind(),
            preparation.planId(),
            preparation.server(),
            StoredReceipt.Request.Sent.of(request, ReceiptFiles.fingerprint(requestBytes)),
            new StoredReceipt.Status.Prepared(),
            Optional.empty());

    return store(
        receipt,
        new ReceiptFiles.RequestBytes(Optional.of(requestBytes)),
        new ReceiptFiles.Unkept(preparation.supports(), order),
        preparation.review());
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
    Path receipts = site.resolve(RECEIPTS);
    return idOf(Files.exists(receipts) ? entries(receipts).size() + 1 : 1);
  }

  /// Writes the receipt's files in a directory under `.ae` and moves it into the store, durably.
  private StoredReceipt store(
      StoredReceipt receipt,
      ReceiptFiles.RequestBytes requestBytes,
      ReceiptFiles.Unkept unkept,
      Review review)
      throws EngineIoException {
    Path receipts = site.resolve(RECEIPTS);
    boolean firstReceipt = !Files.exists(receipts);
    String id = receipt.id();
    Path directory = receipts.resolve(id);
    String shown = RECEIPTS + "/" + id;
    Path temporary = files.scratchDirectory(shown);

    try {
      if (requestBytes.bytes().isPresent()) {
        files.place(temporary, ReceiptFiles.REQUEST, requestBytes.bytes().get(), shown);
      }
      files.place(
          temporary, ReceiptFiles.RECEIPT, ReceiptFiles.receiptBytes(receipt, unkept), shown);
      if (review.bytes().isPresent()) {
        files.place(temporary, REVIEW, review.bytes().get(), shown);
      }

      ReceiptDirectory.moveIntoStore(temporary, receipts, directory, shown);
    } catch (EngineIoException e) {
      ReceiptDirectory.discard(temporary.resolve(ReceiptFiles.REQUEST), e);
      ReceiptDirectory.discard(temporary.resolve(ReceiptFiles.RECEIPT), e);
      ReceiptDirectory.discard(temporary.resolve(REVIEW), e);
      ReceiptDirectory.discard(temporary, e);
      throw e;
    }

    ReceiptDirectory.syncDirectory(receipts, RECEIPTS);
    if (firstReceipt) {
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

    String shown = RECEIPTS + "/" + receipt.id() + "/" + ReceiptFiles.REQUEST;
    return readFile(
        site.resolve(RECEIPTS).resolve(receipt.id()).resolve(ReceiptFiles.REQUEST), shown);
  }

  /// The request of the receipt, parsed from its `request.json`, with all its cells. A receipt
  /// keeps only the key and the count of cells of its request, so a use that needs the cells loads
  /// them here and lets go of them when it is done. A use that needs them only one at a time takes
  /// them from [#cells] instead, which holds none.
  public TransactionRequest request(StoredReceipt receipt) throws EngineIoException {
    byte[] bytes = unchangedBytes(receipt);

    return switch (TransactionRequest.read(bytes)) {
      case Parsed.Accepted<TransactionRequest> accepted -> accepted.value();
      case Parsed.Invalid<TransactionRequest> _ -> throw noLongerValid(receipt);
    };
  }

  /// The cells of the receipt's request, read from its `request.json` as they are given to the
  /// consumer of [CellSource#walk] and held by no one: the memory is that of the file's bytes,
  /// whatever the count of cells.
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

  /// The bytes of the receipt's `request.json`, read again and fingerprinted against the receipt's
  /// `request` member: a file that changed since the reader accepted it is a fault, not a request
  /// to act on.
  private byte[] unchangedBytes(StoredReceipt receipt) throws EngineIoException {
    byte[] bytes = requestBytes(receipt);

    if (!ReceiptFiles.fingerprint(bytes).equals(receipt.requestFingerprint())) {
      throw new EngineFault(
          "receipt-request-unchanged-since-read",
          shown(receipt) + " is no longer the request that the reader fingerprinted");
    }

    return bytes;
  }

  private static EngineFault noLongerValid(StoredReceipt receipt) {
    return new EngineFault(
        "receipt-request-was-read-valid",
        shown(receipt) + " no longer holds a transaction request that the reader accepted");
  }

  private static String shown(StoredReceipt receipt) {
    return RECEIPTS + "/" + receipt.id() + "/" + ReceiptFiles.REQUEST;
  }

  /// Whether any `supports` of the receipt is one of the positions. A receipt holds none in memory,
  /// so that the memory of reading the store follows no count of them: they are read from
  /// `receipt.json` here, one at a time, and none is kept. A rollback receipt has none.
  public boolean hasSupportIn(StoredReceipt receipt, Set<Position> positions)
      throws EngineIoException {
    var found = new AtomicBoolean();
    ReceiptFiles.supports(
        receiptBytes(receipt),
        at -> {
          if (positions.contains(at)) {
            found.set(true);
          }
        });

    return found.get();
  }

  /// Moves a prepared receipt to the state the mod's answer gives and rewrites `receipt.json`
  /// durably. The state moves only from `prepared` to `done` or to `failed` here, and nothing but
  /// the state and the result changes.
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

  /// Moves a done apply receipt to `rolled_back` once the rollback that names it is done, keeping
  /// its result, and rewrites `receipt.json` durably. The state moves only from `done` to
  /// `rolled_back` here, only for a rollback that is done, and nothing else changes.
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
    return rewrite(applied.withStatus(new StoredReceipt.Status.RolledBack(done.result())), applied);
  }

  /// Gives a `done` or `rolled_back` receipt the `index` whose `after` is the fingerprint given,
  /// once its change to the ownership index is in place, and rewrites `receipt.json` durably. A
  /// receipt that already has that `index` is left as it is, so completing a change twice adds it
  /// once; one with another `index` is a fault, since a member once present never changes.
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

  /// Rewrites the `receipt.json` of a receipt that changed state or gained its `index`, durably,
  /// keeping the `supports` and the `rollback_order` that the file of the receipt it replaces
  /// holds.
  private StoredReceipt rewrite(StoredReceipt changed, StoredReceipt replaced)
      throws EngineIoException {
    String shown = RECEIPTS + "/" + changed.id();
    Path directory = site.resolve(RECEIPTS).resolve(changed.id());
    ReceiptFiles.Unkept unkept = ReceiptFiles.unkept(receiptBytes(replaced));

    files.place(directory, ReceiptFiles.RECEIPT, ReceiptFiles.receiptBytes(changed, unkept), shown);

    return changed;
  }

  /// The order in which a rollback of the apply receipt sends the units of its request, read from
  /// its `receipt.json`, or none for a receipt that has no `rollback_order`.
  Optional<List<Integer>> rollbackOrder(StoredReceipt receipt) throws EngineIoException {
    return ReceiptFiles.rollbackOrder(receiptBytes(receipt));
  }

  /// The bytes of the receipt's `receipt.json` as it is on disk.
  private byte[] receiptBytes(StoredReceipt receipt) throws EngineIoException {
    String shown = RECEIPTS + "/" + receipt.id() + "/" + ReceiptFiles.RECEIPT;
    return readFile(
        site.resolve(RECEIPTS).resolve(receipt.id()).resolve(ReceiptFiles.RECEIPT), shown);
  }

  /// The id with a sequence number: `r-` and 12 decimal digits.
  static String idOf(int number) {
    return String.format(Locale.ROOT, "r-%012d", number);
  }

  /// The names of the entries of a directory, in code point order.
  private static List<String> entries(Path directory) throws EngineIoException {
    try (Stream<Path> listed = Files.list(directory)) {
      return listed
          .map(entry -> entry.getFileName().toString())
          .sorted(CodePointOrder.INSTANCE)
          .toList();
    } catch (IOException e) {
      throw new EngineIoException(RECEIPTS, "listing the receipts", e);
    }
  }

  /// The bytes of a file of a receipt, with its path in the site for a failure.
  private static byte[] readFile(Path file, String shown) throws EngineIoException {
    try {
      return Files.readAllBytes(file);
    } catch (IOException e) {
      throw new EngineIoException(shown, "reading the receipt", e);
    }
  }
}

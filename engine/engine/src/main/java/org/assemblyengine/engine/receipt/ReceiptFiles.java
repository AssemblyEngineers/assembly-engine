package org.assemblyengine.engine.receipt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.RollbackOutcome;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.Servers;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.jspecify.annotations.Nullable;

/// Writes `receipt.json` and reads the two files of a receipt, with the checks that need nothing
/// but the receipt's own files. A receipt that breaks a rule aborts the read from deep inside it
/// with an [Abort], which [ReceiptStore#read] catches once and turns into a refusal.
///
/// The reading runs in stages, each on the files of the stage before: `receipt.json` as canonical
/// JSON, `request.json` as canonical JSON and a transaction request, `receipt.json` against its
/// schema, and then what the two files and the directory's name say together. The first rule broken
/// ends the read, so the order of the checks inside a stage decides which refusal a file with more
/// than one fault gets.
final class ReceiptFiles {
  static final String RECEIPT = "receipt.json";
  static final String REQUEST = "request.json";
  static final Pattern ID = Pattern.compile("r-[0-9]{12}");
  private static final Pattern PLAN_ID = Pattern.compile("p-[0-9a-f]{16}");
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final String CONFIRM_CHUNKS = "confirm_chunks";
  private static final String DIMENSION = "dimension";
  private static final String LEFT = "left";
  private static final String RELEASE_CHUNKS = "release_chunks";
  private static final String RESULT = "result";
  private static final String ROLLBACK_ORDER = "rollback_order";
  private static final String ROLLS_BACK = "rolls_back";
  private static final String STAGE = "stage";
  private static final String SUPPORTS = "supports";
  private static final List<String> REQUIRED =
      List.of("kind", "plan_id", "receipt_id", "server", "state");
  private static final List<String> OPTIONAL =
      List.of(
          CONFIRM_CHUNKS,
          DIMENSION,
          "index",
          LEFT,
          RELEASE_CHUNKS,
          "request",
          RESULT,
          ROLLBACK_ORDER,
          ROLLS_BACK,
          STAGE,
          SUPPORTS);
  // The members only a receipt that sends a transaction has, and the members only an apply receipt
  // has, each in the order the reader refuses them.
  private static final List<String> ONLY_WITH_A_REQUEST =
      List.of(RESULT, STAGE, SUPPORTS, ROLLBACK_ORDER);
  private static final List<String> ONLY_ON_AN_APPLY =
      List.of(STAGE, CONFIRM_CHUNKS, RELEASE_CHUNKS, SUPPORTS, ROLLBACK_ORDER);
  private static final String AT = "at";
  private static final String CAUSE = "cause";
  private static final List<String> LEFT_MEMBERS = List.of(AT, CAUSE);
  // The largest chunk coordinate, that of a cell 30,000,000 blocks from the origin, the schema's
  // `ChunkCoordinate`.
  private static final long CHUNK_LIMIT = 1_875_000;

  private ReceiptFiles() {}

  /// The `request.json` the receipt's directory holds.
  ///
  /// @param outline the request the file holds, without its cells
  /// @param fingerprint the fingerprint of the file's bytes
  private record RequestFile(TransactionRequest.Outline outline, String fingerprint) {}

  /// The `kind` a receipt names, which decides the members it may have.
  private enum Kind {
    APPLY,
    ROLLBACK;

    /// The kind a receipt's `kind` member names.
    static Kind of(Tree kind) {
      return switch (kind.string()) {
        case "apply" -> APPLY;
        case "rollback" -> ROLLBACK;
        default -> throw kind.mismatch("must be apply or rollback");
      };
    }
  }

  /// The `state` a receipt names, which decides the result it may take.
  enum State {
    PREPARED,
    DONE,
    FAILED,
    ROLLED_BACK;

    /// The state a receipt's `state` member names.
    static State of(Tree state) {
      return switch (state.string()) {
        case "prepared" -> PREPARED;
        case "done" -> DONE;
        case "failed" -> FAILED;
        case "rolled_back" -> ROLLED_BACK;
        default -> throw state.mismatch("must be prepared, done, failed or rolled_back");
      };
    }
  }

  /// What a receipt keeps in its `receipt.json` and out of memory, because each is as long as its
  /// request has cells or units: the `supports` of an apply receipt, in the order the file holds
  /// them, and its `rollback_order`. A rollback receipt has neither, and an apply receipt written
  /// before the order was recorded has no order.
  ///
  /// @param supports the positions of the `supports` member, empty when it has none
  /// @param rollbackOrder the positions of the `rollback_order` member, empty when it has none
  record Unkept(List<Position> supports, Optional<List<Integer>> rollbackOrder) {
    /// Nothing kept out of memory.
    static final Unkept NONE = new Unkept(List.of(), Optional.empty());

    /// Copies the supports and the order.
    Unkept {
      supports = List.copyOf(supports);
      rollbackOrder = rollbackOrder.map(List::copyOf);
    }
  }

  /// The bytes of `receipt.json` for a receipt, in canonical JSON. A receipt keeps its `supports`
  /// and `rollback_order` out of memory, so the caller gives them.
  static byte[] receiptBytes(StoredReceipt receipt, Unkept unkept) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("kind", new JsonString(kindText(receipt.kind())));
    members.put("plan_id", new JsonString(receipt.planId()));
    members.put("receipt_id", new JsonString(receipt.id()));

    switch (receipt.request()) {
      case StoredReceipt.Request.Sent sent ->
          members.put("request", new JsonString(sent.fingerprint()));
      case StoredReceipt.Request.Unsent unsent ->
          members.put("dimension", new JsonString(unsent.dimension()));
    }

    members.put("server", new JsonString(receipt.server()));
    members.put("state", new JsonString(receipt.status().text()));

    switch (receipt.kind()) {
      case StoredReceipt.Kind.Rollback rollback -> {
        members.put("rolls_back", new JsonString(rollback.rollsBack()));
        if (!rollback.left().isEmpty()) {
          members.put(LEFT, left(rollback.left()));
        }
      }
      case StoredReceipt.Kind.Apply apply -> {
        if (!apply.confirmChunks().isEmpty()) {
          members.put("confirm_chunks", chunks(apply.confirmChunks()));
        }
        if (!apply.releaseChunks().isEmpty()) {
          members.put("release_chunks", chunks(apply.releaseChunks()));
        }
        if (!unkept.supports().isEmpty()) {
          members.put("supports", positions(unkept.supports()));
        }
        unkept.rollbackOrder().ifPresent(order -> members.put(ROLLBACK_ORDER, order(order)));
        apply.stage().ifPresent(stage -> members.put("stage", new JsonInteger(stage)));
      }
    }

    resultOf(receipt.status()).ifPresent(result -> members.put("result", value(result)));
    receipt.indexAfter().ifPresent(after -> members.put("index", index(after)));

    return CanonicalJson.write(new JsonObject(members));
  }

  /// The value of `index`: the fingerprint of the index after the receipt's change.
  private static JsonObject index(String after) {
    JsonValue fingerprint = new JsonString(after);

    return new JsonObject(Map.of("after", fingerprint));
  }

  /// The value of `confirm_chunks` or `release_chunks`: each chunk as `[cx, cz]`, in the order
  /// given.
  private static JsonArray chunks(List<StoredReceipt.ConfirmChunk> chunks) {
    return new JsonArray(
        chunks.stream()
            .<JsonValue>map(chunk ->
                new JsonArray(List.of(new JsonInteger(chunk.cx()), new JsonInteger(chunk.cz()))))
            .toList());
  }

  /// The value of `supports`: each position as `[x, y, z]`, in the order given.
  private static JsonArray positions(List<Position> positions) {
    return new JsonArray(positions.stream().map(PositionJson::write).toList());
  }

  /// The value of `rollback_order`: each position of a unit, in the order given.
  private static JsonArray order(List<Integer> positions) {
    return new JsonArray(positions.stream().<JsonValue>map(JsonInteger::new).toList());
  }

  /// The value of `left`: each cell with its position and its cause, in the order given.
  private static JsonArray left(List<RollbackOutcome.LeftCell> cells) {
    var listed = new ArrayList<JsonValue>(cells.size());
    for (RollbackOutcome.LeftCell cell : cells) {
      var members = new LinkedHashMap<String, JsonValue>();
      members.put(AT, PositionJson.write(new Position(cell.x(), cell.y(), cell.z())));
      members.put(CAUSE, new JsonString(cell.cause().text()));
      listed.add(new JsonObject(members));
    }

    return new JsonArray(listed);
  }

  /// The fingerprint of the bytes of `request.json`.
  static String fingerprint(byte[] request) {
    return Fingerprint.of(request).text();
  }

  /// The value of `kind` in `receipt.json`.
  private static String kindText(StoredReceipt.Kind kind) {
    return switch (kind) {
      case StoredReceipt.Kind.Apply _ -> "apply";
      case StoredReceipt.Kind.Rollback _ -> "rollback";
    };
  }

  /// The mod's answer a receipt keeps as `result`, if its status holds one.
  private static Optional<TransactionState> resultOf(StoredReceipt.Status status) {
    return switch (status) {
      case StoredReceipt.Status.Prepared _, StoredReceipt.Status.FailedUnanswered _ ->
          Optional.empty();
      case StoredReceipt.Status.Done done -> done.result();
      case StoredReceipt.Status.Failed failed -> Optional.of(failed.result());
      case StoredReceipt.Status.RolledBack rolledBack -> rolledBack.result();
    };
  }

  /// A transaction state as the value the mod answered, which is canonical JSON.
  private static JsonValue value(TransactionState state) {
    return switch (CanonicalJson.read(state.toBytes())) {
      case ReadResult.Accepted accepted -> accepted.value();
      case ReadResult.Refused refused ->
          throw new EngineFault("transaction-state-is-canonical", refused.reason());
    };
  }

  /// The request file's bytes, absent when the receipt sends no transaction.
  record RequestBytes(Optional<byte[]> bytes) {}

  /// Reads the files of the receipt in the directory named `directory`, `request.json` only when
  /// the directory holds one, and checks what the files alone decide: canonical form, schema, the
  /// receipt's id against its directory, the request's fingerprint and key, and the result against
  /// the request. The sequence of the store and the receipts that name each other are the store's
  /// to check.
  ///
  /// The request is checked as its bytes are read, one cell at a time, and only its key and count
  /// of cells are kept. So the peak follows the bytes of the largest request file, about 176 bytes
  /// a cell (256 bytes of heap a cell, measured with the serial collector), and not the cells as a
  /// model, which take about 2.9 KB each, nor the count of receipts.
  static StoredReceipt read(
      String directory,
      byte[] receiptBytes,
      RequestBytes requestBytes,
      ReceiptReading.Context context) {
    ReceiptScan.Scanned scanned = ReceiptScan.scan(receiptBytes, _ -> {}, context);
    RequestFile requestFile = requestFile(requestBytes, context);

    StoredReceipt receipt = schema(scanned, receiptBytes, requestFile, context);

    agree(directory, receipt, requestFile, context);

    return receipt;
  }

  /// Classifies a competing rollback whose identity the scope has checked from these same bytes.
  /// Only a declared failure needs its full metadata read. Without the request file, the result
  /// must answer the key derived from the receipt and any fingerprint it gives must match the
  /// receipt's. Agreement with the request's contents requires reading the request itself.
  static boolean isFailedRollback(
      State declared, byte[] receiptBytes, ReceiptReading.Context context) {
    if (declared != State.FAILED) {
      return false;
    }

    ReceiptScan.Scanned scanned = ReceiptScan.scan(receiptBytes, _ -> {}, context);
    Tree root = context.tree(scanned.value()).object(REQUIRED, OPTIONAL);
    String id = root.member("receipt_id").string();
    String planId = root.member("plan_id").string(PLAN_ID, "must be a plan id");
    String fingerprint = sentFingerprint(root, root.member("request"));
    root.member("server").string(Servers.NAME, "must be a server name");
    rollback(root);

    StoredReceipt.Status status = sentStatus(root, root.member("state"), declared);
    indexAfter(root, status);
    resultOf(status)
        .ifPresent(answer -> {
          checkResultKey(answer, planId + ":" + id, context);
          checkResultFingerprint(answer, fingerprint, context);
        });
    return true;
  }

  /// The `request.json` the directory holds, or null when it holds none.
  private static @Nullable RequestFile requestFile(
      RequestBytes requestBytes, ReceiptReading.Context context) {
    if (requestBytes.bytes().isEmpty()) {
      return null;
    }

    byte[] bytes = requestBytes.bytes().get();
    return new RequestFile(outline(bytes, context), fingerprint(bytes));
  }

  /// The request `request.json` holds, without its cells: the bytes must be canonical JSON and a
  /// transaction request. The first is decided before the second, as the scan reports bytes that
  /// are not canonical wherever they are.
  private static TransactionRequest.Outline outline(byte[] bytes, ReceiptReading.Context context) {
    return switch (TransactionRequest.scan(bytes, _ -> {})) {
      case Parsed.Accepted<TransactionRequest.Outline> accepted -> accepted.value();
      case Parsed.Invalid<TransactionRequest.Outline> invalid ->
          throw invalid.refusal().code() == RefusalCode.INVALID_JSON
              ? context.abort(Cause.NOT_CANONICAL, REQUEST + " is not canonical JSON")
              : context.abort(Cause.INVALID_MEMBERS, REQUEST + " is not a transaction request");
    };
  }

  /// The receipt against the receipt schema, with its status and kind. A receipt has a `request`
  /// exactly when its directory holds a `request.json`, and one that has none is an index-only
  /// receipt, which names its `dimension` and holds no `result`, `stage` or `supports`. The members
  /// are read in a fixed order, which decides the refusal of a receipt with more than one fault.
  private static StoredReceipt schema(
      ReceiptScan.Scanned scanned,
      byte[] receiptBytes,
      @Nullable RequestFile requestFile,
      ReceiptReading.Context context) {
    Tree root = context.tree(scanned.value()).object(REQUIRED, OPTIONAL);
    String id = root.member("receipt_id").string(ID, "must be a receipt id");
    String planId = root.member("plan_id").string(PLAN_ID, "must be a plan id");

    StoredReceipt.Request request = request(root, requestFile, context);
    String server = root.member("server").string(Servers.NAME, "must be a server name");
    StoredReceipt.Kind kind = kind(root, scanned, receiptBytes, context);
    if (requestFile != null) {
      checkRollbackOrder(root, requestFile.outline(), context);
    }

    StoredReceipt.Status status = status(root, request);
    Optional<String> indexAfter = indexAfter(root, status);

    return new StoredReceipt(id, kind, planId, server, request, status, indexAfter);
  }

  /// What the receipt keeps of its request: the one the receipt names when the directory holds a
  /// `request.json`, and otherwise the dimension of an index-only receipt. The receipt names a
  /// request exactly when the directory holds one.
  private static StoredReceipt.Request request(
      Tree root, @Nullable RequestFile requestFile, ReceiptReading.Context context) {
    Optional<Tree> named = root.optional("request");

    if (requestFile == null) {
      if (named.isPresent()) {
        throw context.abort(
            Cause.WRONG_FILES, RECEIPT + " names a request, but the directory holds no " + REQUEST);
      }

      return unsent(root);
    }

    Tree request =
        named.orElseThrow(() ->
            context.abort(
                Cause.WRONG_FILES,
                "the directory holds a " + REQUEST + ", but " + RECEIPT + " names no request"));

    return StoredReceipt.Request.Sent.of(requestFile.outline(), sentFingerprint(root, request));
  }

  /// The fingerprint a sent receipt declares. Its request already supplies the dimension, and
  /// checks against the request file come after the receipt's schema checks.
  private static String sentFingerprint(Tree root, Tree request) {
    String fingerprint = request.string(FINGERPRINT, "must be a fingerprint");
    if (root.has(DIMENSION)) {
      throw root.mismatch("has dimension only when it has no request");
    }

    return fingerprint;
  }

  /// The request of an index-only receipt, which names its dimension and nothing only a receipt
  /// that sends a transaction has.
  private static StoredReceipt.Request.Unsent unsent(Tree root) {
    if (!root.has(DIMENSION)) {
      throw root.mismatch("needs dimension when it has no request");
    }

    for (String member : ONLY_WITH_A_REQUEST) {
      if (root.has(member)) {
        throw root.mismatch("has " + member + " only when it has a request");
      }
    }

    return new StoredReceipt.Request.Unsent(root.member(DIMENSION).resourceId());
  }

  /// The kind, and the receipt it rolls back if it is a rollback, or the chunks of its plan's
  /// `confirm` cells if it applies one. The supports of an apply receipt are checked here and not
  /// kept, so the memory of the reader follows no count of supports; [#supports(byte[], Consumer)]
  /// reads them again for the one use that needs them.
  private static StoredReceipt.Kind kind(
      Tree root, ReceiptScan.Scanned scanned, byte[] receiptBytes, ReceiptReading.Context context) {
    Kind kind = Kind.of(root.member("kind"));
    if (root.has(ROLLS_BACK) != (kind == Kind.ROLLBACK)) {
      throw root.mismatch("has rolls_back exactly when it rolls back");
    }

    return switch (kind) {
      case APPLY -> apply(root, scanned, receiptBytes, context);
      case ROLLBACK -> rollback(root);
    };
  }

  /// The members of an apply receipt: its supports are checked and not kept, then its confirm
  /// chunks, its stage and its release chunks, each of which may be absent.
  private static StoredReceipt.Kind.Apply apply(
      Tree root, ReceiptScan.Scanned scanned, byte[] receiptBytes, ReceiptReading.Context context) {
    if (root.has(LEFT)) {
      throw root.mismatch("an apply has no " + LEFT);
    }
    root.optional(SUPPORTS).ifPresent(node -> checkSupports(node, scanned, receiptBytes, context));

    List<StoredReceipt.ConfirmChunk> confirmChunks =
        root.optional(CONFIRM_CHUNKS).map(ReceiptFiles::chunksOf).orElse(List.of());
    OptionalInt stage = root.optional(STAGE).map(ReceiptFiles::stage).orElse(OptionalInt.empty());
    List<StoredReceipt.ConfirmChunk> releaseChunks =
        root.optional(RELEASE_CHUNKS).map(ReceiptFiles::chunksOf).orElse(List.of());

    return new StoredReceipt.Kind.Apply(confirmChunks, stage, releaseChunks);
  }

  /// The `rollback_order` of an apply receipt that has one: it must be a permutation of the
  /// positions of the units of the receipt's request, counted from 0. The member is no more than
  /// the shape the schema gives until it is held to the request's units.
  private static void checkRollbackOrder(
      Tree root, TransactionRequest.Outline request, ReceiptReading.Context context) {
    Optional<Tree> member = root.optional(ROLLBACK_ORDER);
    if (member.isEmpty()) {
      return;
    }

    List<Integer> order = orderOf(member.get());
    int units = request.unitSizes().size();
    if (order.size() != units || order.stream().anyMatch(position -> position >= units)) {
      throw context.abort(
          Cause.INCONSISTENT,
          ROLLBACK_ORDER + " is not a permutation of the positions of the units of " + REQUEST);
    }
  }

  /// The positions `rollback_order` holds, each a non-negative integer and none twice, which is the
  /// shape the schema gives. That they are every position of the request's units is for the check
  /// against the request.
  private static List<Integer> orderOf(Tree node) {
    var positions = new LinkedHashSet<Integer>();
    for (Tree element : node.array()) {
      if (!positions.add((int) element.integerBetween(0, Integer.MAX_VALUE))) {
        throw node.mismatch("holds each position once");
      }
    }

    return List.copyOf(positions);
  }

  /// A rollback receipt names the receipt it rolls back and has no member that only an apply
  /// receipt has.
  private static StoredReceipt.Kind.Rollback rollback(Tree root) {
    for (String member : ONLY_ON_AN_APPLY) {
      if (root.has(member)) {
        throw root.mismatch("a rollback has no " + member);
      }
    }

    String rollsBack = root.member(ROLLS_BACK).string(ID, "must be a receipt id");
    List<RollbackOutcome.LeftCell> left =
        root.optional(LEFT).map(ReceiptFiles::leftOf).orElse(List.of());

    return new StoredReceipt.Kind.Rollback(rollsBack, left);
  }

  /// The cells `left` holds: at least one, each with its position and a cause, and no member twice,
  /// which is the shape the schema gives. That they are cells of the named request, in ascending
  /// order, is for the rules across receipts to check.
  private static List<RollbackOutcome.LeftCell> leftOf(Tree node) {
    var cells = new LinkedHashSet<RollbackOutcome.LeftCell>();
    for (Tree element : node.array(1)) {
      element.object(LEFT_MEMBERS, List.of());
      Position at = element.member(AT).position();
      Tree cause = element.member(CAUSE);
      if (!cells.add(new RollbackOutcome.LeftCell(at.x(), at.y(), at.z(), leftCause(cause)))) {
        throw node.mismatch("holds each member once");
      }
    }

    return List.copyOf(cells);
  }

  /// The cause a member of `left` names.
  private static RollbackOutcome.LeftCause leftCause(Tree cause) {
    return switch (cause.string()) {
      case "changed" -> RollbackOutcome.LeftCause.CHANGED;
      case "support" -> RollbackOutcome.LeftCause.SUPPORT;
      case "unit" -> RollbackOutcome.LeftCause.UNIT;
      default -> throw cause.mismatch("must be changed, support or unit");
    };
  }

  /// The stage an apply receipt applies, an index from 0.
  private static OptionalInt stage(Tree member) {
    return OptionalInt.of((int) member.integerBetween(0, Integer.MAX_VALUE));
  }

  /// The chunks `confirm_chunks` or `release_chunks` holds: at least one, each `[cx, cz]` with both
  /// in the range of a chunk of the world, and no chunk twice, which is the shape the schema gives.
  /// That they are the chunks of the plan's confirm cells, or of the records its releases retire,
  /// in ascending order is apply's to keep, since a reader reads no plan.
  private static List<StoredReceipt.ConfirmChunk> chunksOf(Tree node) {
    var chunks = new LinkedHashSet<StoredReceipt.ConfirmChunk>();
    for (Tree element : node.array(1)) {
      List<Tree> pair = element.array();
      if (pair.size() != 2) {
        throw element.mismatch("must be a chunk [cx, cz]");
      }

      var chunk =
          new StoredReceipt.ConfirmChunk(
              pair.get(0).integerBetween(-CHUNK_LIMIT, CHUNK_LIMIT),
              pair.get(1).integerBetween(-CHUNK_LIMIT, CHUNK_LIMIT));
      if (!chunks.add(chunk)) {
        throw node.mismatch("holds each chunk once");
      }
    }

    return List.copyOf(chunks);
  }

  /// The positions `supports` holds: at least one, each `[x, y, z]`, and no position twice, which
  /// is the shape the schema gives. That they are the supports outside the request in ascending
  /// order is apply's to keep, since a reader reads no plan.
  private static List<Position> supports(Tree node) {
    var positions = new LinkedHashSet<Position>();
    for (Tree element : node.array(1)) {
      if (!positions.add(element.position())) {
        throw node.mismatch("holds each position once");
      }
    }

    return List.copyOf(positions);
  }

  /// Gives each position of the `supports` of the bytes of a `receipt.json` the reader accepted to
  /// the consumer, in the order the file holds them, and keeps none of them. The file is read again
  /// here, one receipt at a time, so that no receipt keeps its supports; a file that is no longer
  /// one the reader accepted is a fault.
  static void supports(byte[] receiptBytes, Consumer<Position> positions) {
    try {
      ReceiptScan.scan(receiptBytes, positions, new ReceiptReading.Context(""));
    } catch (Abort e) {
      throw new EngineFault(
          "receipt-was-read-valid", e.refusal().cause().text() + ": " + e.refusal().reason());
    }
  }

  /// Gives what the bytes of a `receipt.json` the reader accepted keep out of memory: the
  /// `supports` and the `rollback_order`. The file is read again here for the one use that needs
  /// them, as [#supports(byte[], Consumer)] reads the supports alone; a file that is no longer one
  /// the reader accepted is a fault.
  static Unkept unkept(byte[] receiptBytes) {
    var supports = new ArrayList<Position>();
    Optional<List<Integer>> order = rollbackOrder(receiptBytes, supports::add);

    return new Unkept(supports, order);
  }

  /// The `rollback_order` of the bytes of a `receipt.json` the reader accepted, and none when the
  /// receipt has none. A fault when the file is no longer one the reader accepted.
  static Optional<List<Integer>> rollbackOrder(byte[] receiptBytes) {
    return rollbackOrder(receiptBytes, _ -> {});
  }

  /// The `rollback_order` of the bytes, as [#rollbackOrder(byte[])] reads it, giving each position
  /// of the `supports` to the consumer on the way.
  private static Optional<List<Integer>> rollbackOrder(
      byte[] receiptBytes, Consumer<Position> supports) {
    var context = new ReceiptReading.Context("");
    try {
      ReceiptScan.Scanned scanned = ReceiptScan.scan(receiptBytes, supports, context);

      return context.tree(scanned.value()).optional(ROLLBACK_ORDER).map(ReceiptFiles::orderOf);
    } catch (Abort e) {
      throw new EngineFault(
          "receipt-was-read-valid", e.refusal().cause().text() + ": " + e.refusal().reason());
    }
  }

  /// Checks the `supports` of the receipt against the schema as the scan found them. A scan that
  /// streamed them has the rule they break, and the one rule it could not decide, that none is held
  /// twice, which a run of positions in ascending order shows and any other order needs the
  /// positions as a value to check.
  private static void checkSupports(
      Tree node, ReceiptScan.Scanned scanned, byte[] receiptBytes, ReceiptReading.Context context) {
    switch (scanned.supports()) {
      case ReceiptScan.SupportsScan.Inline _ -> supports(node);
      case ReceiptScan.SupportsScan.Streamed(Optional<String> broken, boolean unordered) -> {
        broken.ifPresent(rule -> {
          throw node.mismatch(rule);
        });

        if (unordered) {
          var whole = (ReadResult.Accepted) CanonicalJson.read(receiptBytes);
          supports(context.tree(whole.value()).member(SUPPORTS));
        }
      }
    }
  }

  /// The state, and the result it takes: none for `prepared`, a `done` answer for `done` and
  /// `rolled_back`, and a `failed` answer or none for `failed`. An index-only receipt has no
  /// transaction to answer or fail, so it takes no result, and is never `failed`.
  private static StoredReceipt.Status status(Tree root, StoredReceipt.Request request) {
    Tree state = root.member("state");
    State named = State.of(state);

    return switch (request) {
      case StoredReceipt.Request.Unsent _ -> indexOnlyStatus(state, named);
      case StoredReceipt.Request.Sent _ -> sentStatus(root, state, named);
    };
  }

  /// A sent receipt's status depends on its recorded answer, even before the request is checked.
  private static StoredReceipt.Status sentStatus(Tree root, Tree state, State named) {
    return root.optional(RESULT)
        .map(answer -> answeredStatus(state, named, result(answer)))
        .orElseGet(() -> unansweredStatus(state, named));
  }

  /// The status of an index-only receipt, which holds no answer and is never `failed`.
  private static StoredReceipt.Status indexOnlyStatus(Tree state, State named) {
    return switch (named) {
      case PREPARED -> new StoredReceipt.Status.Prepared();
      case DONE -> new StoredReceipt.Status.Done(Optional.empty());
      case ROLLED_BACK -> new StoredReceipt.Status.RolledBack(Optional.empty());
      case FAILED -> throw state.mismatch("is never failed when it has no request");
    };
  }

  /// The status of a receipt whose request has no answer yet: `done` and `rolled_back` need one.
  private static StoredReceipt.Status unansweredStatus(Tree state, State named) {
    return switch (named) {
      case PREPARED -> new StoredReceipt.Status.Prepared();
      case FAILED -> new StoredReceipt.Status.FailedUnanswered();
      case DONE, ROLLED_BACK -> throw state.mismatch("needs a result");
    };
  }

  /// The status of a receipt that holds the mod's answer: `prepared` takes none, `failed` takes a
  /// failed one, and the others a done one.
  private static StoredReceipt.Status answeredStatus(
      Tree state, State named, TransactionState answer) {
    return switch (named) {
      case PREPARED -> throw state.mismatch("prepared has no result");
      case DONE -> {
        requireDone(state, answer);
        yield new StoredReceipt.Status.Done(answer);
      }
      case ROLLED_BACK -> {
        requireDone(state, answer);
        yield new StoredReceipt.Status.RolledBack(answer);
      }
      case FAILED -> {
        if (!(answer.progress() instanceof Progress.Failed)) {
          throw state.mismatch("needs a failed result");
        }

        yield new StoredReceipt.Status.Failed(answer);
      }
    };
  }

  private static void requireDone(Tree state, TransactionState answer) {
    if (!(answer.progress() instanceof Progress.Done)) {
      throw state.mismatch("needs a done result");
    }
  }

  /// The receipt's `index`, which only a `done` or a `rolled_back` receipt holds, and which holds
  /// the fingerprint `after` and nothing else.
  private static Optional<String> indexAfter(Tree root, StoredReceipt.Status status) {
    Optional<Tree> named = root.optional("index");
    if (named.isEmpty()) {
      return Optional.empty();
    }
    if (!(status instanceof StoredReceipt.Status.Done
        || status instanceof StoredReceipt.Status.RolledBack)) {
      throw root.mismatch("has index only when done or rolled_back");
    }

    Tree index = named.get().object(List.of("after"), List.of());
    return Optional.of(index.member("after").string(FINGERPRINT, "must be a fingerprint"));
  }

  /// The result, which must be the protocol's `TransactionState`.
  private static TransactionState result(Tree node) {
    return switch (TransactionState.read(CanonicalJson.write(node.value()))) {
      case Parsed.Accepted<TransactionState> accepted -> accepted.value();
      case Parsed.Invalid<TransactionState> _ -> throw node.mismatch("must be a transaction state");
    };
  }

  /// What the receipt, the directory's name and `request.json` say together: the receipt's id is
  /// the directory's name, and a receipt that sends a transaction names its request by the
  /// fingerprint of the file, which holds the key of the receipt and is the one its result answers.
  private static void agree(
      String directory,
      StoredReceipt receipt,
      @Nullable RequestFile requestFile,
      ReceiptReading.Context context) {
    if (!receipt.id().equals(directory)) {
      throw context.abort(Cause.MISNAMED, "receipt_id is not the name of the directory");
    }

    if (requestFile != null) {
      agreeWithRequest(receipt, requestFile, context);
    }
  }

  /// The receipt names the fingerprint of the file it was read with, the file's key is the plan id,
  /// a colon and the receipt id, and the result answers the request.
  private static void agreeWithRequest(
      StoredReceipt receipt, RequestFile request, ReceiptReading.Context context) {
    if (!receipt.requestFingerprint().equals(request.fingerprint())) {
      throw context.abort(Cause.INCONSISTENT, "request is not the fingerprint of request.json");
    }
    if (!request.outline().key().equals(receipt.planId() + ":" + receipt.id())) {
      throw context.abort(Cause.INCONSISTENT, "key is not the plan id, a colon and the receipt id");
    }

    resultOf(receipt.status())
        .ifPresent(
            result -> checkResult(result, request.outline(), request.fingerprint(), context));
  }

  /// A full read checks the count of cells after the result's key and before its fingerprint.
  private static void checkResult(
      TransactionState result,
      TransactionRequest.Outline request,
      String fingerprint,
      ReceiptReading.Context context) {
    checkResultKey(result, request.key(), context);
    if (result.cells() != request.cellCount()) {
      throw context.abort(
          Cause.INCONSISTENT, "result.cells is not the count of cells of the request");
    }
    checkResultFingerprint(result, fingerprint, context);
  }

  /// The transaction key identifies the plan and receipt even in a result with no fingerprint.
  private static void checkResultKey(
      TransactionState result, String key, ReceiptReading.Context context) {
    if (!result.key().equals(key)) {
      throw context.abort(Cause.INCONSISTENT, "result.key is not the key of the request");
    }
  }

  /// When present, the fingerprint identifies the exact accepted body. Older results lack it.
  private static void checkResultFingerprint(
      TransactionState result, String fingerprint, ReceiptReading.Context context) {
    if (result.request() instanceof TransactionState.Request.Recorded recorded
        && !recorded.records(fingerprint)) {
      throw context.abort(Cause.INCONSISTENT, "result.request is not the receipt's request");
    }
  }
}

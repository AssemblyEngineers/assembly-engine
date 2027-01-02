package org.assemblyengine.engine.receipt;

import java.util.ArrayList;
import java.util.BitSet;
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
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.jspecify.annotations.Nullable;

/// Encodes `receipt.json` and validates the metadata and optional request for one receipt.
/// [ReceiptStore#read] turns an [Abort] into a refusal and checks relationships across receipts.
///
/// Report the first failure in validation order. Scan `receipt.json` for canonical JSON, then scan
/// and validate `request.json` if present. Check the receipt's schema before comparing its id to
/// the directory name and its metadata to the request and result.
final class ReceiptFiles {
  static final String RECEIPT = "receipt.json";
  static final String VERSION = "ae_version";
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
  private static final String RUNNING_WATER = "running_water";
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
          RUNNING_WATER,
          STAGE,
          SUPPORTS);
  // The members only a receipt that sends a transaction has, and the members only an apply receipt
  // has, each in the order the reader refuses them.
  private static final List<String> ONLY_WITH_A_REQUEST =
      List.of(RESULT, STAGE, SUPPORTS, ROLLBACK_ORDER, RUNNING_WATER);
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
  private record RequestFile(
      TransactionRequest.Outline outline, String fingerprint, BitSet air, boolean inverse) {}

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

  /// Apply metadata loaded on demand so the in-memory receipt list need not retain positions for
  /// every support and unit. Older apply receipts may omit the rollback order. Rollback receipts
  /// omit both fields.
  ///
  /// @param supports the positions of the `supports` member, empty when it has none
  /// @param rollbackOrder the zero-based request unit indices in undo order, if recorded
  /// @param version the release label of the original writer, if present
  record Unkept(
      List<Position> supports, Optional<List<Integer>> rollbackOrder, Optional<String> version) {
    Unkept(List<Position> supports, Optional<List<Integer>> rollbackOrder) {
      this(supports, rollbackOrder, Optional.empty());
    }

    Unkept withVersion(String release) {
      return new Unkept(supports, rollbackOrder, Optional.of(release));
    }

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
    return receiptBytes(receipt, unkept, null);
  }

  /// New world receipts bind the transaction to the assembly of its plan or rollback target.
  static byte[] receiptBytes(StoredReceipt receipt, Unkept unkept, @Nullable WorldView layout) {
    var members = new LinkedHashMap<String, JsonValue>();
    if (layout != null) {
      members.put("format", new JsonInteger(2));
      members.put("world", new JsonString(layout.world()));
      members.put(
          "assembly",
          new JsonString(
              receipt
                  .claimEntry()
                  .map(StoredReceipt.ClaimEntry::assembly)
                  .orElse(layout.assembly())));
      receipt
          .claimEntry()
          .flatMap(StoredReceipt.ClaimEntry::fingerprint)
          .ifPresent(print -> {
            members.put(
                "features",
                new JsonArray(layout.features().stream().<JsonValue>map(JsonString::new).toList()));
            members.put("claims", new JsonString(print));
          });
      unkept.version().ifPresent(version -> members.put(VERSION, new JsonString(version)));
    }
    members.put("kind", new JsonString(kindText(receipt.kind())));
    members.put("plan_id", new JsonString(receipt.planId()));
    members.put("receipt_id", new JsonString(receipt.id()));

    switch (receipt.request()) {
      case StoredReceipt.Request.Sent sent -> {
        members.put("request", new JsonString(sent.fingerprint()));
        if (!sent.runningWater().isEmpty()) members.put(RUNNING_WATER, sent.runningWater().json());
      }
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
  static Optional<TransactionState> resultOf(StoredReceipt.Status status) {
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

  /// The file inventory distinguishes sent transactions from offline changes.
  enum RequestPresence {
    SENT,
    UNSENT
  }

  /// A competing reversal cannot be excluded using an identity from a different world.
  static void checkIdentity(JsonValue value, ReceiptReading.Context context) {
    context.schema(value, REQUIRED, OPTIONAL);
  }

  /// Validates one receipt from its supplied file bytes. Scan the request cell by cell and keep a
  /// temporary outline for checks such as the rollback order. The stored receipt retains the key,
  /// cell count, expiry and fingerprint without retaining the cells.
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

  /// Check everything the receipt itself can establish before choosing whether to open a request.
  static ReceiptMetadata declarations(
      byte[] bytes, RequestPresence presence, ReceiptReading.Context context) {
    var scanned = ReceiptScan.scan(bytes, _ -> {}, context);
    var root = context.schema(scanned.value(), REQUIRED, OPTIONAL);
    var id = root.member("receipt_id").string(ID, "must be a receipt id");
    var plan = root.member("plan_id").string(PLAN_ID, "must be a plan id");
    var server = root.member("server").string(Servers.NAME, "must be a server name");
    var kind = checkedKind(root, scanned, bytes, context, plan);
    var claims = claimEntry(root, context);
    var named = requestDeclaration(root, presence, context);
    var dimension =
        named.isPresent() ? Optional.<String>empty() : Optional.of(unsent(root).dimension());
    var status = status(root, presence);
    var index = indexAfter(root, status);
    checkName(context.id(), id, context);
    var request = named.map(node -> new Fingerprint(sentFingerprint(root, node)));
    if (request.isPresent()) {
      root.optional(RUNNING_WATER).ifPresent(WaterWrites::checkShape);
      root.optional(ROLLBACK_ORDER).ifPresent(ReceiptFiles::orderOf);
      requireOrder(root, kind, context);
      resultOf(status)
          .ifPresent(answer -> {
            checkResultKey(answer, plan + ":" + id, context);
            checkResultFingerprint(answer, request.orElseThrow().text(), context);
            checkSharedResult(answer, claims.orElseThrow(), request.orElseThrow().text(), context);
          });
    }
    var projection = new LinkedHashMap<>(((JsonObject) root.value()).members());
    if (projection.containsKey(SUPPORTS)) {
      // The streaming scan omits support positions. The projection must include every one.
      var whole = (ReadResult.Accepted) CanonicalJson.read(bytes);
      projection.put(SUPPORTS, ((JsonObject) whole.value()).members().get(SUPPORTS));
    }
    projection.remove(VERSION);
    projection.remove("index");
    projection.put("state", new JsonString("done"));
    return new ReceiptMetadata(
        id,
        kind,
        plan,
        server,
        status,
        index,
        claims,
        request,
        dimension,
        Fingerprint.of(new JsonObject(projection)));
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
    Tree root = context.schema(scanned.value(), REQUIRED, OPTIONAL);
    String id = root.member("receipt_id").string();
    String planId = root.member("plan_id").string(PLAN_ID, "must be a plan id");
    String fingerprint = sentFingerprint(root, root.member("request"));
    root.optional(RUNNING_WATER).ifPresent(WaterWrites::checkShape);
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
    var air = new BitSet();
    var inverse = new boolean[1];
    return new RequestFile(
        outline(bytes, context, air, inverse), fingerprint(bytes), air, inverse[0]);
  }

  /// Reads the request outline. Noncanonical JSON takes precedence over a request schema failure
  /// even when the noncanonical bytes occur later in the file.
  private static TransactionRequest.Outline outline(
      byte[] bytes, ReceiptReading.Context context, BitSet air, boolean[] inverse) {
    int[] ordinal = {0};
    return switch (TransactionRequest.scan(
        bytes,
        cell -> {
          if (cell.write().block().equals("minecraft:air")) air.set(ordinal[0]);
          if (cell.runningWaterOf().isPresent()) inverse[0] = true;
          ordinal[0]++;
        })) {
      case Parsed.Accepted<TransactionRequest.Outline> accepted -> accepted.value();
      case Parsed.Invalid<TransactionRequest.Outline> invalid ->
          throw invalid.refusal().code() == RefusalCode.INVALID_JSON
              ? context.requestFailure(Cause.NOT_CANONICAL, REQUEST + " is not canonical JSON")
              : context.requestFailure(
                  Cause.INVALID_MEMBERS, REQUEST + " is not a transaction request");
    };
  }

  /// Checks required and unknown members, ids, the request declaration, server, kind and rollback
  /// order, then state, result and index. Keep this order to preserve which refusal wins when
  /// several members are invalid.
  private static StoredReceipt schema(
      ReceiptScan.Scanned scanned,
      byte[] receiptBytes,
      @Nullable RequestFile requestFile,
      ReceiptReading.Context context) {
    Tree root = context.schema(scanned.value(), REQUIRED, OPTIONAL);
    String id = root.member("receipt_id").string(ID, "must be a receipt id");
    String planId = root.member("plan_id").string(PLAN_ID, "must be a plan id");

    StoredReceipt.Request request = request(root, requestFile, context);
    String server = root.member("server").string(Servers.NAME, "must be a server name");
    StoredReceipt.Kind kind = checkedKind(root, scanned, receiptBytes, context, planId);
    if (requestFile != null) {
      if (kind instanceof StoredReceipt.Kind.Apply && root.has("claims")) {
        if (requestFile.outline().purpose() != Purpose.PLAN)
          throw context.abort(Cause.INCONSISTENT, "A shared apply needs a plan transaction");
        requireOrder(root, kind, context);
      }
      checkRollbackOrder(root, requestFile.outline(), context);
    }

    var claims = claimEntry(root, context);
    StoredReceipt.Status status =
        status(
            root,
            request instanceof StoredReceipt.Request.Sent
                ? RequestPresence.SENT
                : RequestPresence.UNSENT);
    Optional<String> indexAfter = indexAfter(root, status);

    return new StoredReceipt(id, kind, planId, server, request, status, indexAfter, claims);
  }

  /// Only an imported receipt can apply an archived plan.
  private static StoredReceipt.Kind checkedKind(
      Tree root,
      ReceiptScan.Scanned scanned,
      byte[] bytes,
      ReceiptReading.Context context,
      String planId) {
    var kind = kind(root, scanned, bytes, context);
    if (context.layout() != null
        && !ReceiptStore.imported(context.layout(), context.id())
        && kind instanceof StoredReceipt.Kind.Apply
        && PlanPaths.imported(context.layout(), planId)) {
      throw root.member("plan_id").mismatch("must not apply an imported plan");
    }
    return kind;
  }

  /// A shared apply records the undo order even when the transaction fails.
  private static void requireOrder(
      Tree root, StoredReceipt.Kind kind, ReceiptReading.Context context) {
    if (kind instanceof StoredReceipt.Kind.Apply && root.has("claims") && !root.has(ROLLBACK_ORDER))
      throw context.abort(Cause.INCONSISTENT, "A shared apply needs " + ROLLBACK_ORDER);
  }

  /// A converted receipt has its original identity in the checked conversion declaration.
  private static Optional<StoredReceipt.ClaimEntry> claimEntry(
      Tree root, ReceiptReading.Context context) {
    var layout = context.layout();
    if (layout == null || !layout.features().contains(WorldFormat.SHARED_CLAIMS)) {
      return Optional.empty();
    }
    String assembly =
        ReceiptStore.imported(layout, context.id())
            ? layout.origin().orElseThrow().scope().assembly()
            : root.member("assembly").string();
    var fingerprint =
        root.optional("claims").map(node -> node.string(FINGERPRINT, "must be a fingerprint"));
    return Optional.of(new StoredReceipt.ClaimEntry(assembly, fingerprint));
  }

  /// Requires the request declaration and `request.json` to agree on presence. A mismatch is a file
  /// layout refusal. An index-only receipt supplies its dimension directly.
  private static StoredReceipt.Request request(
      Tree root, @Nullable RequestFile requestFile, ReceiptReading.Context context) {
    var named =
        requestDeclaration(
            root, requestFile == null ? RequestPresence.UNSENT : RequestPresence.SENT, context);
    if (requestFile == null) return unsent(root);

    var outline = requestFile.outline();
    String fingerprint = sentFingerprint(root, named.orElseThrow());
    WaterWrites runningWater =
        root.optional(RUNNING_WATER)
            .map(node -> WaterWrites.read(node, outline.cellCount(), requestFile.air()))
            .orElse(WaterWrites.NONE);
    return new StoredReceipt.Request.Sent(
        outline.key(), outline.cellCount(), outline.notAfterTick(), fingerprint, runningWater);
  }

  /// Check the declaration against the file inventory before inspecting request contents.
  private static Optional<Tree> requestDeclaration(
      Tree root, RequestPresence presence, ReceiptReading.Context context) {
    var named = root.optional("request");
    if (named.isPresent() && presence == RequestPresence.UNSENT)
      throw context.requestFailure(
          Cause.WRONG_FILES, RECEIPT + " names a request, but the directory holds no " + REQUEST);
    if (named.isEmpty() && presence == RequestPresence.SENT)
      throw context.abort(
          Cause.WRONG_FILES,
          "the directory holds a " + REQUEST + ", but " + RECEIPT + " names no request");
    return named;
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

  /// Requires `rolls_back` exactly for rollback receipts, then validates the fields for the kind.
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

  /// After validating the order's shape, require one entry for every request unit with all indices
  /// in range. A mismatch with the request is an inconsistency between files.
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

  /// Rejects malformed entries and repeated position and cause pairs. The cross-receipt check
  /// requires strict position order and whole units of the original request.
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

  /// Validates a nonempty list of distinct, in-range chunk coordinates. Apply supplies the correct
  /// chunks in sorted order. This reader preserves file order and does not open the plan.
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

  /// Validates a nonempty list of distinct support positions. Apply supplies their order and
  /// ensures they lie outside the request.
  private static List<Position> supports(Tree node) {
    var positions = new LinkedHashSet<Position>();
    for (Tree element : node.array(1)) {
      if (!positions.add(element.position())) {
        throw node.mismatch("holds each position once");
      }
    }

    return List.copyOf(positions);
  }

  /// Streams support positions in file order for a receipt already validated by the store.
  /// Noncanonical JSON on this reread is an [EngineFault].
  static void supports(byte[] receiptBytes, Consumer<Position> positions) {
    try {
      ReceiptScan.scan(receiptBytes, positions, new ReceiptReading.Context(""));
    } catch (Abort e) {
      throw new EngineFault(
          "receipt-was-read-valid", e.refusal().cause().text() + ": " + e.refusal().reason());
    }
  }

  /// Loads supports and rollback order together so a metadata rewrite can preserve them.
  static Unkept unkept(byte[] receiptBytes) {
    var supports = new ArrayList<Position>();
    var metadata = metadata(receiptBytes, supports::add);
    return new Unkept(supports, metadata.order(), metadata.version());
  }

  /// Reads the recorded rollback order, if present. Noncanonical JSON or an invalid order shape on
  /// this reread is an [EngineFault].
  static Optional<List<Integer>> rollbackOrder(byte[] receiptBytes) {
    return metadata(receiptBytes, _ -> {}).order();
  }

  /// The writer's label is kept out of transaction and ownership decisions.
  static String version(byte[] receiptBytes) {
    return metadata(receiptBytes, _ -> {}).version().orElse("unknown");
  }

  /// The small fields retained from a scan that streams support positions.
  private record Metadata(Optional<List<Integer>> order, Optional<String> version) {}

  /// The `rollback_order` of the bytes, as [#rollbackOrder(byte[])] reads it, giving each position
  /// of the `supports` to the consumer on the way.
  private static Metadata metadata(byte[] receiptBytes, Consumer<Position> supports) {
    var context = new ReceiptReading.Context("");
    try {
      ReceiptScan.Scanned scanned = ReceiptScan.scan(receiptBytes, supports, context);

      Tree root = context.tree(scanned.value());
      return new Metadata(
          root.optional(ROLLBACK_ORDER).map(ReceiptFiles::orderOf),
          root.optional(VERSION).map(Tree::nonEmptyString));
    } catch (Abort e) {
      throw new EngineFault(
          "receipt-was-read-valid", e.refusal().cause().text() + ": " + e.refusal().reason());
    }
  }

  /// Strictly ascending positions prove uniqueness during the scan. For unordered input, reparse
  /// the array to check for duplicates after reporting any shape failure.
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
  /// transaction to answer, so it takes no result. A shared index-only change can fail before
  /// publication commits its evidence.
  private static StoredReceipt.Status status(Tree root, RequestPresence presence) {
    Tree state = root.member("state");
    State named = State.of(state);

    return presence == RequestPresence.SENT
        ? sentStatus(root, state, named)
        : indexOnlyStatus(root, named);
  }

  /// A sent receipt's status depends on its recorded answer, even before the request is checked.
  private static StoredReceipt.Status sentStatus(Tree root, Tree state, State named) {
    return root.optional(RESULT)
        .map(answer -> answeredStatus(state, named, result(answer)))
        .orElseGet(() -> unansweredStatus(state, named));
  }

  /// Only a shared claim receipt can fail without sending a request.
  private static StoredReceipt.Status indexOnlyStatus(Tree root, State named) {
    return switch (named) {
      case PREPARED -> new StoredReceipt.Status.Prepared();
      case DONE -> new StoredReceipt.Status.Done(Optional.empty());
      case ROLLED_BACK -> new StoredReceipt.Status.RolledBack(Optional.empty());
      case FAILED -> {
        if (!root.has("claims"))
          throw root.member("state").mismatch("is never failed when it has no request");
        yield new StoredReceipt.Status.FailedUnanswered();
      }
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

  /// Checks the directory name before any disagreement between the otherwise valid files.
  private static void agree(
      String directory,
      StoredReceipt receipt,
      @Nullable RequestFile requestFile,
      ReceiptReading.Context context) {
    checkName(directory, receipt.id(), context);

    if (requestFile != null) {
      agreeWithRequest(receipt, requestFile, context);
    }
  }

  private static void checkName(String directory, String id, ReceiptReading.Context context) {
    if (!id.equals(directory))
      throw context.abort(Cause.MISNAMED, "receipt_id is not the name of the directory");
  }

  /// Compares the request fingerprint before the derived key, then verifies any stored result
  /// against that request.
  private static void agreeWithRequest(
      StoredReceipt receipt, RequestFile request, ReceiptReading.Context context) {
    if (!receipt.requestFingerprint().equals(request.fingerprint())) {
      throw context.requestFailure(
          Cause.INCONSISTENT, "request is not the fingerprint of request.json");
    }
    if (!request.outline().key().equals(receipt.planId() + ":" + receipt.id())) {
      throw context.abort(Cause.INCONSISTENT, "key is not the plan id, a colon and the receipt id");
    }
    if (request.inverse() && !(receipt.kind() instanceof StoredReceipt.Kind.Rollback)) {
      throw context.abort(Cause.INCONSISTENT, "running_water_of requires a rollback receipt");
    }

    resultOf(receipt.status())
        .ifPresent(result -> {
          checkResult(result, request.outline(), request.fingerprint(), context);
          receipt
              .claimEntry()
              .ifPresent(
                  claims -> checkSharedResult(result, claims, request.fingerprint(), context));
        });
  }

  /// New shared results must identify the exact request they answer.
  private static void checkSharedResult(
      TransactionState result,
      StoredReceipt.ClaimEntry claims,
      String fingerprint,
      ReceiptReading.Context context) {
    if (claims.fingerprint().isPresent() && !result.request().records(fingerprint))
      throw context.abort(Cause.INCONSISTENT, "A shared result needs the request fingerprint");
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

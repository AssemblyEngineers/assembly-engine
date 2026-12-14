package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins which refusal a receipt gets when its files break more than one rule: the reader checks
/// them in a fixed order, and the first rule broken is the one reported, whatever else is wrong
/// after it. Each test takes the defects in the order the reader meets them, and for each pair of
/// neighbors reads the receipt with the first alone, with the second alone and with both, so a swap
/// of the two checks changes the refusal of the last read.
class ReceiptFilesReadOrderTest {
  private static final String PLAN = "p-e4747f74a8ae269a";
  private static final String ID = "r-000000000001";
  private static final String OTHER = "r-000000000002";
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String KEY = PLAN + ":" + ID;
  private static final String OTHER_KEY = PLAN + ":" + OTHER;
  private static final String ZEROS = "sha256:" + "0".repeat(64);
  private static final String ONES = "sha256:" + "1".repeat(64);
  private static final String RECEIPT_JSON = "receipt.json ";

  // An edit with this value removes the member, and an edit of this member removes `request.json`
  // from the directory.
  private static final String GONE = "<gone>";
  private static final String REQUEST_FILE = "@request.json";

  @Test
  void checksCanonicalFilesAndRequestModelBeforeReceiptSchema() {
    byte[] invalidReceipt = "{".getBytes(StandardCharsets.UTF_8);
    byte[] invalidRequest = "{".getBytes(StandardCharsets.UTF_8);
    byte[] invalidModel = "{}".getBytes(StandardCharsets.UTF_8);
    byte[] invalidSchema = "{}".getBytes(StandardCharsets.UTF_8);
    byte[] validRequest = request(KEY).toBytes();

    assertEquals(
        "receipt.json is not canonical JSON", refusal(invalidReceipt, invalidRequest).reason());
    assertEquals(
        "request.json is not canonical JSON", refusal(invalidSchema, invalidRequest).reason());
    assertEquals(
        "request.json is not a transaction request", refusal(invalidSchema, invalidModel).reason());
    assertEquals(Cause.INVALID_MEMBERS, refusal(invalidSchema, validRequest).cause());
  }

  private static Refusal refusal(byte[] receipt, byte[] request) {
    return assertThrows(
            Abort.class,
            () ->
                ReceiptFiles.read(
                    ID,
                    receipt,
                    new ReceiptFiles.RequestBytes(Optional.of(request)),
                    new ReceiptReading.Context("")))
        .refusal();
  }

  /// A receipt with its files: the raw JSON of each member of `receipt.json` by name, and the bytes
  /// of `request.json` when the directory holds it, as the request with the key `requestKey`.
  private record Files(Map<String, String> members, String requestKey, boolean requestFile) {
    /// The same files with the edits made.
    Files with(Map<String, String> edits) {
      var edited = new TreeMap<>(members);
      boolean file = requestFile;
      for (Map.Entry<String, String> edit : edits.entrySet()) {
        if (edit.getKey().equals(REQUEST_FILE)) {
          file = false;
        } else if (edit.getValue().equals(GONE)) {
          edited.remove(edit.getKey());
        } else {
          edited.put(edit.getKey(), edit.getValue());
        }
      }
      return new Files(edited, requestKey, file);
    }

    /// The refusal of the files read as the directory `directory`.
    Refusal refusal(String directory) {
      var text = new StringBuilder("{");
      String separator = "";
      for (Map.Entry<String, String> member : members.entrySet()) {
        text.append(separator).append('"').append(member.getKey()).append("\":");
        text.append(member.getValue());
        separator = ",";
      }
      byte[] receipt = text.append('}').toString().getBytes(StandardCharsets.UTF_8);
      Optional<byte[]> held =
          requestFile ? Optional.of(request(requestKey).toBytes()) : Optional.empty();

      return assertThrows(
              Abort.class,
              () ->
                  ReceiptFiles.read(
                      directory,
                      receipt,
                      new ReceiptFiles.RequestBytes(held),
                      new ReceiptReading.Context("")))
          .refusal();
    }
  }

  /// A rule the receipt breaks: the edits that break it, and the cause and reason the reader gives
  /// when it is the only one broken.
  private record Defect(String name, Map<String, String> edits, Cause cause, String reason) {
    /// A rule of the schema of `receipt.json`.
    static Defect schema(String name, Map<String, String> edits, String reason) {
      return new Defect(name, edits, Cause.INVALID_MEMBERS, RECEIPT_JSON + reason);
    }
  }

  private static String quoted(String text) {
    return "\"" + text + "\"";
  }

  private static TransactionRequest request(String key) {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var first =
        List.of(
            new Cell(new Position(0, 0, 0), air, stone),
            new Cell(new Position(1, 0, 0), air, stone));
    var second = List.of(new Cell(new Position(2, 0, 0), air, stone));
    return new TransactionRequest(key, OVERWORLD, 1728600, Map.of(), List.of(first, second));
  }

  private static String print(String requestKey) {
    return ReceiptFiles.fingerprint(request(requestKey).toBytes());
  }

  // A prepared apply receipt that names the request in its directory.
  private static Files prepared() {
    var members = new TreeMap<String, String>();
    members.put("kind", quoted("apply"));
    members.put("plan_id", quoted(PLAN));
    members.put("receipt_id", quoted(ID));
    members.put("request", quoted(print(KEY)));
    members.put("server", quoted("sandbox"));
    members.put("state", quoted("prepared"));
    return new Files(members, KEY, true);
  }

  // A receipt that sends no transaction, so it names a dimension and has no `request.json`.
  private static Files indexOnly() {
    return prepared()
        .with(Map.of("request", GONE, "dimension", quoted(OVERWORLD), REQUEST_FILE, GONE));
  }

  private static Files rollback() {
    return prepared().with(Map.of("kind", quoted("rollback"), "rolls_back", quoted(OTHER)));
  }

  // A receipt whose transaction is done, with the mod's answer to the request.
  private static Files done() {
    return prepared().with(Map.of("state", quoted("done"), "result", answer(KEY, 3, ONES)));
  }

  private static String answer(String key, long cells, String fingerprint) {
    var request = new TransactionState.Request.Recorded(fingerprint);
    return json(new TransactionState(key, request, cells, cells, new Progress.Done(10)));
  }

  private static String failedAnswer() {
    var failure = new Failure(FailureCode.FAULT, "the mod broke an invariant", List.of(), 0);
    var progress = new Progress.Failed(failure, 10, List.of());
    var request = new TransactionState.Request.Unrecorded();
    return json(new TransactionState(KEY, request, 3, 0, progress));
  }

  private static String json(TransactionState state) {
    return new String(state.toBytes(), StandardCharsets.UTF_8);
  }

  private static String indexAfter() {
    return "{\"after\":" + quoted(ONES) + "}";
  }

  private static Map<String, String> merged(Map<String, String> first, Map<String, String> second) {
    var edits = new HashMap<>(first);
    edits.putAll(second);
    return edits;
  }

  // Reads the files with the first defect alone, the second alone and both, which the third
  // gives, and expects the refusal of the first defect whenever it is present.
  private static void assertFirstOfPair(Files base, Defect first, Defect second, Files both) {
    String pair = first.name() + " before " + second.name();

    assertRefusal(first, base.with(first.edits()).refusal(ID), pair + ", first alone");
    assertRefusal(second, base.with(second.edits()).refusal(ID), pair + ", second alone");
    assertRefusal(first, both.refusal(ID), pair + ", both");
  }

  private static void assertFirstOfPair(Files base, Defect first, Defect second) {
    Files both = base.with(merged(first.edits(), second.edits()));
    assertFirstOfPair(base, first, second, both);
  }

  private static void assertRefusal(Defect expected, Refusal actual, String pair) {
    assertEquals(expected.cause(), actual.cause(), pair);
    assertEquals(expected.reason(), actual.reason(), pair);
  }

  private static void assertEachNeighborInOrder(Files base, List<Defect> defects) {
    for (int i = 0; i + 1 < defects.size(); i++) {
      assertFirstOfPair(base, defects.get(i), defects.get(i + 1));
    }
  }

  private static Defect missing(String member) {
    return Defect.schema(
        "no " + member, Map.of(member, GONE), "the file must have the member " + member);
  }

  private static Defect receiptIdBad() {
    return Defect.schema(
        "bad receipt_id", Map.of("receipt_id", quoted("x")), "/receipt_id must be a receipt id");
  }

  private static Defect planIdBad() {
    return Defect.schema(
        "bad plan_id", Map.of("plan_id", quoted("x")), "/plan_id must be a plan id");
  }

  private static Defect serverBad() {
    return Defect.schema(
        "bad server", Map.of("server", quoted("A B")), "/server must be a server name");
  }

  private static Defect stateBad() {
    return Defect.schema(
        "bad state",
        Map.of("state", quoted("x")),
        "/state must be prepared, done, failed or rolled_back");
  }

  private static Defect dimensionWithRequest() {
    return Defect.schema(
        "dimension and request",
        Map.of("dimension", quoted(OVERWORLD)),
        "the file has dimension only when it has no request");
  }

  // The members the schema requires are checked in its order, then the members outside it, and
  // then the ids.
  @Test
  void checksTheRequiredMembersThenTheMembersOutsideTheSchemaThenTheIds() {
    List<Defect> defects =
        List.of(
            missing("kind"),
            missing("plan_id"),
            missing("receipt_id"),
            missing("server"),
            missing("state"),
            Defect.schema("unknown member", Map.of("zz", "1"), "/zz is not a member of its object"),
            receiptIdBad(),
            planIdBad());

    assertEachNeighborInOrder(prepared(), defects);
  }

  // An apply receipt that sends a transaction: the ids, whether the directory holds the request
  // the receipt names, then the request, the server, the kind and what only an apply receipt
  // holds, and last the state.
  @Test
  void checksAnApplyReceiptThatSendsATransactionMemberByMember() {
    var noFile = Map.of(REQUEST_FILE, GONE);
    List<Defect> defects =
        List.of(
            planIdBad(),
            new Defect(
                "request without a file",
                noFile,
                Cause.WRONG_FILES,
                "receipt.json names a request, but the directory holds no request.json"),
            Defect.schema(
                "bad request", Map.of("request", quoted("x")), "/request must be a fingerprint"),
            dimensionWithRequest(),
            serverBad(),
            Defect.schema(
                "bad kind", Map.of("kind", quoted("x")), "/kind must be apply or rollback"),
            Defect.schema(
                "rolls_back on an apply",
                Map.of("rolls_back", quoted(OTHER)),
                "the file has rolls_back exactly when it rolls back"),
            Defect.schema(
                "bad supports",
                Map.of("supports", "[]"),
                "/supports must hold at least 1 elements"),
            Defect.schema(
                "bad confirm_chunks",
                Map.of("confirm_chunks", "[]"),
                "/confirm_chunks must hold at least 1 elements"),
            Defect.schema(
                "bad stage", Map.of("stage", "-1"), "/stage must be from 0 to 2147483647"),
            Defect.schema(
                "bad release_chunks",
                Map.of("release_chunks", "[]"),
                "/release_chunks must hold at least 1 elements"),
            stateBad());

    assertEachNeighborInOrder(prepared(), defects);
  }

  // The names of the request member and the request file are compared after the ids and before the
  // members that depend on them are read.
  @Test
  void comparesTheRequestMemberWithTheRequestFileBeforeReadingTheRest() {
    Defect noRequest =
        new Defect(
            "request file without a member",
            Map.of("request", GONE),
            Cause.WRONG_FILES,
            "the directory holds a request.json, but receipt.json names no request");

    assertFirstOfPair(prepared(), planIdBad(), noRequest);
    assertFirstOfPair(prepared(), noRequest, dimensionWithRequest());
    assertFirstOfPair(prepared(), noRequest, serverBad());
  }

  // A receipt that sends no transaction names a dimension and holds no result, stage or supports.
  @Test
  void checksAnIndexOnlyReceiptMemberByMember() {
    List<Defect> defects =
        List.of(
            new Defect(
                "request without a file",
                Map.of("request", quoted(ZEROS)),
                Cause.WRONG_FILES,
                "receipt.json names a request, but the directory holds no request.json"),
            Defect.schema(
                "no dimension",
                Map.of("dimension", GONE),
                "the file needs dimension when it has no request"),
            Defect.schema(
                "result", Map.of("result", "{}"), "the file has result only when it has a request"),
            Defect.schema(
                "stage", Map.of("stage", "1"), "the file has stage only when it has a request"),
            Defect.schema(
                "supports",
                Map.of("supports", "[[0,0,0]]"),
                "the file has supports only when it has a request"),
            Defect.schema(
                "bad dimension",
                Map.of("dimension", quoted("x")),
                "/dimension must be a resource location of at most 256 characters"),
            serverBad(),
            Defect.schema(
                "failed",
                Map.of("state", quoted("failed")),
                "/state is never failed when it has no request"),
            Defect.schema(
                "index of a prepared receipt",
                Map.of("index", indexAfter()),
                "the file has index only when done or rolled_back"));

    assertEachNeighborInOrder(indexOnly(), defects);
  }

  // The members a rollback may not have are checked one after another, after the check that it
  // names the receipt it rolls back and before the name of that receipt.
  @Test
  void checksARollbackReceiptMemberByMember() {
    List<Defect> defects =
        List.of(
            Defect.schema(
                "no rolls_back",
                Map.of("rolls_back", GONE),
                "the file has rolls_back exactly when it rolls back"),
            Defect.schema("stage", Map.of("stage", "0"), "the file a rollback has no stage"),
            Defect.schema(
                "confirm_chunks",
                Map.of("confirm_chunks", "[[0,0]]"),
                "the file a rollback has no confirm_chunks"),
            Defect.schema(
                "release_chunks",
                Map.of("release_chunks", "[[0,0]]"),
                "the file a rollback has no release_chunks"),
            Defect.schema(
                "supports", Map.of("supports", "[[0,0,0]]"), "the file a rollback has no supports"),
            Defect.schema(
                "bad rolls_back",
                Map.of("rolls_back", quoted("x")),
                "/rolls_back must be a receipt id"),
            stateBad());

    assertEachNeighborInOrder(rollback(), defects);
  }

  // The state is read before the result, the result is held to the state, and the index comes
  // last.
  @Test
  void checksTheStateThenTheResultThenTheIndex() {
    Defect result =
        Defect.schema("bad result", Map.of("result", "{}"), "/result must be a transaction state");
    Defect prepared =
        Defect.schema(
            "prepared with a result",
            Map.of("state", quoted("prepared")),
            "/state prepared has no result");
    Defect failedResult =
        Defect.schema(
            "done with a failed result",
            Map.of("result", failedAnswer()),
            "/state needs a done result");
    Defect index =
        Defect.schema("bad index", Map.of("index", "{}"), "/index must have the member after");
    Defect noResult = Defect.schema("no result", Map.of("result", GONE), "/state needs a result");

    assertEachNeighborInOrder(done(), List.of(stateBad(), result, prepared, failedResult, index));
    assertEachNeighborInOrder(done(), List.of(stateBad(), noResult, index));
  }

  // A receipt that is neither done nor rolled back has no index, which is checked before the
  // index is read and after the state has been held to its result.
  @Test
  void checksThatTheIndexBelongsToTheStateAfterTheResultAndBeforeReadingIt() {
    Map<String, String> unfinished = Map.of("state", quoted("prepared"), "result", GONE);
    Defect gate =
        Defect.schema(
            "index of a prepared receipt",
            merged(unfinished, Map.of("index", indexAfter())),
            "the file has index only when done or rolled_back");
    Defect shape =
        Defect.schema("bad index", Map.of("index", "{}"), "/index must have the member after");
    Defect preparedWithResult =
        Defect.schema(
            "prepared with a result",
            Map.of("state", quoted("prepared")),
            "/state prepared has no result");

    assertFirstOfPair(done(), gate, shape, done().with(merged(unfinished, shape.edits())));
    assertFirstOfPair(
        done(),
        preparedWithResult,
        gate,
        done().with(Map.of("state", quoted("prepared"), "index", indexAfter())));
  }

  // The result must be the kind of answer the state says.
  @Test
  void holdsTheResultToTheProgressTheStateNames() {
    var failed = Map.of("state", quoted("failed"));
    var rolledBack = Map.of("state", quoted("rolled_back"), "result", failedAnswer());
    var doneWithFailed = Map.of("result", failedAnswer());

    assertEquals(
        RECEIPT_JSON + "/state needs a failed result", done().with(failed).refusal(ID).reason());
    assertEquals(
        RECEIPT_JSON + "/state needs a done result", done().with(rolledBack).refusal(ID).reason());
    assertEquals(
        RECEIPT_JSON + "/state needs a done result",
        done().with(doneWithFailed).refusal(ID).reason());
  }

  // A receipt that fails the schema, at its first member or its last, is refused for it before its
  // directory is compared with its id.
  @Test
  void checksTheSchemaBeforeTheNameOfTheDirectory() {
    Defect index =
        Defect.schema("bad index", Map.of("index", "{}"), "/index must have the member after");

    assertRefusal(
        serverBad(), prepared().with(serverBad().edits()).refusal(OTHER), "bad server, misnamed");
    assertRefusal(index, done().with(index.edits()).refusal(OTHER), "bad index, misnamed");
  }

  /// What the two files and the directory say, each set right unless a scenario breaks it.
  ///
  /// @param directory the name of the directory
  /// @param requestKey the key of `request.json`
  /// @param declaredKey the key whose request the receipt fingerprints, which is `requestKey` when
  ///   the fingerprint is right
  /// @param resultKey the key of the receipt's result
  /// @param resultCells the count of cells the result answers
  /// @param recorded the fingerprint the result says it accepted
  private record Scenario(
      String directory,
      String requestKey,
      String declaredKey,
      String resultKey,
      long resultCells,
      String recorded) {
    static Scenario sound() {
      return new Scenario(ID, KEY, KEY, KEY, 3, print(KEY));
    }

    Scenario inDirectory(String name) {
      return new Scenario(name, requestKey, declaredKey, resultKey, resultCells, recorded);
    }

    Scenario fingerprinting(String key) {
      return new Scenario(directory, requestKey, key, resultKey, resultCells, recorded);
    }

    Scenario requestedAs(String key) {
      return new Scenario(directory, key, declaredKey, resultKey, resultCells, recorded);
    }

    Scenario answeringKey(String key) {
      return new Scenario(directory, requestKey, declaredKey, key, resultCells, recorded);
    }

    Scenario answeringCells(long cells) {
      return new Scenario(directory, requestKey, declaredKey, resultKey, cells, recorded);
    }

    Scenario recording(String fingerprint) {
      return new Scenario(directory, requestKey, declaredKey, resultKey, resultCells, fingerprint);
    }

    String refusal() {
      Files files =
          new Files(done().members(), requestKey, true)
              .with(
                  Map.of(
                      "request",
                      quoted(print(declaredKey)),
                      "result",
                      answer(resultKey, resultCells, recorded)));

      Refusal broken = files.refusal(directory);
      return broken.cause().text() + " " + broken.reason();
    }
  }

  // Asserts the refusals of the scenario with the first rule broken, with the second, and with
  // both.
  private static void assertFirstOfScenarios(
      Scenario first, String firstRefusal, Scenario second, String secondRefusal, Scenario both) {
    assertEquals(firstRefusal, first.refusal(), "first alone");
    assertEquals(secondRefusal, second.refusal(), "second alone");
    assertEquals(firstRefusal, both.refusal(), "both");
  }

  private static final String MISNAMED = "misnamed receipt_id is not the name of the directory";
  private static final String FINGERPRINT =
      "inconsistent request is not the fingerprint of request.json";
  private static final String REQUEST_KEY =
      "inconsistent key is not the plan id, a colon and the receipt id";
  private static final String RESULT_KEY = "inconsistent result.key is not the key of the request";
  private static final String RESULT_CELLS =
      "inconsistent result.cells is not the count of cells of the request";
  private static final String RESULT_REQUEST =
      "inconsistent result.request is not the receipt's request";

  // The checks that need both files, and the result against the request, run in the order of
  // their requirements; a sound scenario passes them all.
  @Test
  void checksTheDirectoryTheFingerprintTheKeyAndTheResultInOrder() {
    Scenario sound = Scenario.sound();
    var misnamed = sound.inDirectory(OTHER);
    var unfingerprinted = sound.fingerprinting(OTHER_KEY);
    var wrongRequestKey =
        sound.requestedAs(OTHER_KEY).fingerprinting(OTHER_KEY).answeringKey(OTHER_KEY);
    var wrongResultKey = sound.answeringKey(OTHER_KEY);
    var wrongCells = sound.answeringCells(4);
    var wrongRecorded = sound.recording(ZEROS);

    assertFirstOfScenarios(
        misnamed, MISNAMED, unfingerprinted, FINGERPRINT, misnamed.fingerprinting(OTHER_KEY));
    assertFirstOfScenarios(
        unfingerprinted,
        FINGERPRINT,
        wrongRequestKey,
        REQUEST_KEY,
        wrongRequestKey.fingerprinting(KEY));
    assertFirstOfScenarios(
        wrongRequestKey,
        REQUEST_KEY,
        wrongResultKey,
        RESULT_KEY,
        wrongRequestKey.answeringKey(KEY));
    assertFirstOfScenarios(
        wrongResultKey, RESULT_KEY, wrongCells, RESULT_CELLS, wrongResultKey.answeringCells(4));
    assertFirstOfScenarios(
        wrongCells, RESULT_CELLS, wrongRecorded, RESULT_REQUEST, wrongCells.recording(ZEROS));
  }
}

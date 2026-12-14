package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;

/// Pins how the two files of a receipt are read: which requirement is reported when `request.json`
/// is not canonical JSON or not a transaction request, the order the files are checked in, and what
/// the reader keeps of the request.
class ReceiptFilesTest {
  private static final String PLAN = "p-e4747f74a8ae269a";
  private static final String ID = "r-000000000001";

  // Two units, of two cells and of one.
  private static TransactionRequest request() {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var first =
        List.of(
            new Cell(new Position(0, 0, 0), air, stone),
            new Cell(new Position(1, 0, 0), air, stone));
    var second = List.of(new Cell(new Position(2, 0, 0), air, stone));
    return new TransactionRequest(
        PLAN + ":" + ID, "minecraft:overworld", 1728600, Map.of(), List.of(first, second));
  }

  // A prepared receipt of the request bytes, as `receipt.json` holds it.
  private static byte[] receiptOf(byte[] request) {
    var stored =
        new StoredReceipt(
            ID,
            new StoredReceipt.Kind.Apply(List.of()),
            PLAN,
            "sandbox",
            sent(ReceiptFiles.fingerprint(request)),
            new StoredReceipt.Status.Prepared(),
            Optional.empty());
    return ReceiptFiles.receiptBytes(stored, ReceiptFiles.Unkept.NONE);
  }

  // What a receipt keeps of the request, with the fingerprint of its bytes.
  private static StoredReceipt.Request.Sent sent(String fingerprint) {
    return new StoredReceipt.Request.Sent(PLAN + ":" + ID, 3, 1728600, fingerprint);
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  // The receipt read with the request.json that goes with it.
  private static StoredReceipt read(byte[] receipt, byte[] request) {
    return ReceiptFiles.read(
        ID,
        receipt,
        new ReceiptFiles.RequestBytes(Optional.of(request)),
        new ReceiptReading.Context(""));
  }

  private static Refusal broken(byte[] receipt, byte[] request) {
    return assertThrows(Abort.class, () -> read(receipt, request)).refusal();
  }

  @Test
  void keepsOnlyTheKeyTheCountOfCellsAndTheLastTickOfTheRequest() {
    byte[] request = request().toBytes();

    StoredReceipt read = read(receiptOf(request), request);

    assertEquals(sent(ReceiptFiles.fingerprint(request)), read.request());
    assertEquals("sandbox", read.server());
    assertEquals(ReceiptFiles.fingerprint(request), read.requestFingerprint());
  }

  // An index-only receipt, as `receipt.json` holds it in the state `done`.
  private static StoredReceipt indexOnly(StoredReceipt.Status status) {
    return new StoredReceipt(
        ID,
        new StoredReceipt.Kind.Apply(
            List.of(new StoredReceipt.ConfirmChunk(0, 0)),
            OptionalInt.empty(),
            List.of(new StoredReceipt.ConfirmChunk(1, 0))),
        PLAN,
        "sandbox",
        new StoredReceipt.Request.Unsent("minecraft:overworld"),
        status,
        Optional.empty());
  }

  // A receipt that sends no transaction names its dimension and holds no request, no
  // result, no stage and no supports, and is read back as written.
  @Test
  void readsAndWritesAnIndexOnlyReceiptWithNoRequestAndNoResult() {
    for (StoredReceipt.Status status :
        List.of(
            new StoredReceipt.Status.Prepared(),
            new StoredReceipt.Status.Done(Optional.empty()),
            new StoredReceipt.Status.RolledBack(Optional.empty()))) {
      StoredReceipt receipt = indexOnly(status);
      byte[] written = ReceiptFiles.receiptBytes(receipt, ReceiptFiles.Unkept.NONE);

      assertFalse(new String(written, StandardCharsets.UTF_8).contains("\"request\""));
      assertEquals(
          receipt,
          ReceiptFiles.read(
              ID,
              written,
              new ReceiptFiles.RequestBytes(Optional.empty()),
              new ReceiptReading.Context("")));
    }
  }

  // An index-only receipt keeps no answer of the mod, and is never failed.
  @Test
  void refusesAnIndexOnlyReceiptThatHasAResultOrFailed() {
    String done =
        new String(
            ReceiptFiles.receiptBytes(
                indexOnly(new StoredReceipt.Status.Done(Optional.empty())),
                ReceiptFiles.Unkept.NONE),
            StandardCharsets.UTF_8);

    assertEquals(
        Cause.INVALID_MEMBERS,
        assertThrows(
                Abort.class,
                () ->
                    ReceiptFiles.read(
                        ID,
                        bytes(done.replace("\"server\"", "\"result\":{},\"server\"")),
                        new ReceiptFiles.RequestBytes(Optional.empty()),
                        new ReceiptReading.Context("")))
            .refusal()
            .cause());
    assertEquals(
        Cause.INVALID_MEMBERS,
        assertThrows(
                Abort.class,
                () ->
                    ReceiptFiles.read(
                        ID,
                        bytes(done.replace("\"done\"", "\"failed\"")),
                        new ReceiptFiles.RequestBytes(Optional.empty()),
                        new ReceiptReading.Context("")))
            .refusal()
            .cause());
  }

  // The receipt names a request exactly when its directory holds a request.json.
  @Test
  void refusesAReceiptWhoseRequestFileDisagreesWithItsRequestMember() {
    byte[] request = request().toBytes();
    byte[] indexOnly =
        ReceiptFiles.receiptBytes(
            indexOnly(new StoredReceipt.Status.Done(Optional.empty())), ReceiptFiles.Unkept.NONE);

    assertEquals(
        Cause.WRONG_FILES,
        assertThrows(
                Abort.class,
                () ->
                    ReceiptFiles.read(
                        ID,
                        indexOnly,
                        new ReceiptFiles.RequestBytes(Optional.of(request)),
                        new ReceiptReading.Context("")))
            .refusal()
            .cause());
    assertEquals(
        Cause.WRONG_FILES,
        assertThrows(
                Abort.class,
                () ->
                    ReceiptFiles.read(
                        ID,
                        receiptOf(request),
                        new ReceiptFiles.RequestBytes(Optional.empty()),
                        new ReceiptReading.Context("")))
            .refusal()
            .cause());
  }

  // The layout, the order of members and a final newline are not canonical.
  @Test
  void refusesRequestBytesThatAreNotCanonicalJsonAsR_RCPT_10() {
    String canonical = new String(request().toBytes(), StandardCharsets.UTF_8);

    for (String text :
        List.of(
            canonical + "\n",
            canonical.replace("\"key\":", "\"key\": "),
            canonical.replace(
                "\"dimension\":\"minecraft:overworld\",\"key\":\"" + PLAN + ":" + ID + "\"",
                "\"key\":\"" + PLAN + ":" + ID + "\",\"dimension\":\"minecraft:overworld\""),
            canonical.replace("1728600", "1.7286e6"),
            canonical.substring(0, canonical.length() - 1),
            "")) {
      byte[] request = bytes(text);

      Refusal broken = broken(receiptOf(request), request);

      assertEquals(Cause.NOT_CANONICAL, broken.cause(), text);
      assertEquals("request.json is not canonical JSON", broken.reason(), text);
    }
  }

  // Canonical JSON that is not a transaction request.
  @Test
  void refusesCanonicalJsonThatIsNotATransactionRequestAsR_RCPT_11() {
    String canonical = new String(request().toBytes(), StandardCharsets.UTF_8);

    for (String text :
        List.of(
            "[]",
            "{}",
            canonical.replace("\"masks\":{},", ""),
            canonical.substring(0, canonical.length() - 1) + ",\"zz\":1}",
            canonical.replace("\"units\":[[", "\"units\":[[],["),
            canonical.replace("\"not_after_tick\":1728600", "\"not_after_tick\":-1"),
            canonical.replace("\"at\":[0,0,0]", "\"at\":[0,0]"),
            canonical.replace("minecraft:stone", "Minecraft:Stone"))) {
      byte[] request = bytes(text);

      Refusal broken = broken(receiptOf(request), request);

      assertEquals(Cause.INVALID_MEMBERS, broken.cause(), text);
      assertEquals("request.json is not a transaction request", broken.reason(), text);
    }
  }

  // A body that breaks the schema and is not canonical further on is
  // reported as not canonical, as it is when the schema is checked after the canonical form.
  @Test
  void reportsBytesThatAreNotCanonicalBeforeAMemberThatBreaksTheSchema() {
    String canonical = new String(request().toBytes(), StandardCharsets.UTF_8);
    byte[] request = bytes(canonical.replace("\"masks\":{}", "\"masks\":[]") + "\n");

    Refusal broken = broken(receiptOf(request), request);

    assertEquals(Cause.NOT_CANONICAL, broken.cause());
    assertEquals("request.json is not canonical JSON", broken.reason());
  }

  // An apply receipt keeps the chunks of its plan's confirm cells as written.
  @Test
  void readsTheConfirmChunksOfAnApplyReceipt() {
    byte[] request = request().toBytes();
    String receipt = new String(receiptOf(request), StandardCharsets.UTF_8);

    StoredReceipt read =
        read(bytes("{\"confirm_chunks\":[[-1,5],[0,0]]," + receipt.substring(1)), request);

    assertEquals(
        new StoredReceipt.Kind.Apply(
            List.of(new StoredReceipt.ConfirmChunk(-1, 5), new StoredReceipt.ConfirmChunk(0, 0))),
        read.kind());
  }

  // An apply receipt keeps its stage as written, and writes it back.
  @Test
  void readsAndWritesTheStageOfAnApplyReceipt() {
    byte[] request = request().toBytes();
    String receipt = new String(receiptOf(request), StandardCharsets.UTF_8);

    byte[] staged = bytes(receipt.replace("\"state\":", "\"stage\":3,\"state\":"));

    StoredReceipt read = read(staged, request);

    assertEquals(new StoredReceipt.Kind.Apply(List.of(), OptionalInt.of(3)), read.kind());
    assertArrayEquals(staged, ReceiptFiles.receiptBytes(read, ReceiptFiles.Unkept.NONE));
  }

  // A stage below 0 or one that is not an integer, and a rollback receipt's
  // stage, break the schema of receipt.json.
  @Test
  void refusesAStageThatIsNotAnIndexAndAStageOnARollbackReceipt() {
    byte[] request = request().toBytes();
    String receipt = new String(receiptOf(request), StandardCharsets.UTF_8);

    for (String stage : List.of("-1", "\"1\"", "null")) {
      byte[] bytes = bytes(receipt.replace("\"state\":", "\"stage\":" + stage + ",\"state\":"));

      assertEquals(Cause.INVALID_MEMBERS, broken(bytes, request).cause(), stage);
    }

    String rollback =
        receipt
            .replace("\"kind\":\"apply\"", "\"kind\":\"rollback\"")
            .replace("\"server\":", "\"rolls_back\":\"r-000000000001\",\"server\":")
            .replace("\"state\":", "\"stage\":0,\"state\":");

    assertEquals(Cause.INVALID_MEMBERS, broken(bytes(rollback), request).cause());
  }

  // The reader accepts the supports outside the request of an apply receipt
  // and keeps none of them, and `supports` reads them back as written.
  @Test
  void acceptsTheSupportsOfAnApplyReceiptAndReadsThemBackOnRequest() {
    byte[] request = request().toBytes();
    String receipt = new String(receiptOf(request), StandardCharsets.UTF_8);
    byte[] withSupports =
        bytes(receipt.substring(0, receipt.length() - 1) + ",\"supports\":[[0,-1,0],[3,0,0]]}");

    StoredReceipt read = read(withSupports, request);

    assertEquals(new StoredReceipt.Kind.Apply(List.of()), read.kind());
    assertEquals(List.of(new Position(0, -1, 0), new Position(3, 0, 0)), supportsOf(withSupports));
    assertEquals(List.of(), supportsOf(receiptOf(request)));
  }

  // The positions `supports` gives of the bytes of a receipt.
  private static List<Position> supportsOf(byte[] receipt) {
    var positions = new ArrayList<Position>();
    ReceiptFiles.supports(receipt, positions::add);
    return positions;
  }

  // Bytes that are not canonical are refused as such, wherever they are, before
  // a `supports` that breaks the schema.
  @Test
  void reportsBytesThatAreNotCanonicalBeforeSupportsThatBreakTheSchema() {
    byte[] request = request().toBytes();
    String receipt = new String(receiptOf(request), StandardCharsets.UTF_8);
    String open = receipt.substring(0, receipt.length() - 1);

    for (String ending : List.of("}\n", "} ", "}x")) {
      byte[] bytes = bytes(open + ",\"supports\":[[0,0]]" + ending);

      assertEquals(Cause.NOT_CANONICAL, broken(bytes, request).cause(), ending);
    }
  }

  // The supports that apply writes are in ascending order, which shows that none is
  // twice, and any other order that holds a position once is as valid.
  @Test
  void acceptsSupportsInAnyOrderThatHoldsEachPositionOnce() {
    byte[] request = request().toBytes();
    String receipt = new String(receiptOf(request), StandardCharsets.UTF_8);
    String open = receipt.substring(0, receipt.length() - 1);

    for (String supports :
        List.of("[[3,0,0],[0,-1,0]]", "[[0,-1,0],[0,-1,1],[1,-1,0]]", "[[1,-1,0],[0,-1,0]]")) {
      byte[] bytes = bytes(open + ",\"supports\":" + supports + "}");

      assertEquals(new StoredReceipt.Kind.Apply(List.of()), read(bytes, request).kind());
    }
  }

  // Positions out of ascending order are read again as a value, but a member that is also out of
  // shape is refused by the shape, as the member and not as the position the second read finds.
  @Test
  void refusesSupportsOutOfShapeAndOutOfOrderForTheirShape() {
    byte[] request = request().toBytes();
    String receipt = new String(receiptOf(request), StandardCharsets.UTF_8);
    String open = receipt.substring(0, receipt.length() - 1);
    byte[] bytes = bytes(open + ",\"supports\":[[1,0,0],[0,0,0],\"x\"]}");

    Refusal refusal = broken(bytes, request);

    assertEquals(Cause.INVALID_MEMBERS, refusal.cause());
    assertEquals("receipt.json /supports must be a position of three integers", refusal.reason());
  }

  // `supports` out of the schema's shape, or on a rollback receipt, breaks the schema of
  // receipt.json.
  @Test
  void refusesSupportsOutOfShapeOrOnARollbackAsR_RCPT_7() {
    byte[] request = request().toBytes();
    String receipt = new String(receiptOf(request), StandardCharsets.UTF_8);
    String open = receipt.substring(0, receipt.length() - 1);

    for (String supports :
        List.of(
            "[]",
            "[[0,0,0],[0,0,0]]",
            "[[1,0,0],[0,0,0],[1,0,0]]",
            "[[0,0]]",
            "[[0,0,0,0]]",
            "[[0,\"0\",0]]",
            "[[[0],0,0]]",
            "[{}]",
            "[0]",
            "{}")) {
      byte[] bytes = bytes(open + ",\"supports\":" + supports + "}");

      assertEquals(Cause.INVALID_MEMBERS, broken(bytes, request).cause(), supports);
    }

    // The same rollback receipt is read without the member, so only the member refuses it.
    String rollback =
        receipt
            .replace("\"kind\":\"apply\"", "\"kind\":\"rollback\"")
            .replace(",\"server\":", ",\"rolls_back\":\"r-000000000002\",\"server\":");
    read(bytes(rollback), request);

    assertEquals(
        Cause.INVALID_MEMBERS,
        broken(
                bytes(rollback.substring(0, rollback.length() - 1) + ",\"supports\":[[0,0,0]]}"),
                request)
            .cause());
  }

  // `confirm_chunks` out of the schema's shape, or on a rollback receipt, breaks the
  // schema of receipt.json.
  @Test
  void refusesConfirmChunksOutOfShapeOrOnARollbackAsR_RCPT_7() {
    byte[] request = request().toBytes();
    String receipt = new String(receiptOf(request), StandardCharsets.UTF_8);

    for (String chunks :
        List.of("[]", "[[0,0],[0,0]]", "[[0]]", "[[0,0,0]]", "[[1875001,0]]", "[[0,-1875001]]")) {
      byte[] bytes = bytes("{\"confirm_chunks\":" + chunks + "," + receipt.substring(1));

      assertEquals(Cause.INVALID_MEMBERS, broken(bytes, request).cause(), chunks);
    }

    // The same rollback receipt is read without the member, so only the member refuses it.
    String rollback =
        receipt
            .replace("\"kind\":\"apply\"", "\"kind\":\"rollback\"")
            .replace(",\"server\":", ",\"rolls_back\":\"r-000000000002\",\"server\":");
    read(bytes(rollback), request);

    assertEquals(
        Cause.INVALID_MEMBERS,
        broken(bytes("{\"confirm_chunks\":[[0,0]]," + rollback.substring(1)), request).cause());
  }

  // A prepared apply receipt that keeps the release chunks, as `receipt.json` holds it.
  private static byte[] releasingReceipt(
      byte[] request, List<StoredReceipt.ConfirmChunk> confirmChunks) {
    var stored =
        new StoredReceipt(
            ID,
            new StoredReceipt.Kind.Apply(
                confirmChunks,
                OptionalInt.empty(),
                List.of(
                    new StoredReceipt.ConfirmChunk(-1, 5), new StoredReceipt.ConfirmChunk(0, 0))),
            PLAN,
            "sandbox",
            sent(ReceiptFiles.fingerprint(request)),
            new StoredReceipt.Status.Prepared(),
            Optional.empty());
    return ReceiptFiles.receiptBytes(stored, ReceiptFiles.Unkept.NONE);
  }

  // An apply receipt keeps the chunks its releases retire records in as
  // written, beside the chunks of its confirm cells, and writes them back; one with none has no
  // member.
  @Test
  void readsAndWritesTheReleaseChunksOfAnApplyReceipt() {
    byte[] request = request().toBytes();
    byte[] written = releasingReceipt(request, List.of(new StoredReceipt.ConfirmChunk(2, 2)));

    StoredReceipt read = read(written, request);

    assertEquals(
        new StoredReceipt.Kind.Apply(
            List.of(new StoredReceipt.ConfirmChunk(2, 2)),
            OptionalInt.empty(),
            List.of(new StoredReceipt.ConfirmChunk(-1, 5), new StoredReceipt.ConfirmChunk(0, 0))),
        read.kind());

    String text = new String(written, StandardCharsets.UTF_8);
    assertTrue(text.contains("\"confirm_chunks\":[[2,2]]"), text);
    assertTrue(text.contains("\"release_chunks\":[[-1,5],[0,0]]"), text);
    assertArrayEquals(written, ReceiptFiles.receiptBytes(read, ReceiptFiles.Unkept.NONE));
    assertFalse(new String(receiptOf(request), StandardCharsets.UTF_8).contains("release_chunks"));
  }

  // `release_chunks` out of the schema's shape, or on a rollback receipt, breaks the
  // schema of receipt.json.
  @Test
  void refusesReleaseChunksOutOfShapeOrOnARollbackAsR_RCPT_7() {
    byte[] request = request().toBytes();
    String receipt = new String(releasingReceipt(request, List.of()), StandardCharsets.UTF_8);

    for (String chunks :
        List.of("[]", "[[0,0],[0,0]]", "[[0]]", "[[0,0,0]]", "[[1875001,0]]", "[[0,-1875001]]")) {
      byte[] bytes = bytes(receipt.replace("[[-1,5],[0,0]]", chunks));

      assertEquals(Cause.INVALID_MEMBERS, broken(bytes, request).cause(), chunks);
    }

    // The same rollback receipt is read without the member, so only the member refuses it.
    String rollback =
        new String(receiptOf(request), StandardCharsets.UTF_8)
            .replace("\"kind\":\"apply\"", "\"kind\":\"rollback\"")
            .replace(",\"server\":", ",\"rolls_back\":\"r-000000000002\",\"server\":");
    read(bytes(rollback), request);

    String withMember =
        receipt
            .replace("\"kind\":\"apply\"", "\"kind\":\"rollback\"")
            .replace(",\"server\":", ",\"rolls_back\":\"r-000000000002\",\"server\":");

    assertEquals(Cause.INVALID_MEMBERS, broken(bytes(withMember), request).cause());
  }

  // The receipt.json is checked for its form, then
  // request.json for its form and its schema, and then receipt.json for its schema.
  @Test
  void checksTheFilesInTheOrderOfTheirRequirements() {
    byte[] good = request().toBytes();
    byte[] notCanonical = bytes("{ }");
    byte[] notARequest = bytes("{}");
    byte[] receiptNotCanonical = bytes("{ }");
    byte[] receiptNotASchema = bytes("{}");

    assertEquals(
        "receipt.json is not canonical JSON", broken(receiptNotCanonical, notCanonical).reason());
    assertEquals(
        "request.json is not canonical JSON", broken(receiptNotASchema, notCanonical).reason());
    assertEquals(
        "request.json is not a transaction request",
        broken(receiptNotASchema, notARequest).reason());
    assertEquals(
        "receipt.json the file must have the member kind",
        broken(receiptNotASchema, good).reason());
  }
}

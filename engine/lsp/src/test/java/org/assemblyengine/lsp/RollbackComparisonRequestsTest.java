package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.stream.IntStream;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.RestorationComparison.At;
import org.assemblyengine.engine.editor.RestorationComparison.Compared;
import org.assemblyengine.engine.editor.RestorationComparison.Query;
import org.assemblyengine.engine.editor.RestorationComparison.Reason;
import org.assemblyengine.engine.editor.RestorationComparison.Receipt;
import org.assemblyengine.engine.editor.RestorationComparison.Unavailable;
import org.assemblyengine.lsp.LspSession.Failure;
import org.assemblyengine.lsp.LspSession.Success;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Tests the comparison request boundary independently of the site's saved evidence.
class RollbackComparisonRequestsTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String SERVER = "sandbox-test_2";
  private static final String SNAPSHOT = "a1".repeat(32);
  private static final String FINGERPRINT = "sha256:" + "b2".repeat(32);
  private static final String REVERSAL = "r-000000000018";
  private static final String ORIGINAL = "r-000000000002";
  private static final String INDEX_ONLY = "r-000000000024";
  private static final String INDEX_ORIGINAL = "r-000000000013";

  @Test
  void preservesReversalOrderAndProjectsComparedOffTheReader() {
    var params = params();
    var work = new ArrayList<Runnable>();
    var reply =
        RollbackComparisonRequests.start(
            params,
            work::add,
            query -> {
              assertEquals(
                  new Query(
                      PLAN,
                      SERVER,
                      SNAPSHOT,
                      List.of(
                          new Receipt(INDEX_ONLY, INDEX_ORIGINAL, Optional.empty()),
                          new Receipt(REVERSAL, ORIGINAL, Optional.of(FINGERPRINT)))),
                  query);
              return new Compared(
                  "minecraft:overworld",
                  4_294_967_296L,
                  10,
                  3,
                  2,
                  List.of(new At(-5, 60, 2), new At(Integer.MAX_VALUE, -7, Integer.MIN_VALUE)));
            });

    assertFalse(reply.isDone());
    assertEquals(1, work.size());
    work.getFirst().run();
    assertEquals(
        new Success(
            with(
                params,
                Map.of(
                    "outcome", new JsonString("compared"),
                    "dimension", new JsonString("minecraft:overworld"),
                    "tick", new JsonInteger(4_294_967_296L),
                    "compared", new JsonInteger(10),
                    "different", new JsonInteger(3),
                    "left", new JsonInteger(2),
                    "examples",
                        new JsonArray(List.of(at(-5, 60, 2), at(2147483647, -7, -2147483648)))))),
        reply.join());
  }

  @ParameterizedTest
  @CsvSource({
    "RECEIPTS, receipts",
    "SNAPSHOT, snapshot",
    "DIMENSION, dimension",
    "EARLY, early",
    "COVERAGE, coverage",
    "OVERLAP, overlap",
    "LIMIT, limit",
    "UNREADABLE, unreadable"
  })
  void unavailableEchoesOnlyIdentityAndReason(Reason reason, String word) {
    var params = params();
    var reply =
        RollbackComparisonRequests.start(params, Runnable::run, _ -> new Unavailable(reason));
    assertEquals(unavailable(params, word), reply.join());
  }

  @Test
  void reportsReadFailureWithoutLeakingItsPath() {
    var params = params();
    var reply =
        RollbackComparisonRequests.start(
            params,
            Runnable::run,
            _ -> {
              throw new EngineIoException("receipts", "reading the directory", new IOException());
            });
    assertEquals(unavailable(params, "unreadable"), reply.join());
  }

  @Test
  void unexpectedFailuresNeverProduceAComparisonResult() {
    var failure = new IllegalStateException("comparison failed");
    var reply =
        RollbackComparisonRequests.start(
            params(),
            Runnable::run,
            _ -> {
              throw failure;
            });
    assertSame(failure, assertThrows(CompletionException.class, reply::join).getCause());
  }

  @Test
  void rejectsMissingExtraAndMalformedTopLevelMembersBeforeDispatch() {
    for (JsonValue shape :
        List.of(JsonNull.NULL, new JsonArray(List.of()), new JsonObject(Map.of()))) {
      rejects(shape);
    }
    var params = params();
    for (String required : params.members().keySet()) {
      var fields = new HashMap<>(params.members());
      fields.remove(required);
      rejects(new JsonObject(fields));
      rejects(with(params, Map.of(required, JsonNull.NULL)));
    }
    rejects(with(params, Map.of("path", new JsonString("site.ae"))));
    rejects(with(params, Map.of("plan_id", new JsonString("p-0123456789ABCDEf"))));
    rejects(with(params, Map.of("server", new JsonString("Sandbox"))));
    rejects(with(params, Map.of("server", new JsonString("a".repeat(65)))));
    rejects(with(params, Map.of("snapshot", new JsonString("sha256:" + SNAPSHOT))));
    rejects(with(params, Map.of("snapshot", new JsonString("a1"))));
    rejects(with(params, Map.of("receipts", new JsonObject(Map.of()))));
    rejects(paramsWithReceipts(List.of()));
  }

  @Test
  void rejectsMalformedReceiptObjectsBeforeDispatch() {
    var receipt = receipt(REVERSAL, ORIGINAL);
    for (JsonValue item :
        List.of(
            JsonNull.NULL,
            new JsonObject(Map.of("receipt_id", new JsonString(REVERSAL))),
            with(receipt, Map.of("receipt_id", new JsonInteger(18))),
            with(receipt, Map.of("rolls_back", new JsonString("r-00000000002"))),
            with(receipt, Map.of("path", new JsonString("request.json"))),
            with(receipt, Map.of("request", JsonNull.NULL)),
            with(receipt, Map.of("request", new JsonInteger(1))),
            with(receipt, Map.of("request", new JsonString(SNAPSHOT))),
            with(receipt, Map.of("request", new JsonString("sha256:" + "AB".repeat(32)))),
            with(
                receipt,
                Map.of("request", new JsonString(FINGERPRINT), "extra", new JsonInteger(1))))) {
      rejects(paramsWithReceipts(List.of(item)));
    }
  }

  @Test
  void requiresReceiptIdsToBeDistinctAcrossBothRoles() {
    var receipt = receipt(REVERSAL, ORIGINAL);
    for (var conflicting :
        List.of(
            receipt(REVERSAL, INDEX_ORIGINAL),
            receipt(INDEX_ONLY, ORIGINAL),
            receipt(INDEX_ONLY, REVERSAL))) {
      rejects(paramsWithReceipts(List.of(receipt, conflicting)));
    }
    rejects(paramsWithReceipts(List.of(receipt(REVERSAL, REVERSAL))));
  }

  @Test
  void acceptsExactlyTheReceiptLimitAndRejectsOneMore() {
    List<JsonValue> receipts =
        IntStream.range(0, 4097)
            .<JsonValue>mapToObj(index -> receipt(id(index), id(4097 + index)))
            .toList();
    var params = paramsWithReceipts(receipts.subList(0, 4096));
    var reply =
        RollbackComparisonRequests.start(
            params,
            Runnable::run,
            query -> {
              assertEquals(4096, query.receipts().size());
              return new Unavailable(Reason.RECEIPTS);
            });
    assertEquals(unavailable(params, "receipts"), reply.join());
    rejects(paramsWithReceipts(receipts));
  }

  private static void rejects(JsonValue params) {
    var reply =
        RollbackComparisonRequests.start(
            params,
            _ -> fail("invalid parameters queued work"),
            _ -> fail("invalid query executed"));
    assertEquals(new Failure(-32602, "Invalid params"), reply.join());
  }

  private static String id(int value) {
    return String.format(Locale.ROOT, "r-%012d", value);
  }

  private static JsonArray at(int x, int y, int z) {
    return new JsonArray(List.of(new JsonInteger(x), new JsonInteger(y), new JsonInteger(z)));
  }

  private static JsonObject receipt(String reversal, String original) {
    return new JsonObject(
        Map.of("receipt_id", new JsonString(reversal), "rolls_back", new JsonString(original)));
  }

  private static JsonObject params() {
    return paramsWithReceipts(
        List.of(
            receipt(INDEX_ONLY, INDEX_ORIGINAL),
            with(receipt(REVERSAL, ORIGINAL), Map.of("request", new JsonString(FINGERPRINT)))));
  }

  private static JsonObject paramsWithReceipts(List<JsonValue> receipts) {
    return new JsonObject(
        Map.of(
            "plan_id", new JsonString(PLAN),
            "server", new JsonString(SERVER),
            "snapshot", new JsonString(SNAPSHOT),
            "receipts", new JsonArray(receipts)));
  }

  private static Success unavailable(JsonObject params, String reason) {
    return new Success(
        with(
            params,
            Map.of("outcome", new JsonString("unavailable"), "reason", new JsonString(reason))));
  }

  private static JsonObject with(JsonObject base, Map<String, JsonValue> changes) {
    var fields = new HashMap<>(base.members());
    fields.putAll(changes);
    return new JsonObject(fields);
  }
}

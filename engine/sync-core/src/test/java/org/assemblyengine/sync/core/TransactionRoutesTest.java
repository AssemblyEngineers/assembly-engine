package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Pins the routing and the lookup of `GET /v1/transactions/{id}`: which paths and methods reach
/// the transaction routes, the refusals for an id that is not one, an id never accepted and a
/// parameter, and that a state is answered as canonical JSON.
class TransactionRoutesTest {
  private static final String KEY = "site-a:apply:0001";
  private static final String UNKNOWN =
      "tx-c897af7aac679bc013ddd3faeb65cddb7d9283e38c88591bbbea830001e5f38b";

  private static Refusal refusalOf(Reply reply, Route route) {
    return Fixtures.refusal(reply, route);
  }

  private static Request request(String method, String target, String authorization) {
    int question = target.indexOf('?');
    return new Request(
        method,
        question < 0 ? target : target.substring(0, question),
        question < 0 ? "" : target.substring(question + 1),
        authorization,
        ByteBuffer.allocate(0));
  }

  /// The state names the body the mod accepted.
  @Test
  void aTransactionIsAnsweredAsItsStateInCanonicalJson() {
    try (var mod = Harness.over(TxFixtures.game())) {
      TransactionRequest request =
          TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
      mod.post(request);

      Reply reply = mod.get(Harness.idOf(KEY));

      var queued =
          new TransactionState(KEY, TxFixtures.recorded(request), 1, 0, new Progress.Queued());
      assertEquals(200, reply.status());
      assertEquals(new String(queued.toBytes(), StandardCharsets.UTF_8), reply.body());
    }
  }

  @Test
  void anIdTheModNeverAcceptedIsUnknownAndNamesTheParameter() {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply reply = mod.get(UNKNOWN);

      Refusal refusal = refusalOf(reply, Route.GET_TRANSACTION);
      assertEquals(404, reply.status());
      assertEquals(RefusalCode.TRANSACTION_UNKNOWN, refusal.code());
      assertEquals(List.of(new Place.Parameter("id")), refusal.places());
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "tx-1234",
        "tx-C897AF7AAC679BC013DDD3FADDB7D9283E38C88591BBBEA830001E5F38B0000",
        "c897af7aac679bc013ddd3faeb65cddb7d9283e38c88591bbbea830001e5f38b",
        "tx-c897af7aac679bc013ddd3faeb65cddb7d9283e38c88591bbbea830001e5f38b0",
        "tx-g897af7aac679bc013ddd3faeb65cddb7d9283e38c88591bbbea830001e5f38b",
        "tx-c897af7aac679bc013ddd3faeb65cddb7d9283e38c88591bbbea830001e5f38b/restore"
      })
  void anIdThatIsNotTxAnd64LowercaseHexDigitsIsRefusedInvalidMembers(String id) {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply reply = mod.get(id);

      Refusal refusal = refusalOf(reply, Route.GET_TRANSACTION);
      assertEquals(400, reply.status());
      assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
      assertEquals(List.of(new Place.Parameter("id")), refusal.places());
    }
  }

  @Test
  void aLookupWithAParameterIsRefusedAndNamesIt() {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply reply =
          mod.routes.handle(
              request("GET", "/v1/transactions/" + UNKNOWN + "?x=1", "Bearer " + Fixtures.KEY));

      Refusal refusal = refusalOf(reply, Route.GET_TRANSACTION);
      assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
      assertEquals(List.of(new Place.Parameter("x")), refusal.places());
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "GET /v1/transactions",
        "PUT /v1/transactions",
        "DELETE /v1/transactions",
        "POST /v1/info",
        "POST /v1/registry",
        "POST /v1/transactions/tx-1",
        "GET /v1/nothing"
      })
  void aMethodAndPathTheServerDoesNotServeAreRefusedInvalidMembers(String line) {
    try (var mod = Harness.over(TxFixtures.game())) {
      String[] parts = line.split(" ", 2);

      Reply reply = mod.routes.handle(request(parts[0], parts[1], "Bearer " + Fixtures.KEY));

      assertEquals(400, reply.status());
      assertEquals(RefusalCode.INVALID_MEMBERS, refusalOf(reply, Route.GET_TRANSACTION).code());
    }
  }

  @Test
  void bothTransactionRoutesRefuseARequestWithoutTheKeyAndReadNothing() {
    var game = TxFixtures.game();
    try (var mod = Harness.over(game)) {
      Reply lookup = mod.routes.handle(request("GET", "/v1/transactions/" + UNKNOWN, ""));
      Reply submit = mod.routes.handle(request("POST", "/v1/transactions", "Bearer wrong"));

      assertEquals(401, lookup.status());
      assertEquals(401, submit.status());
      assertEquals(List.of(), game.questions());
    }
  }
}

package org.assemblyengine.sync.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.ProtectionList;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// The mod's transaction routes over a fake game with a journal whose flushes a test controls: the
/// whole path from an HTTP-shaped request to cells written, a tick at a time.
final class Harness implements AutoCloseable {
  /// The site that publishes the protections a harness starts with.
  static final String SITE = "harbor";

  final FakeGame game;
  final GatedFlush flush = new GatedFlush();
  final OperatorLog log = new OperatorLog();
  final Transactions transactions;
  private boolean killed;
  final SyncRoutes routes;

  private Harness(FakeGame game, boolean itemDrops, Guards guards, Duration stall) {
    this.game = game;
    var config = new SyncConfig(Fixtures.KEY, 0, Fixtures.SCHEDULE, itemDrops, guards.scratchBox());
    try {
      this.transactions = Transactions.open(game, config, stall, flush, log);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    this.routes = new SyncRoutes(game, config, transactions);
    if (!guards.protections().isEmpty()) {
      Reply published = put(new ProtectionList(SITE, guards.protections(), 1));
      if (published.status() != 200) {
        throw new AssertionError("the protections were not published: " + published.body());
      }
    }
  }

  /// Starts the mod over a game, with no protection and the 30 seconds of stall the contract names.
  static Harness over(FakeGame game) {
    return new Harness(game, false, Guards.NONE, Transactions.STALL);
  }

  /// Starts the mod over a game, with protections published at version 1 and a scratch box, and a
  /// stall.
  static Harness over(FakeGame game, Guards guards, Duration stall) {
    return new Harness(game, false, guards, stall);
  }

  /// Starts the mod over a game with the setting `transaction_item_drops` on.
  static Harness droppingItems(FakeGame game) {
    return new Harness(game, true, Guards.NONE, Transactions.STALL);
  }

  /// Starts the mod over a game with a short stall, so a held flush fails its transaction soon.
  static Harness stallingAfter(FakeGame game, Duration stall) {
    return new Harness(game, false, Guards.NONE, stall);
  }

  /// Sends `PUT /v1/protections` with the list as the body.
  Reply put(ProtectionList list) {
    return put(list.toBytes());
  }

  /// Sends `PUT /v1/protections` with a body.
  Reply put(byte[] body) {
    var request =
        new Request("PUT", "/v1/protections", "", "Bearer " + Fixtures.KEY, ByteBuffer.wrap(body));
    return routes.handle(request);
  }

  /// Sends `POST /v1/transactions` with the request as the body.
  Reply post(TransactionRequest request) {
    return post(request.toBytes());
  }

  /// Sends an inverse with the explicit running water profile.
  Reply postInverse(TransactionRequest request) {
    return routes.handle(
        new Request(
            "POST",
            "/v1/transactions",
            "",
            "Bearer " + Fixtures.KEY,
            ByteBuffer.wrap(request.toBytes()),
            List.of("0.4.0")));
  }

  /// Sends `POST /v1/transactions` with a body.
  Reply post(byte[] body) {
    var request =
        new Request(
            "POST", "/v1/transactions", "", "Bearer " + Fixtures.KEY, ByteBuffer.wrap(body));
    return routes.handle(request);
  }

  /// Sends `GET /v1/transactions/{id}`.
  Reply get(String id) {
    return routes.handle(Fixtures.get("/v1/transactions/" + id));
  }

  /// The state of the transaction of a key, read through the route.
  TransactionState state(String key) {
    Reply reply = get(idOf(key));
    if (reply.status() != 200) {
      throw new AssertionError("no state for " + key + ": " + reply.body());
    }
    Parsed<TransactionState> parsed =
        TransactionState.read(reply.body().getBytes(StandardCharsets.UTF_8));
    return ((Parsed.Accepted<TransactionState>) parsed).value();
  }

  /// The id of the transaction of a key: `tx-` and the digest of the key.
  static String idOf(String key) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
      return "tx-" + HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError("every Java has SHA-256", e);
    }
  }

  /// Kills the server: journal bytes no confirmed flush covered are gone, and so is everything that
  /// was only in the game's memory.
  void kill() throws IOException {
    killed = true;
    flush.kill(0);
    game.crash();
    transactions.close();
  }

  /// Kills the server as [#kill] does, but leaves the first bytes of what was being written.
  void killTearing(int bytes) throws IOException {
    killed = true;
    flush.kill(bytes);
    game.crash();
    transactions.close();
  }

  /// Stops the server as the game's controlled stop does, unless it was killed, which says nothing.
  /// A flush or a cut that a failed test left held goes first, so closing the journal cannot wait
  /// for ever.
  @Override
  public void close() {
    flush.releaseAll();
    if (!killed) {
      transactions.stopping();
    }
    transactions.close();
  }
}

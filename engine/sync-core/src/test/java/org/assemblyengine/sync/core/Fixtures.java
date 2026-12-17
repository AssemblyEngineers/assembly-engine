package org.assemblyengine.sync.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.Snapshot;

/// Small values the tests of the core share: a configuration, a request and a registry.
final class Fixtures {
  static final String KEY = "correct-horse-battery-staple";
  static final String SCHEDULE = "daily at 04:00";

  private Fixtures() {}

  /// A configuration that declares everything, on a free port.
  static SyncConfig config() {
    return new SyncConfig(
        KEY, 0, SCHEDULE, false, org.assemblyengine.sync.protocol.ScratchBox.Absent.NONE);
  }

  /// The routes over a game, with its journal in the game's directory and no protection.
  static SyncRoutes routes(GameAccess game) {
    return routes(game, () -> false, StreamTrace.NONE);
  }

  /// The same, with streams that end in a `stopped` frame once `stopping` is true and record their
  /// steps in the trace.
  static SyncRoutes routes(GameAccess game, BooleanSupplier stopping, StreamTrace trace) {
    try {
      SyncConfig config = config();
      Transactions transactions =
          Transactions.open(game, config, Transactions.STALL, Journal::force);
      return new SyncRoutes(game, config, transactions, stopping, trace);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// A `POST` that carries the configured key.
  static Request post(String path, byte[] body) {
    return new Request("POST", path, "", "Bearer " + KEY, ByteBuffer.wrap(body));
  }

  /// A `GET` that carries the configured key.
  static Request get(String target) {
    int question = target.indexOf('?');
    String path = question < 0 ? target : target.substring(0, question);
    String query = question < 0 ? "" : target.substring(question + 1);
    return new Request("GET", path, query, "Bearer " + KEY);
  }

  /// The refusal an answer holds, read as the given route's, which fails the test when the body is
  /// not one of its refusals.
  static Refusal refusal(Reply reply, Route route) {
    return accepted(Refusal.read(reply.bytes(), route));
  }

  /// The snapshot an answer holds, which fails the test when the body is not one.
  static Snapshot snapshot(Reply reply) {
    return accepted(Snapshot.read(reply.bytes()));
  }

  private static <T> T accepted(Parsed<T> parsed) {
    if (parsed instanceof Parsed.Accepted<T> accepted) {
      return accepted.value();
    }
    throw new AssertionError("the body is not valid: " + parsed);
  }

  /// A registry of one block with one property.
  static Registry registry() {
    var chest =
        RegistryFixtures.family(
            new Registry.States(
                Map.of("facing", List.of("north", "east")), Map.of("facing", "north")),
            RegistryFixtures.blockEntity());
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), Map.of("minecraft:chest", chest));
  }
}

package org.assemblyengine.lsp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.RestorationComparison;
import org.assemblyengine.engine.editor.RestorationComparison.At;
import org.assemblyengine.engine.editor.RestorationComparison.Compared;
import org.assemblyengine.engine.editor.RestorationComparison.Query;
import org.assemblyengine.engine.editor.RestorationComparison.Reason;
import org.assemblyengine.engine.editor.RestorationComparison.Receipt;
import org.assemblyengine.engine.editor.RestorationComparison.Unavailable;
import org.assemblyengine.lsp.LspSession.Reply;
import org.assemblyengine.lsp.LspSession.Success;

/// The JSON boundary for comparing completed reversals with one saved snapshot.
final class RollbackComparisonRequests {
  static final String METHOD = "ae/receipts/compareRollback";
  private static final Set<String> IDENTITY = Set.of("plan_id", "server", "snapshot", "receipts");

  private RollbackComparisonRequests() {}

  /// The Engine operation on a validated query, with checked local I/O failures.
  @FunctionalInterface
  interface Compare {
    /// Reads and compares the saved evidence named by the query.
    RestorationComparison compare(Query query) throws EngineIoException;
  }

  /// Validates before queuing I/O. The comparison needs only saved evidence, so it neither captures
  /// an editor view nor waits for a compile.
  static CompletableFuture<Reply> start(JsonValue params, Executor worker, Compare compare) {
    if (!(params instanceof JsonObject identity)) {
      return CompletableFuture.completedFuture(EditorRequests.invalid());
    }
    var query = read(identity);
    if (query.isEmpty()) {
      return CompletableFuture.completedFuture(EditorRequests.invalid());
    }
    Query accepted = query.orElseThrow();
    return CompletableFuture.supplyAsync(() -> answer(identity, accepted, compare), worker);
  }

  /// Checks the JSON shape and bounds the receipt array before constructing the domain query.
  private static Optional<Query> read(JsonObject identity) {
    var fields = identity.members();
    if (!fields.keySet().equals(IDENTITY)
        || !(fields.get("plan_id") instanceof JsonString(var planId))
        || !(fields.get("server") instanceof JsonString(var server))
        || !(fields.get("snapshot") instanceof JsonString(var snapshot))
        || !(fields.get("receipts") instanceof JsonArray(var items))
        || items.size() > Query.MAX_RECEIPTS) {
      return Optional.empty();
    }
    try {
      var receipts = new ArrayList<Receipt>(items.size());
      for (JsonValue item : items) {
        receipts.add(readReceipt(item));
      }
      return Optional.of(new Query(planId, server, snapshot, receipts));
    } catch (IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  /// A missing fingerprint identifies an index-only reversal. An explicit null is invalid.
  private static Receipt readReceipt(JsonValue item) {
    if (!(item instanceof JsonObject(var fields))
        || !(fields.get("receipt_id") instanceof JsonString(var id))
        || !(fields.get("rolls_back") instanceof JsonString(var rollsBack))) {
      throw new IllegalArgumentException("Expected receipt identity");
    }
    if (fields.size() == 2) {
      return new Receipt(id, rollsBack, Optional.empty());
    }
    if (fields.size() == 3 && fields.get("request") instanceof JsonString(var request)) {
      return new Receipt(id, rollsBack, Optional.of(request));
    }
    throw new IllegalArgumentException("Unexpected receipt members");
  }

  /// Projects the Engine's outcome. Unexpected failures follow the session's request failure path.
  private static Reply answer(JsonObject identity, Query query, Compare compare) {
    RestorationComparison result;
    try {
      result = compare.compare(query);
    } catch (EngineIoException _) {
      // An I/O failure says nothing about the cells. Its path stays out of the wire result.
      result = new Unavailable(Reason.UNREADABLE);
    }

    // Echo the validated wire values, preserving receipt order and omitted fingerprints.
    var fields = new LinkedHashMap<>(identity.members());
    fields.putAll(
        switch (result) {
          case Compared compared ->
              Map.of(
                  "outcome", new JsonString("compared"),
                  "dimension", new JsonString(compared.dimension()),
                  "tick", new JsonInteger(compared.tick()),
                  "compared", new JsonInteger(compared.compared()),
                  "different", new JsonInteger(compared.different()),
                  "left", new JsonInteger(compared.left()),
                  "examples",
                      new JsonArray(
                          compared.examples().stream()
                              .map(RollbackComparisonRequests::at)
                              .toList()));
          case Unavailable unavailable ->
              Map.of(
                  "outcome", new JsonString("unavailable"),
                  "reason", new JsonString(unavailable.reason().name().toLowerCase(Locale.ROOT)));
        });
    return new Success(new JsonObject(fields));
  }

  private static JsonValue at(At at) {
    return new JsonArray(
        List.of(new JsonInteger(at.x()), new JsonInteger(at.y()), new JsonInteger(at.z())));
  }
}

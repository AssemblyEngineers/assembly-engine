package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Prepares, completes, merges and reads a temporary site's rollback receipt store.
record RollbackReceipts(Path site) {
  static final String PLAN = "p-e4747f74a8ae269a";
  static final String SERVER = "sandbox";

  // Two units of two cells and one, each expecting air, so the reversal has an order to get wrong.
  static TransactionRequest applied(String id) {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    // Not a soil, which a rollback would read before it sends.
    var cobblestone = new Content.Plain("minecraft:cobblestone", Map.of());

    var first =
        List.of(
            new Cell(new Position(0, 0, 0), air, stone),
            new Cell(new Position(1, 0, 0), air, cobblestone));
    var second = List.of(new Cell(new Position(2, 0, 0), air, stone));

    return new TransactionRequest(
        PLAN + ":" + id, "minecraft:overworld", 1728600, Map.of(), List.of(first, second));
  }

  // Writes an apply receipt that is done and merged into the index, as `ae apply` leaves it.
  StoredReceipt appliedReceipt() throws IOException {
    return appliedReceipt(RollbackReceipts::applied, "floor");
  }

  // Writes an apply receipt of the request, done and merged with each cell owned by the element.
  StoredReceipt appliedReceipt(ReceiptStore.RequestBuilder request, String element)
      throws IOException {
    StoredReceipt done = doneReceipt(request);
    var store = new ReceiptStore(site);

    return IndexSites.merge(site, done, IndexSites.plan(PLAN, store.request(done), element));
  }

  // Writes an apply receipt that is done and that the index has not merged.
  StoredReceipt doneReceipt(ReceiptStore.RequestBuilder request) throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared = store.prepare(PLAN, SERVER, List.of(), request);

    return store.complete(prepared, done(prepared, 1728003));
  }

  // The done answer to a prepared receipt's request, as a mod that accepted its body and wrote each
  // of its cells answers it.
  static StoredReceipt.Status.Done done(StoredReceipt prepared, long tick) {
    var request = new TransactionState.Request.Recorded(prepared.requestFingerprint());
    long cells = prepared.request().cellCount();

    return new StoredReceipt.Status.Done(
        new TransactionState(
            prepared.sentRequest().key(), request, cells, cells, new Progress.Done(tick)));
  }

  String receipt(String id) throws IOException {
    return Files.readString(
        site.resolve("receipts/" + id + "/receipt.json"), StandardCharsets.UTF_8);
  }

  List<String> receipts() throws IOException {
    try (var entries = Files.list(site.resolve("receipts"))) {
      return entries.map(entry -> entry.getFileName().toString()).sorted().toList();
    }
  }

  void assertStoreReads() throws IOException {
    assertInstanceOf(Reading.Accepted.class, new ReceiptStore(site).read());
  }
}

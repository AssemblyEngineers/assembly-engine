package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the receipt candidates and validation used by rollback's touched-cell query.
class RollbackDependentsTest {
  private static final String PLAN = "p-e4747f74a8ae269a";
  private static final Position FIRST = new Position(0, 0, 0);
  private static final Position LAST = new Position(1, 0, 0);
  @TempDir Path site;

  private static Rollbacker.Cells cells(String dimension, Set<Position> positions) {
    return new Rollbacker.Cells(dimension, positions, List.of(), Set.of(), Set.of(), Set.of());
  }

  private StoredReceipt sent(ReceiptStore store) throws IOException {
    return store.prepare(
        PLAN,
        "sandbox",
        List.of(),
        id -> {
          var air = new Content.Plain("minecraft:air", Map.of());
          var stone = new Content.Plain("minecraft:stone", Map.of());

          return new TransactionRequest(
              PLAN + ":" + id,
              "minecraft:overworld",
              100,
              Map.of(),
              List.of(List.of(new Cell(FIRST, air, stone), new Cell(LAST, air, stone))));
        });
  }

  private static StoredReceipt done(StoredReceipt receipt) {
    return receipt.withStatus(new StoredReceipt.Status.Done(Optional.empty()));
  }

  private StoredReceipt withBytes(StoredReceipt receipt, String bytes) throws IOException {
    byte[] encoded = bytes.getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve("receipts").resolve(receipt.id()).resolve("request.json"), encoded);

    var sent = receipt.sentRequest();

    return new StoredReceipt(
        receipt.id(),
        receipt.kind(),
        receipt.planId(),
        receipt.server(),
        new StoredReceipt.Request.Sent(
            sent.key(), sent.cellCount(), sent.notAfterTick(), Fingerprint.of(encoded).text()),
        receipt.status(),
        receipt.indexAfter());
  }

  @Test
  void selectsOnlyLaterDoneAppliesAndMatchesDimensionAndEveryCell() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = done(sent(store));
    StoredReceipt later = done(sent(store));
    var overworld = cells("minecraft:overworld", Set.of(LAST));

    assertTrue(RollbackDependents.touchedByStore(store, List.of(later), applied, overworld));
    assertFalse(
        RollbackDependents.touchedByStore(
            store,
            List.of(later),
            applied,
            cells("minecraft:overworld", Set.of(new Position(2, 0, 0)))));
    assertFalse(
        RollbackDependents.touchedByStore(
            store, List.of(later), applied, cells("minecraft:the_nether", Set.of(FIRST))));
    assertFalse(RollbackDependents.touchedByStore(store, List.of(applied), applied, overworld));
    assertFalse(
        RollbackDependents.touchedByStore(
            store,
            List.of(later.withStatus(new StoredReceipt.Status.Prepared())),
            applied,
            overworld));

    var rollback =
        new StoredReceipt(
            later.id(),
            new StoredReceipt.Kind.Rollback(applied.id(), List.of()),
            later.planId(),
            later.server(),
            later.request(),
            later.status(),
            later.indexAfter());

    assertFalse(RollbackDependents.touchedByStore(store, List.of(rollback), applied, overworld));
  }

  @Test
  void validatesTheTailAfterAnEarlyMatchForEveryQuery() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = done(sent(store));
    StoredReceipt later = done(sent(store));
    Path request = site.resolve("receipts").resolve(later.id()).resolve("request.json");
    String valid = Files.readString(request, StandardCharsets.UTF_8);

    for (String bad : List.of(valid.replace("[1,0,0]", "[1,0]"), valid + "\n")) {
      StoredReceipt malformed = withBytes(later, bad);

      for (Rollbacker.Cells query :
          List.of(
              cells("minecraft:overworld", Set.of(FIRST)),
              cells("minecraft:the_nether", Set.of(FIRST)),
              cells("minecraft:overworld", Set.of()),
              cells("minecraft:overworld", Set.of(new Position(9, 0, 0))))) {
        EngineFault fault =
            assertThrows(
                EngineFault.class,
                () -> RollbackDependents.touchedByStore(store, List.of(malformed), applied, query));

        assertEquals("receipt-request-was-read-valid", fault.invariant());
        assertEquals(
            "receipts/"
                + later.id()
                + "/request.json no longer holds a transaction request that the reader accepted",
            fault.getMessage());
      }
    }

    Files.writeString(
        request,
        valid.replace("\"not_after_tick\":100", "\"not_after_tick\":101"),
        StandardCharsets.UTF_8);

    EngineFault changed =
        assertThrows(
            EngineFault.class,
            () ->
                RollbackDependents.touchedByStore(
                    store, List.of(later), applied, cells("minecraft:overworld", Set.of(FIRST))));

    assertEquals("receipt-request-unchanged-since-read", changed.invariant());
  }

  @Test
  void indexOnlyCandidateHasNoRequestToRead() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = done(sent(store));
    StoredReceipt later =
        done(
            store.prepareIndexOnly(
                new ReceiptStore.IndexOnlyInputs(
                    PLAN, "sandbox", "minecraft:overworld", List.of(), List.of()),
                new ReceiptStore.Review(Optional.empty())));

    assertFalse(
        RollbackDependents.touchedByStore(
            store, List.of(later), applied, cells("minecraft:overworld", Set.of(FIRST))));
  }
}

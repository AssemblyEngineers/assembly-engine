package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCause;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCell;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the masks a store keeps for a rollback of a block whose family has both a post and a
/// corner, the one case where a rollback adds two properties, and that the store is read back.
class CornerMaskReceiptTest {
  private static final String STAIRS = "test:posted_stairs";
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STRAIGHT =
      new Content.Plain(STAIRS, Map.of("shape", "straight", "up", "true"));
  private static final Content CORNER =
      new Content.Plain(STAIRS, Map.of("shape", "outer_left", "up", "true"));

  @TempDir Path site;

  // A done apply of the cells, each a unit of its own, whose mask of the block lists nothing.
  private static StoredReceipt applied(ReceiptStore store, Cell... cells) throws IOException {
    var masks = Map.of(STAIRS, new Mask(List.of(), List.of(), List.of()));
    var units = List.of(cells).stream().map(List::of).toList();
    StoredReceipt prepared =
        store.prepare(
            "p-e4747f74a8ae269a",
            "sandbox",
            List.of(),
            id ->
                new TransactionRequest(
                    "p-e4747f74a8ae269a:" + id, "minecraft:overworld", 1728600, masks, units));

    var request = new TransactionState.Request.Recorded(prepared.requestFingerprint());
    long count = prepared.request().cellCount();
    return store.complete(
        prepared,
        new StoredReceipt.Status.Done(
            new TransactionState(
                prepared.sentRequest().key(), request, count, count, new Progress.Done(1728003))));
  }

  private static List<String> rolledBack(
      ReceiptStore store, StoredReceipt applied, LeftCell... left) throws IOException {
    return rollbackMask(store, applied, RequestMasks.Form.WITHOUT_PREDICTED, left).properties();
  }

  private static Mask rollbackMask(
      ReceiptStore store, StoredReceipt applied, RequestMasks.Form form, LeftCell... left)
      throws IOException {
    var extras =
        new ReceiptStore.RollbackExtras(
            List.of(left),
            new ReceiptStore.Review(Optional.of("record".getBytes(StandardCharsets.UTF_8))));
    StoredReceipt rollback =
        store.prepareRollback(
            applied,
            "sandbox",
            1729000,
            Map.of(STAIRS, "up"),
            Map.of(STAIRS, "shape"),
            form,
            extras);

    assertInstanceOf(Reading.Accepted.class, store.read());

    return store.request(rollback).masks().get(STAIRS);
  }

  // Neither property waits for a block that is not written over itself on a server that takes
  // `predicted`, and the store that holds the two is read back.
  @Test
  void predictsThePostAndTheCornerOnAServerThatTakesThem() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store, new Cell(new Position(0, 0, 0), STRAIGHT, CORNER));

    Mask mask = rollbackMask(store, applied, RequestMasks.Form.PREDICTING);

    assertEquals(List.of(), mask.properties());
    assertEquals(List.of("shape", "up"), mask.predicted());
  }

  @Test
  void addsThePostAndTheCornerForABlockNoLongerWrittenOverItself() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied =
        applied(
            store,
            new Cell(new Position(0, 0, 0), STRAIGHT, CORNER),
            new Cell(new Position(1, 0, 0), AIR, STRAIGHT));

    assertEquals(
        List.of("up", "shape"),
        rolledBack(store, applied, new LeftCell(0, 0, 0, LeftCause.CHANGED)));
  }

  @Test
  void addsThePostAloneWhereTheApplyWroteTheBlockOverNoBlockOfItsOwn() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store, new Cell(new Position(0, 0, 0), AIR, STRAIGHT));

    assertEquals(List.of("up"), rolledBack(store, applied));
  }
}

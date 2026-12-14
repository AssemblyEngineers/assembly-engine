package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.plan.BuiltCases;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every drift case under `engine/conformance/fixtures/built-elements` through the engine's
/// judgment of drift. The receipts of a case are the receipts of a store, each with the cells and
/// the masks of its request, and the judgment picks the masks of each live record and compares the
/// content the snapshot holds with the content the record's receipt left, as `ae index diff` does.
/// The store's files and the index's are the judgment's input and not what it decides, so the
/// receipts are held in memory and their cells are walked from the case. The cases are found by
/// listing the directory, so a new case runs without a change here and an empty directory fails.
class BuiltDriftConformanceTest {
  private static final String OVERWORLD = "minecraft:overworld";
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  @TestFactory
  Stream<DynamicTest> everyDriftCase() throws IOException {
    List<BuiltCases.Case> cases =
        BuiltCases.all().stream().filter(each -> !each.records().isEmpty()).toList();
    assertFalse(cases.isEmpty(), "the built elements fixtures hold no drift case");

    return cases.stream().map(each -> dynamicTest(each.name(), () -> run(each)));
  }

  private static void run(BuiltCases.Case each) throws IOException {
    var receipts = new TreeMap<Long, StoredReceipt>();
    var modelled = new LinkedHashMap<String, BuiltCases.Receipt>();
    for (BuiltCases.Receipt receipt : each.receipts()) {
      StoredReceipt stored = stored(receipt);
      receipts.put(stored.number(), stored);
      modelled.put(receipt.id(), receipt);
    }

    var positions = new TreeMap<Long, Set<Position>>();
    for (BuiltCases.Live live : each.records()) {
      positions.computeIfAbsent(number(live.since()), _ -> new LinkedHashSet<>()).add(live.at());
    }

    DriftJudge.Walk walk =
        (receipt, cells) -> {
          BuiltCases.Receipt model = modelled.get(receipt.id());
          model.cells().forEach(at -> cells.accept(new Cell(at, AIR, AIR)));
          Map<String, Mask> masks = each.masks().getOrDefault(receipt.id(), Map.of());

          return new ReceiptStore.Walked(OVERWORLD, masks);
        };
    Map<Long, Map<Position, Equality>> judging =
        DriftJudge.judgingMasks(walk, receipts, positions, OVERWORLD);

    int drifted = 0;
    for (BuiltCases.Live live : each.records()) {
      var record = IndexRecord.live(live.at(), 1, 1, number(live.since()));
      if (DriftJudge.drifted(judging, record, live.found(), live.expected())) {
        drifted++;
      }
    }

    assertEquals(each.expected().get("verdict"), drifted > 0 ? "drifted" : "agrees", "verdict");
    assertEquals(each.expected().get("read"), String.valueOf(each.records().size()), "read");
    assertEquals(each.expected().get("drifted"), String.valueOf(drifted), "drifted");
  }

  private static long number(String id) {
    return Long.parseLong(id.substring("r-".length()));
  }

  // A receipt of the store: an apply that sent a request of the cells, or sent none.
  private static StoredReceipt stored(BuiltCases.Receipt receipt) {
    StoredReceipt.Request request =
        receipt.indexOnly()
            ? new StoredReceipt.Request.Unsent(OVERWORLD)
            : new StoredReceipt.Request.Sent(
                "p-0:" + receipt.id(), receipt.cells().size(), 0, "sha256:" + "0".repeat(64));
    StoredReceipt.Status status =
        receipt.done()
            ? new StoredReceipt.Status.Done(Optional.empty())
            : new StoredReceipt.Status.FailedUnanswered();

    return new StoredReceipt(
        receipt.id(),
        new StoredReceipt.Kind.Apply(new ArrayList<>()),
        "p-0",
        "sandbox",
        request,
        status,
        Optional.empty());
  }
}

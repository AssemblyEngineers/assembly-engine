package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Publishes staged receipts for apply execution and reconciliation tests.
record ApplyReceipts(ApplyFiles files) {
  // A request of the floor plan's units, under the key of the plan id given and the receipt id.
  ReceiptStore.RequestBuilder planRequest(String planId, String plan) throws IOException {
    var read = files.readPlan(planId);
    return id ->
        new TransactionRequest(
            plan + ":" + id, "minecraft:overworld", 1728600, Map.of(), read.cells().units());
  }

  StoredReceipt stageReceipt(String planId, int stage, boolean done) throws IOException {
    var plan = files.readPlan(planId);
    PlanReading.Request request = plan.stage(stage);

    var store = new ReceiptStore(files.site());
    StoredReceipt prepared =
        store.prepareStage(
            new ReceiptStore.ApplyInputs(
                planId, "sandbox", List.of(), List.of(), request.supports(), Optional.empty()),
            request.stageNumber().orElseThrow(),
            new ReceiptStore.Review(Optional.empty()),
            id ->
                new TransactionRequest(
                    planId + ":" + id,
                    request.dimension(),
                    1000,
                    Map.of(),
                    request.cells().units()));

    var recorded = new TransactionState.Request.Recorded(prepared.requestFingerprint());
    long cells = prepared.request().cellCount();
    if (done) {
      var state =
          new TransactionState(
              prepared.sentRequest().key(), recorded, cells, cells, new Progress.Done(2));
      return store.complete(prepared, new StoredReceipt.Status.Done(state));
    }
    var failure = new Failure(FailureCode.EXPECTATION_FAILED, "A cell changed.", List.of(), 0);
    var state =
        new TransactionState(
            prepared.sentRequest().key(),
            recorded,
            cells,
            0,
            new Progress.Failed(failure, 2, List.of()));
    return store.complete(prepared, new StoredReceipt.Status.Failed(state));
  }
}

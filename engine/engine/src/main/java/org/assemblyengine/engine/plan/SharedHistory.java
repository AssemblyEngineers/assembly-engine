package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimHistory;
import org.assemblyengine.engine.plan.cells.HistoryInventory;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;

/// Both world commands check the entire index, including dimensions outside the new bounds.
record SharedHistory(OpenedWorld world, IndexView index, List<StoredReceipt> receipts) {
  /// Check every head against the receipt and acceptance sequence used for this world command.
  static SharedHistory read(OpenedWorld world) throws IOException {
    var receipts = accepted(world, new ReceiptStore(world).read());
    var index = accepted(world, IndexReader.shared(world, receipts));
    HistoryInventory.verifyChecked(world, index, receipts, null);
    return new SharedHistory(world, index, receipts);
  }

  /// Keep the failing evidence path visible in the refusal.
  private static <T> T accepted(OpenedWorld world, Reading<T> reading) throws Refusal {
    if (reading instanceof Reading.Refused<T> invalid) {
      var problem = invalid.refusal();
      throw new Refusal(problem.file().orElse(IndexReader.directory(world)), problem.reason());
    }
    return ((Reading.Accepted<T>) reading).value();
  }

  /// Replay even when the command needs no count of surviving blocks.
  void verify() throws IOException {
    ClaimHistory.applied(world, index, receipts);
  }

  long ownedBlocks(String assembly) throws IOException {
    return ClaimHistory.ownedBlocks(world, index, receipts, assembly);
  }

  /// Take the snapshot after replay, inside the same locked history read.
  Map<String, Fingerprint> inputs(List<OpenedWorld> views, ProtectionShares record) {
    var inputs = new TreeMap<>(HistoryReads.inputs(world));
    for (var view : views) inputs.putAll(view.headerInputs());
    inputs.put(ProtectionShareFile.PATH, Fingerprint.of(ProtectionShareFile.write(record)));
    inputs.put(ActivationDecision.SERVER, Fingerprint.of(ProtectionShareFile.serverBytes(record)));
    return inputs;
  }

  static JsonObject fingerprints(Map<String, Fingerprint> files) {
    var entries = new TreeMap<String, JsonValue>();
    files.forEach((path, print) -> entries.put(path, new JsonString(print.text())));
    return new JsonObject(entries);
  }
}

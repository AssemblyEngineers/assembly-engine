package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;

/// Under the world lock, compare an installed inventory with the full independently checked
/// history. The head files never supply receipt identities, selection or replay inputs.
final class HistoryInventory {
  private HistoryInventory() {}

  /// An earlier inverse can have an empty checked selection. Only a missing selection leaves its
  /// affected paths unknown. The selections must come from the checked numerical transitions.
  static List<HistoryHead> read(OpenedWorld world, Map<String, Set<Chunk>> checkedInverseSpans)
      throws Refusal {
    String directory = IndexReader.directory(world);
    try {
      var receipts = checked(new ReceiptStore(world).read(), directory);
      var index = checked(IndexReader.inventory(world, receipts), directory);
      var history = derive(world, index, receipts, checkedInverseSpans);
      var listed = index.manifest().heads().orElseGet(List::of);
      if (!listed.equals(history.stream().map(HistoryHead::pair).toList())) {
        throw ClaimHistory.refusal(
            directory + "/manifest.json", "history heads differ from replay");
      }
      for (int i = 0; i < history.size(); i++) {
        var head = history.get(i);
        var fingerprint = listed.get(i).fingerprint();
        var bytes = ClaimHistory.checked(world, directory + "/" + head.path(), fingerprint.text());
        head.verify(bytes, fingerprint);
      }
      return history;
    } catch (Refusal e) {
      throw e;
    } catch (EngineIoException e) {
      throw ClaimHistory.refusal(e.path(), String.valueOf(e.getMessage()));
    } catch (IOException e) {
      throw ClaimHistory.refusal(directory, "cannot check ownership history");
    }
  }

  /// Keep the reader's diagnosis and its path in the shared history refusal.
  private static <T> T checked(Reading<T> reading, String directory) throws Refusal {
    return switch (reading) {
      case Reading.Accepted<T>(var value) -> value;
      case Reading.Refused<T>(var reason) ->
          throw ClaimHistory.refusal(reason.file().orElse(directory), reason.reason());
    };
  }

  /// Both activation and replay use the same order. The checked index supplies acceptance numbers,
  /// but only the corresponding receipt pointer determines their place in the history.
  static List<HistoryHead> derive(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> receipts,
      Map<String, Set<Chunk>> checkedInverseSpans)
      throws IOException {
    if (world.features().contains(WorldFormat.SHARED_CLAIMS)) {
      ClaimHistory.read(world, index, receipts);
    } else {
      ClaimHistory.activation(world, index, receipts);
    }
    var codec = new HistoryHeads(world, ClaimHistory.roles(index));
    var history = new ArrayList<HistoryHead>();
    var earlier = new LinkedHashMap<String, StoredReceipt>();
    var selections = new LinkedHashMap<>(checkedInverseSpans);
    int accepted = 0;
    for (var receipt : receipts) {
      var transition = transition(receipt, earlier, selections);
      var head = codec.receipt(receipt, transition);
      if (head.isEmpty()) continue;
      history.add(head.orElseThrow());
      earlier.put(receipt.id(), receipt);
      while (accepted < index.acceptances().size()) {
        var acceptance = index.acceptances().get(accepted);
        if (!acceptance.receipt().equals(receipt.id())) break;
        history.add(codec.acceptance(++accepted, acceptance));
      }
    }
    if (accepted != index.acceptances().size() || !selections.isEmpty()) {
      throw ClaimHistory.refusal(IndexReader.directory(world), "unmatched history transition");
    }
    return List.copyOf(history);
  }

  /// Only a committed inverse can consume a selection. A failed proposal has no head.
  private static HistoryHeads.Transition transition(
      StoredReceipt receipt,
      Map<String, StoredReceipt> earlier,
      Map<String, Set<Chunk>> selections) {
    if (receipt.kind() instanceof StoredReceipt.Kind.Rollback inverse
        && receipt.indexAfter().isPresent()) {
      return new HistoryHeads.Transition(
          Optional.ofNullable(earlier.get(inverse.rollsBack())),
          Optional.ofNullable(selections.remove(receipt.id())));
    }
    return HistoryHeads.Transition.APPLY;
  }
}

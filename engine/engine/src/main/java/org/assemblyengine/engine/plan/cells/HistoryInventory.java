package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.jspecify.annotations.Nullable;

/// Under the world lock, compare an installed inventory with the full independently checked
/// history. The head files never supply receipt identities, selection or replay inputs.
final class HistoryInventory {
  private HistoryInventory() {}

  /// An earlier inverse can have an empty checked selection. Only a missing selection leaves its
  /// affected paths unknown. The selections must come from the checked numerical transitions.
  static List<HistoryHead> read(OpenedWorld world, Map<String, Set<Chunk>> checkedInverseSpans)
      throws IOException {
    String directory = IndexReader.directory(world);
    var inventory = checked(IndexReader.inventory(world), directory);
    var index = inventory.index();
    var history = derive(world, index, inventory.receipts(), checkedInverseSpans);
    verify(world, index, history, null);
    return history;
  }

  /// Settlement has already replayed the whole history. Only a pending change can supply a staged
  /// projection, and only for the last record.
  static void verifyChecked(
      OpenedWorld world, IndexView index, List<StoredReceipt> receipts, byte @Nullable [] appended)
      throws IOException {
    verify(world, index, project(world, index, receipts), appended);
  }

  /// Check the ordered pairs before matching each file against its canonical projection.
  private static void verify(
      OpenedWorld world, IndexView index, List<HistoryHead> history, byte @Nullable [] appended)
      throws IOException {
    String directory = IndexReader.directory(world);
    var listed = index.manifest().heads().orElseGet(List::of);
    if (!listed.equals(history.stream().map(HistoryHead::pair).toList())) {
      throw ClaimHistory.refusal(directory + "/manifest.json", "history heads differ from replay");
    }
    for (int i = 0; i < history.size(); i++) {
      var head = history.get(i);
      var file = world.root().resolve(directory).resolve(head.path());
      var bytes = i == history.size() - 1 && appended != null ? appended : HistoryReads.read(file);
      head.verify(bytes, listed.get(i).fingerprint());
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
    return checkedInverseSpans.isEmpty()
        ? project(world, index, receipts)
        : project(world, index, receipts, checkedInverseSpans);
  }

  /// Activation and settlement have the same surviving evidence. An ordinary unmerge erases starts
  /// and reopens retirements, so its target and skipped units alone do not establish the affected
  /// spans. No head can supply that missing selection.
  private static List<HistoryHead> project(
      OpenedWorld world, IndexView index, List<StoredReceipt> receipts) throws IOException {
    return project(world, index, receipts, Map.of());
  }

  /// Project the validated sequence without rereading companions that are still staged.
  private static List<HistoryHead> project(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> receipts,
      Map<String, Set<Chunk>> checkedInverseSpans)
      throws IOException {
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

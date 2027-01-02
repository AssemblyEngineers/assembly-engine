package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptMetadata;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Under the world lock, compare an installed inventory with the full independently checked
/// history. The head files never supply receipt identities, selection or replay inputs.
public final class HistoryInventory {
  private HistoryInventory() {}

  /// This inventory is only an input to selection. It does not prove any omitted transition.
  record Planning(
      IndexView index,
      List<ReceiptMetadata> receipts,
      List<HistoryHead> heads,
      int earlierLimit,
      Map<String, Map<Position, State>> states) {}

  /// Under the world lock and one planning read scope, establish the record order and every
  /// declaration before opening any indexed request or separate claim file.
  static Planning planning(OpenedWorld world) throws IOException {
    try {
      var pending = PendingOperation.planningJournal(world);
      if (pending.isPresent())
        throw ClaimHistory.refusal(pending.orElseThrow().path(), "requires ae world settle.");
    } catch (PendingOperation.InvalidReceipt invalid) {
      throw ClaimHistory.refusal(invalid.path(), invalid.reason());
    }
    var directory = IndexReader.directory(world);
    var inventory = checked(IndexReader.planningInventory(world), directory);
    var index = inventory.index();
    var receipts = inventory.receipts();
    var claims = new ClaimHistory(world, index, null);
    int prefix = claims.prefix(receipts);
    claims.readChunks(Map.of());
    var codec = new HistoryHeads(world, ClaimHistory.roles(index));
    var heads = new LinkedHashMap<String, HistoryHead>();
    var pairs = listed(index);
    var last = new LinkedHashMap<String, IndexManifest.Head>();
    int accepted = 0;
    boolean sharedAcceptance = false;
    for (var receipt : receipts) {
      if (receipt.indexAfter().isEmpty()) {
        try {
          claims.failed(receipt);
        } catch (Abort abort) {
          throw ClaimHistory.refusal(receipt.id(), abort.refusal().reason());
        }
        continue;
      }
      var kind =
          receipt.kind() instanceof StoredReceipt.Kind.Apply
              ? HistoryHead.Kind.APPLY
              : HistoryHead.Kind.ROLLBACK;
      var head = readHead(world, pairs, heads.size(), receipt.id(), kind);
      codec.check(head, receipt, heads);
      checkLinks(head, pairs.get(heads.size()), last);
      heads.put(receipt.id(), head);
      while (accepted < index.acceptances().size()) {
        var acceptance = index.acceptances().get(accepted);
        if (!acceptance.receipt().equals(receipt.id())) break;
        if (acceptance.claims().isEmpty() && (receipt.number() > prefix || sharedAcceptance))
          throw ClaimHistory.refusal(
              directory + "/" + IndexAcceptance.path(accepted + 1),
              "missing shared acceptance evidence");
        sharedAcceptance |= acceptance.claims().isPresent();
        var expected = codec.acceptance(++accepted, acceptance);
        var actual = readHead(world, pairs, heads.size(), expected.id(), expected.kind());
        if (!actual.matchesProjection(expected))
          throw ClaimHistory.refusal(actual.path(), "history head differs from acceptance");
        checkLinks(actual, pairs.get(heads.size()), last);
        heads.put(actual.id(), actual);
      }
    }
    if (heads.size() != pairs.size() || accepted != index.acceptances().size())
      throw ClaimHistory.refusal(directory + "/manifest.json", "unmatched history transition");
    checkSpans(index, heads, receipts);
    checkLast(directory, index, last);
    return new Planning(
        index, receipts, List.copyOf(heads.values()), prefix, claims.checkedStates());
  }

  /// The ordered, fingerprinted inventory supplies the only possible predecessor on each path.
  private static void checkLinks(
      HistoryHead head, IndexManifest.Head pair, Map<String, IndexManifest.Head> last)
      throws Refusal {
    for (var link : head.previous().entrySet()) {
      if (!link.getValue().head().equals(Optional.ofNullable(last.get(link.getKey()))))
        throw ClaimHistory.refusal(head.path(), "wrong previous history head");
    }
    head.advance(last, pair);
  }

  private static void checkLast(
      String directory, IndexView index, Map<String, IndexManifest.Head> last) throws Refusal {
    if (!last.equals(index.manifest().last().orElseGet(Map::of)))
      throw ClaimHistory.refusal(directory + "/manifest.json", "wrong last history heads");
  }

  /// Match the next pair before reading the file named by the checked record.
  private static HistoryHead readHead(
      OpenedWorld world,
      List<IndexManifest.Head> pairs,
      int position,
      String id,
      HistoryHead.Kind kind)
      throws Refusal {
    var directory = IndexReader.directory(world);
    if (position >= pairs.size() || !pairs.get(position).id().equals(id))
      throw ClaimHistory.refusal(directory + "/manifest.json", "unexpected history head order");
    var path = directory + "/heads/" + id + ".json";
    var bytes =
        ClaimHistory.checked(
            world, path, pairs.get(position).fingerprint().text(), ClaimHistory.Use.HEAD);
    return HistoryHead.parse(path, bytes, world.world(), id, kind);
  }

  /// Surviving numerical endpoints independently establish paths even for unread requests.
  private static void checkSpans(
      IndexView index, Map<String, HistoryHead> heads, List<ReceiptMetadata> receipts)
      throws Refusal {
    var applies = new LinkedHashMap<Long, HistoryHead>();
    for (var receipt : receipts)
      if (receipt.indexAfter().isPresent()) applies.put(receipt.number(), heads.get(receipt.id()));
    for (var chunk : index.chunks().entrySet()) {
      for (var record : chunk.getValue()) {
        checkSpan(applies, record.since(), chunk.getKey());
        if (record.until() != 0) checkSpan(applies, record.until(), chunk.getKey());
      }
    }
  }

  /// The index has already checked that the endpoint names an indexed apply.
  private static void checkSpan(Map<Long, HistoryHead> heads, long number, String path)
      throws Refusal {
    var head = heads.get(number);
    if (head == null || !head.hasChunk(path))
      throw ClaimHistory.refusal(path, "missing numerical history path");
  }

  /// The shared evidence finding names the damaged file and carries the reader's diagnosis.
  public static Finding finding(String path, String reason) {
    return new Finding.Named(
        Code.SHARED_EVIDENCE,
        Cause.INVALID_RECORD,
        new Place.WholeFile(path),
        path,
        FindingCells.NONE,
        reason);
  }

  /// An earlier inverse can have an empty checked selection. Only a missing selection leaves its
  /// affected paths unknown. The selections must come from the checked numerical transitions.
  static List<HistoryHead> read(OpenedWorld world, Map<String, Set<Chunk>> checkedInverseSpans)
      throws IOException {
    String directory = IndexReader.directory(world);
    var inventory = checked(IndexReader.inventory(world), directory);
    var index = inventory.index();
    var history = derive(world, index, inventory.receipts(), checkedInverseSpans);
    verify(world, index, history, null);
    return history.heads();
  }

  /// Compare the checked bodies with the inventory under the same lock as claim replay. Only a
  /// pending change can supply a staged projection, and only for the last record.
  public static void verifyChecked(
      OpenedWorld world, IndexView index, List<StoredReceipt> receipts, byte @Nullable [] appended)
      throws IOException {
    verify(world, index, project(world, index, receipts), appended);
  }

  /// Keep the checked prefix and bind the new file before fingerprinting the manifest.
  static IndexManifest append(
      IndexView index, IndexManifest manifest, HistoryHead head, Map<String, byte[]> files) {
    var pairs = new ArrayList<>(listed(index));
    var last = new LinkedHashMap<String, IndexManifest.Head>();
    index.manifest().last().ifPresent(last::putAll);
    var linked = head.linked(last);
    var bytes = linked.bytes();
    var pair = new IndexManifest.Head(linked.id(), Fingerprint.of(bytes));
    linked.advance(last, pair);
    pairs.add(pair);
    files.put(linked.path(), bytes);
    return manifest.withHeads(pairs, last);
  }

  /// Check the ordered pairs before matching each file against its canonical projection.
  private static void verify(
      OpenedWorld world, IndexView index, Projection history, byte @Nullable [] appended)
      throws IOException {
    String directory = IndexReader.directory(world);
    var listed = listed(index);
    if (!listed.equals(history.pairs())) {
      throw ClaimHistory.refusal(directory + "/manifest.json", "history heads differ from replay");
    }
    checkLast(directory, index, history.last());
    for (int i = 0; i < history.heads().size(); i++) {
      var head = history.heads().get(i);
      var file = world.root().resolve(directory).resolve(head.path());
      var bytes =
          i == history.heads().size() - 1 && appended != null ? appended : HistoryReads.read(file);
      try {
        head.verify(bytes, listed.get(i).fingerprint());
      } catch (Refusal invalid) {
        // Head paths are relative to ownership on disk, but findings are relative to the world.
        throw ClaimHistory.refusal(directory + "/" + head.path(), invalid.reason());
      }
    }
  }

  /// Only an unwritten index starts with an implicit empty list.
  private static List<IndexManifest.Head> listed(IndexView index) {
    return index.exists() ? index.manifest().heads().orElseThrow() : List.of();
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
  static Projection derive(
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
  static Projection project(OpenedWorld world, IndexView index, List<StoredReceipt> receipts)
      throws IOException {
    return project(world, index, receipts, Map.of());
  }

  /// Project the validated sequence without rereading companions that are still staged.
  private static Projection project(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> receipts,
      Map<String, Set<Chunk>> checkedInverseSpans)
      throws IOException {
    var codec = new HistoryHeads(world, ClaimHistory.roles(index));
    var history = new Projection(new ArrayList<>(), new ArrayList<>(), new LinkedHashMap<>());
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
    return history;
  }

  /// Derive each pair once in history order. No installed head or manifest link seeds replay.
  record Projection(
      List<HistoryHead> heads,
      List<IndexManifest.Head> pairs,
      Map<String, IndexManifest.Head> last) {
    /// Freeze the predecessor links before the new fingerprint becomes visible to later changes.
    private void add(HistoryHead projection) {
      var head = projection.linked(last);
      var pair = head.pair();
      head.advance(last, pair);
      heads.add(head);
      pairs.add(pair);
    }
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

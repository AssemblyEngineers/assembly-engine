package org.assemblyengine.engine.distribution;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimHistory;
import org.assemblyengine.engine.plan.cells.HistoryInventory;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.SiteLock;

/// The elements with applied contributions in any dimension, by their recorded roles. Full names
/// distinguish elements in different assemblies.
final class BuiltElements {
  private final Map<String, SortedSet<String>> byRole;
  private final SortedSet<String> ownerless = new TreeSet<>(CodePointOrder.INSTANCE);

  private BuiltElements(Map<String, SortedSet<String>> byRole) {
    this.byRole = byRole;
  }

  /// Reads the index, or refuses with the finding of a pending change, a receipt or the index,
  /// since without them nothing shows which blocks are left.
  static Outcome<BuiltElements> read(WorldView layout) throws EngineIoException {
    Optional<Finding> pending = PendingOperation.preflight(layout);
    if (pending.isPresent()) return new Outcome.Refused<>(List.of(pending.get()));

    return switch (new ReceiptStore(layout).checked()) {
      case Outcome.Refused<List<StoredReceipt>> refused -> refused.refusedAs();
      case Outcome.Done<List<StoredReceipt>> receipts ->
          switch (layout.features().contains(WorldFormat.SHARED_CLAIMS)
              ? IndexReader.shared(layout, receipts.value())
              : IndexReader.whole(layout, receipts.value())) {
            case Reading.Refused<IndexView> refused ->
                new Outcome.Refused<>(List.of(refused.refusal().finding(Code.INDEX)));
            case Reading.Accepted<IndexView> index ->
                checked(layout, index.value(), receipts.value());
          };
    };
  }

  /// Complete shared states record each contributor's own role. A numerical span stores only the
  /// primary role, even when a surface and an overlay share the same block.
  private static Outcome<BuiltElements> checked(
      WorldView layout, IndexView index, List<StoredReceipt> receipts) throws EngineIoException {
    if (!layout.features().contains(WorldFormat.SHARED_CLAIMS))
      return new Outcome.Done<>(of(index));
    var built = new BuiltElements(new TreeMap<>(CodePointOrder.INSTANCE));
    try {
      var world = (OpenedWorld) layout;
      HistoryInventory.verifyChecked(world, index, receipts, null);
      ClaimHistory.applied(world, index, receipts).forEach(built::include);
      return new Outcome.Done<>(built);
    } catch (ClaimDesign.Refusal invalid) {
      String path =
          invalid.path().isPresent() ? invalid.path().orElseThrow() : IndexReader.directory(layout);
      return new Outcome.Refused<>(
          List.of(
              new Finding.Named(
                  Code.SHARED_EVIDENCE,
                  Cause.INVALID_RECORD,
                  new Place.WholeFile(path),
                  path,
                  FindingCells.NONE,
                  invalid.reason())));
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(
          IndexReader.directory(layout), "checking applied claims", failure);
    }
  }

  /// Earlier incomplete states retain only the checked numerical owner and shares. A clear has no
  /// role prefix but still keeps its element in the library withdrawal report.
  private void include(State state) {
    if (state.legacy().isPresent()) {
      var result = state.result();
      var owner = result.owner().orElseThrow();
      var elements = elements(owner.role().name());
      elements.add(owner.element());
      elements.addAll(result.coOwners());
      return;
    }
    for (var claim : state.claims()) {
      var setter = claim.setter();
      if (setter.owner().isEmpty()) {
        ownerless.add(setter.name());
      } else {
        String role = setter.owner().orElseThrow().role().name();
        elements(role).add(setter.name());
      }
    }
  }

  /// Collect distinct full names for a role across all dimensions.
  private SortedSet<String> elements(String role) {
    return byRole.computeIfAbsent(role, _ -> new TreeSet<>(CodePointOrder.INSTANCE));
  }

  /// Collects the elements of every live record, whose role and elements are numbers that the
  /// manifest gives names.
  private static BuiltElements of(IndexView index) {
    Map<Integer, String> names = new TreeMap<>();
    index.manifest().elements().forEach((name, id) -> names.put(id, name));

    Map<Integer, SortedSet<String>> byId = new TreeMap<>();
    for (List<IndexRecord> records : index.chunks().values()) {
      for (IndexRecord record : records) {
        if (!record.isLive()) continue;
        var elements =
            byId.computeIfAbsent(record.role(), _ -> new TreeSet<>(CodePointOrder.INSTANCE));
        elements.add(names.get(record.element()));
        record.coOwners().forEach(owner -> elements.add(names.get(owner)));
      }
    }

    var byRole = new TreeMap<String, SortedSet<String>>(CodePointOrder.INSTANCE);
    index
        .manifest()
        .roles()
        .forEach((name, role) -> {
          SortedSet<String> elements = byId.get(role.id());
          if (elements != null) byRole.put(name, elements);
        });
    return new BuiltElements(byRole);
  }

  /// The elements with blocks under a role of the component, in code point order.
  SortedSet<String> of(String component) {
    return union(
        byRole.entrySet().stream()
            .filter(entry -> SiteLock.isRoleOf(entry.getKey(), component))
            .map(Map.Entry::getValue)
            .toList());
  }

  /// Every element with applied contributions, in code point order.
  SortedSet<String> all() {
    var all = new TreeSet<>(ownerless);
    byRole.values().forEach(all::addAll);
    return Collections.unmodifiableSortedSet(all);
  }

  private static SortedSet<String> union(Collection<SortedSet<String>> sets) {
    var all = new TreeSet<>(CodePointOrder.INSTANCE);
    sets.forEach(all::addAll);
    return Collections.unmodifiableSortedSet(all);
  }
}

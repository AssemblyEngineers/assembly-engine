package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.plan.cells.ClaimCoverage;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.cells.HistoryInventory;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptIdentity;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// The receipts and the ownership index of one compile. A saved solve may have to ask them before
/// the elements are lowered, and the plan reads them after, so each is read once and kept.
final class StoreReads implements ElementWrites.Reads {
  private final Path site;
  private final @Nullable WorldView layout;
  private final IndexMode mode;
  private final ClaimCoverage.@Nullable Planning planning;
  private @Nullable Outcome<List<StoredReceipt>> checked;
  private @Nullable Part judged;
  private @Nullable IndexView whole;

  /// The index as a saved solve read it, with every chunk file of one dimension.
  private record Part(String dimension, IndexView view) {}

  /// A shared comparison always needs every dimension. Other plans can restrict their reads.
  enum IndexMode {
    SCOPED,
    SHARED_SOLVE,
    WHOLE
  }

  /// A single site reads only the index chunks its compile requires.
  StoreReads(Path site) {
    this.site = site;
    layout = null;
    mode = IndexMode.SCOPED;
    planning = null;
  }

  StoreReads(WorldView layout) {
    this(layout, IndexMode.SCOPED);
  }

  /// Only standalone editor and solver reads need their own history interval. Publication already
  /// holds the world lock and supplies its checked index to the comparison.
  static StoreReads editor(WorldView layout) {
    return layout.features().contains(WorldFormat.SHARED_CLAIMS)
        ? new StoreReads(layout, IndexMode.SHARED_SOLVE)
        : new StoreReads(layout);
  }

  /// A shared comparison needs the entire index even when a solver asks for one dimension.
  StoreReads(WorldView layout, IndexMode mode) {
    this(layout, mode, null);
  }

  StoreReads(WorldView layout, ClaimCoverage.Planning planning) {
    this(layout, IndexMode.WHOLE, planning);
    whole = planning.index();
  }

  /// Only a locked shared compile supplies a checked inventory for selective reads.
  private StoreReads(WorldView layout, IndexMode mode, ClaimCoverage.@Nullable Planning planning) {
    this.site = layout.root();
    this.layout = layout;
    this.mode = mode;
    this.planning = planning;
  }

  /// The final ownership checks require fresh receipts and index records.
  void refresh() {
    checked = null;
    judged = null;
    whole = null;
  }

  /// The receipts of the store, or the findings that refuse them.
  Outcome<List<StoredReceipt>> checked() throws EngineIoException {
    var read = checked;
    if (read == null) {
      if (mode == IndexMode.SHARED_SOLVE && layout != null) {
        read = checkedSolve(layout);
        checked = read;
        return read;
      }
      read =
          planning == null
              ? (layout == null ? new ReceiptStore(site) : new ReceiptStore(layout)).checked()
              : fullHistory(planning);
      checked = read;
    }
    return read;
  }

  /// Read the complete history under the existing lock. A pristine world has no lock yet, so refuse
  /// a writer crossing the read instead of creating a file during review.
  private Outcome<List<StoredReceipt>> checkedSolve(WorldView world) throws EngineIoException {
    OpenedWorld.requireValidated(world);
    String directory = IndexReader.directory(world);
    Path lock = site.resolve(directory).resolve("lock");
    boolean absent = Files.notExists(lock, LinkOption.NOFOLLOW_LINKS);
    try {
      var selected = OpenedWorld.readAssembly(site, world.assembly());
      try (var _ = IndexFiles.previewActivation(selected)) {
        var opened = OpenedWorld.readAssembly(site, world.assembly());
        if (!opened.world().equals(world.world()) || !opened.features().equals(world.features())) {
          throw new ClaimDesign.Refusal(directory, "The world declaration changed.");
        }
        var history = SharedHistory.read(opened);
        history.verify();
        if (absent && !Files.notExists(lock, LinkOption.NOFOLLOW_LINKS)) {
          throw new ClaimDesign.Refusal(directory, "The ownership history changed during review.");
        }
        whole = history.index();
        return new Outcome.Done<>(history.receipts());
      }
    } catch (ClaimDesign.Refusal invalid) {
      var path =
          invalid
              .path()
              .orElseThrow(
                  () -> new EngineIoException(directory, "checking shared ownership", invalid));
      return new Outcome.Refused<>(List.of(HistoryInventory.finding(path, invalid.reason())));
    } catch (IOException failure) {
      throw new EngineIoException(directory, "checking shared ownership", failure);
    }
  }

  /// A saved solve can ask by name or history prefix. Keep its checked exception through the
  /// ownership callback so the planner reports a damaged file even if the solve returns stale.
  private static Outcome<List<StoredReceipt>> fullHistory(ClaimCoverage.Planning planning) {
    try {
      return new Outcome.Done<>(planning.full());
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /// Placement only needs the cells it checks and the acting assembly's earlier live positions.
  Outcome<List<StoredReceipt>> forPlacement(Set<Position> cells) throws EngineIoException {
    if (planning == null) return checked();
    try {
      return new Outcome.Done<>(planning.placement(cells));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  List<? extends ReceiptIdentity> sequence(List<StoredReceipt> receipts) {
    return planning == null ? receipts : planning.sequence();
  }

  @Override
  public Optional<List<StoredReceipt>> receipts() throws EngineIoException {
    return checked() instanceof Outcome.Done<List<StoredReceipt>>(var receipts)
        ? Optional.of(receipts)
        : Optional.empty();
  }

  @Override
  public Optional<IndexView> whole(Path site, List<StoredReceipt> receipts)
      throws EngineIoException {
    if (whole == null) whole = ElementWrites.Reads.super.whole(site, receipts).orElse(null);
    return Optional.ofNullable(whole);
  }

  @Override
  public Optional<IndexView> whole(WorldView layout, List<StoredReceipt> receipts)
      throws EngineIoException {
    if (whole == null) sharedIndex(layout, receipts);
    return Optional.ofNullable(whole);
  }

  /// Preserve the precise refusal for the comparison after any earlier solver queries.
  Reading<IndexView> sharedIndex(WorldView world, List<StoredReceipt> receipts)
      throws EngineIoException {
    if (whole != null) return new Reading.Accepted<>(whole);
    var result =
        world.features().contains(WorldFormat.SHARED_CLAIMS)
            ? IndexReader.shared(world, receipts)
            : IndexReader.whole(world, receipts);
    if (result instanceof Reading.Accepted<IndexView>(var view)) whole = view;
    return result;
  }

  @Override
  public Optional<IndexView> index(List<StoredReceipt> receipts, String dimension)
      throws EngineIoException {
    if (mode == IndexMode.WHOLE && layout != null) {
      return whole(layout, receipts).map(view -> view.in(dimension));
    }
    if (whole != null) return Optional.of(whole.in(dimension));
    var result =
        layout == null
            ? IndexReader.partWithDimension(site, receipts, List.of(), dimension)
            : IndexReader.partWithDimension(layout, receipts, List.of(), dimension);
    if (!(result instanceof Reading.Accepted<IndexView>(var view))) {
      return Optional.empty();
    }
    judged = new Part(dimension, view);
    return Optional.of(view);
  }

  /// The part of the index that a plan reads, from what a saved solve read where it did.
  Reading<IndexView> forPlan(List<StoredReceipt> receipts, IndexReader.PlanScope scope)
      throws EngineIoException {
    if (whole != null) return new Reading.Accepted<>(whole.in(scope.dimension()));
    var read = judged;
    if (layout != null) {
      return read != null && read.dimension().equals(scope.dimension())
          ? IndexReader.extend(layout, receipts, read.view(), scope.chunks())
          : IndexReader.forPlan(layout, receipts, scope);
    }
    return read != null && read.dimension().equals(scope.dimension())
        ? IndexReader.extend(site, receipts, read.view(), scope.chunks())
        : IndexReader.forPlan(site, receipts, scope);
  }
}

package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.Yields;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimComposition.Comparison;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;

/// Project the built result into transaction cells. A finished foreign design alone can never
/// authorize a write. Hidden changes and empty lookups remain in the rows.
public final class SharedCells {
  private SharedCells() {}

  /// Distinguish equal-content ownership changes from hidden contribution changes.
  static Optional<PlanCell> cell(Comparison comparison) {
    var row = comparison.row();
    var at = row.at();
    if (!comparison.contenders().isEmpty()) {
      return Optional.of(new ConflictCell(at, comparison.contenders()));
    }
    var result = row.after().map(State::result);
    var owner = result.flatMap(Result::owner);
    if (comparison.writes()) {
      return Optional.of(write(comparison));
    }
    if (owner.isPresent() && !row.before().map(State::result).equals(result)) {
      return Optional.of(new ConfirmCell(at, comparison.snapshot(), owner.orElseThrow()));
    }
    return Optional.empty();
  }

  /// Keep the exact owner and shares when reconstructing a write from the checked result.
  private static WriteCell write(Comparison comparison) {
    var row = comparison.row();
    var result = row.after().map(State::result);
    return new WriteCell(
        row.at(),
        comparison.snapshot(),
        comparison.built(),
        result.flatMap(Result::owner),
        result.map(Result::coOwners).orElse(List.of()));
  }

  /// Earlier plans can include a write where a new plan would confirm the cell. Reconstruct that
  /// write from the row and compare it exactly, including ownership and both contents.
  static boolean matchesCell(
      Comparison comparison, @org.jspecify.annotations.Nullable PlanCell actual) {
    if (actual instanceof WriteCell
        && !comparison.blocked()
        && comparison.contenders().isEmpty()
        && ContentEquality.gameChange(comparison.snapshot(), comparison.built())
            != ContentEquality.GameChange.NONE) {
      return write(comparison).equals(actual);
    }
    return cell(comparison).equals(Optional.ofNullable(actual));
  }

  /// The verified plan and every row, including empty lookups used by the coverage check.
  public record Checked(PlanReading.Accepted plan, List<PlanRow> rows) {}

  /// The selected request supplies all transaction data. Only changed rows become evidence.
  public static Function<String, byte[]> writeEvidence(
      OpenedWorld acting,
      Checked checked,
      IndexView index,
      List<StoredReceipt> history,
      OptionalInt stage,
      List<List<org.assemblyengine.sync.protocol.Cell>> units)
      throws IOException {
    var plan = checked.plan();
    var request = plan.request(stage);
    if (plan.blocking() || request.isEmpty() || request.orElseThrow().cells().units().isEmpty()) {
      throw new ClaimDesign.Refusal("AE4407 " + plan.planId() + " Expected a checked write stage.");
    }
    int number = stage.orElse(0);
    current(acting, checked, index, history, number);
    var changes = ClaimPreflight.changes(checked, number);
    var writes = new TreeMap<Position, org.assemblyengine.sync.protocol.Cell>();
    for (var unit : units) {
      for (var cell : unit) {
        var at = Coordinates.fromSync(cell.at());
        if (writes.put(at, cell) != null)
          throw new ClaimDesign.Refusal("AE4407 " + plan.planId() + " Repeated write at " + at);
      }
    }
    var observed = ClaimPreflight.withObservedOriginals(changes, writes);
    ClaimReplay.checkWrites(plan.planId(), observed, writes);
    return id -> ClaimPreflight.evidence(acting, checked, observed, id);
  }

  /// The full replay binds every live owner and share to its state, even for earlier receipts.
  public static void checkCurrent(
      OpenedWorld acting, Checked checked, IndexView index, List<StoredReceipt> history, int stage)
      throws IOException {
    current(acting, checked, index, history, stage);
  }

  /// Preserve the checked states for a refresh that replaces only some rows of a chunk.
  static ClaimHistory.Verified current(
      OpenedWorld acting, Checked checked, IndexView index, List<StoredReceipt> history, int stage)
      throws IOException {
    var verified = ClaimHistory.verify(acting, index, history, checked.plan().planId());
    for (var role : checked.plan().declared().roles().values()) ClaimPlan.checkRole(index, role);
    var selected = ClaimPreflight.check(acting, checked, verified, stage);
    var scoped = index.in(acting.dimension());
    var live = ClaimCoverage.liveRecords(scoped);
    var earlier = EarlierClaims.checked(acting, scoped, history, live, verified.current());
    ClaimPreflight.checkEarlier(acting, selected, earlier);
    return verified;
  }

  /// Read the covered files under the publication lock and keep the assembly refusal boundary.
  public static Map<String, byte[]> files(
      OpenedWorld world, String id, PlanReader.Location location) throws ClaimDesign.Refusal {
    try {
      return PlanReader.sharedFiles(world, id, location);
    } catch (EngineIoException failure) {
      throw new ClaimDesign.Refusal(failure.path(), Objects.requireNonNull(failure.getMessage()));
    } catch (WorldView.Invalid failure) {
      throw new ClaimDesign.Refusal(failure.path(), Objects.requireNonNull(failure.getMessage()));
    } catch (IOException failure) {
      throw new ClaimDesign.Refusal("AE4407 " + failure.getMessage());
    }
  }

  /// Require a fully checked comparison before using its manifest or footprint.
  public static Checked checked(OpenedWorld world, String id, Map<String, byte[]> files)
      throws ClaimDesign.Refusal {
    return checked(world, id, files, Rules.CURRENT);
  }

  /// A sent request is bound to the comparison that passed preflight under the world lock.
  static Checked historical(OpenedWorld world, String id, Map<String, byte[]> files)
      throws ClaimDesign.Refusal {
    return checked(world, id, files, Rules.RECORDED);
  }

  /// Keep the same directory and cell checks for both sources of rules.
  private static Checked checked(
      OpenedWorld world, String id, Map<String, byte[]> files, Rules rules)
      throws ClaimDesign.Refusal {
    try {
      return parse(world, id, files, rules);
    } catch (ChangedYield changed) {
      throw ClaimPreflight.changed(world, changed.at, "The rule in world.ae changed");
    } catch (Abort invalid) {
      throw new ClaimDesign.Refusal(PlanPaths.directory(world, id), invalid.refusal().reason());
    } catch (IllegalArgumentException invalid) {
      throw new ClaimDesign.Refusal(
          PlanPaths.directory(world, id), "claims.json " + invalid.getMessage());
    }
  }

  /// Validate both the directory and the semantics of the claims it contains.
  public static Reading<Checked> readShared(
      OpenedWorld world, String id, Map<String, byte[]> files) {
    try {
      return new Reading.Accepted<>(parse(world, id, files, Rules.CURRENT));
    } catch (Abort invalid) {
      return new Reading.Refused<>(invalid.refusal());
    } catch (IllegalArgumentException invalid) {
      return new Reading.Refused<>(
          new Refusal(PlanReading.Stage.CELLS.cause(), "claims.json " + invalid.getMessage()));
    }
  }

  /// The directory reader already required canonical bytes for every file.
  private static Checked parse(
      OpenedWorld world, String id, Map<String, byte[]> files, Rules rules) {
    var shared =
        switch (PlanReader.readShared(world, id, files)) {
          case Reading.Refused<PlanReader.Shared> refused -> throw new Abort(refused.refusal());
          case Reading.Accepted<PlanReader.Shared> accepted -> accepted.value();
        };
    var rows =
        read(
            world,
            shared.plan(),
            shared.contenders(),
            CanonicalJson.write(shared.claims()),
            shared.registry(),
            rules);
    return new Checked(shared.plan(), rows);
  }

  /// Distinguish a changed rule from a malformed row at the locked reader boundary.
  private static final class ChangedYield extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    private final String at;

    ChangedYield(Position at) {
      super("The rule in world.ae changed at " + at + ".");
      this.at = at.toString();
    }
  }

  /// Recover one set of direct rules for the entire plan. Recomposition checks each row's exact
  /// subset, including pairs that must recur wherever the same assemblies meet.
  private enum Rules {
    CURRENT,
    RECORDED;

    /// Each recorded direction may occur in several rows or stages.
    List<Yields.Pair> pairs(OpenedWorld world, List<PlanRow> rows) {
      if (this == CURRENT) return world.yields();
      return rows.stream()
          .flatMap(row -> row.yields().stream())
          .distinct()
          .map(pair -> new Yields.Pair(pair.loser(), pair.winner()))
          .toList();
    }
  }

  /// Check both compositions, including their exact yield pairs, before trusting the cell files.
  public static List<PlanRow> read(
      OpenedWorld world,
      PlanReading.Accepted plan,
      Map<org.assemblyengine.sync.protocol.Position, List<String>> contenders,
      byte[] bytes,
      Registry registry) {
    return read(world, plan, contenders, bytes, registry, Rules.CURRENT);
  }

  /// Recompose each position under the selected rules before checking its stage footprint.
  private static List<PlanRow> read(
      OpenedWorld world,
      PlanReading.Accepted plan,
      Map<org.assemblyengine.sync.protocol.Position, List<String>> contenders,
      byte[] bytes,
      Registry registry,
      Rules rules) {
    var identity = new ClaimFiles.Identity(world.world(), world.dimension(), world.features());
    var json = new ClaimJson(plan.declared().roles());
    var rows = ClaimFiles.readPlan(identity, world.assembly(), json, bytes);
    if (!json.usedRoles().equals(plan.declared().roles())) {
      throw new IllegalArgumentException("The manifest lists a role no element uses.");
    }
    var comparison = comparisons(rows);
    var pairs = rules.pairs(world, rows);
    var selection = selection(world, plan, comparison);
    var cells = new LinkedHashMap<Position, PlanCell>();
    var units = new LinkedHashMap<Position, Integer>();
    var order = new ArrayList<List<WriteCell>>();
    for (var unit : plan.cells().units()) {
      int group = order.size();
      var ordered = new ArrayList<WriteCell>();
      for (var write : unit) {
        var at = Coordinates.fromSync(write.at());
        units.put(at, group);
        var owner = Optional.ofNullable(plan.cells().owners().get(write.at()));
        var shares = plan.cells().coOwners().getOrDefault(write.at(), List.of());
        var cell = new WriteCell(at, write.expect(), write.write(), owner, shares);
        cells.put(at, cell);
        ordered.add(cell);
      }
      order.add(ordered);
    }
    checkPartners(registry, cells, units);
    for (var confirm : plan.cells().confirms()) {
      var at = Coordinates.fromSync(confirm.at());
      var owner = Objects.requireNonNull(plan.cells().owners().get(confirm.at()));
      cells.put(at, new ConfirmCell(at, confirm.from(), owner));
    }
    contenders.forEach((at, names) -> {
      var position = Coordinates.fromSync(at);
      cells.put(position, new ConflictCell(position, names));
    });
    var remaining = new LinkedHashMap<>(cells);
    var footprint = new LinkedHashSet<Position>();
    comparison.forEach(row -> footprint.add(row.at()));
    for (var row : comparison) {
      checkRow(world.dimension(), pairs, selection, row, remaining.remove(row.at()), plan);
      if (plan.staging().isEmpty()) checkDependencies(row, footprint);
    }
    if (!remaining.isEmpty()) throw new IllegalArgumentException("A plan cell lacks a record.");
    if (plan.staging().isPresent()) {
      var split = plan.staging().orElseThrow();
      if (!Staging.split(split.maxCells(), order).equals(new Outcome.Done<>(split))) {
        throw new IllegalArgumentException("Stages differ from the ordered write units.");
      }
      var expected =
          ClaimStages.partition(
              world.assembly(),
              comparison,
              List.copyOf(cells.values()),
              order,
              split,
              registry,
              rows.size());
      if (!expected.equals(rows)) {
        throw new IllegalArgumentException("Cell records differ from the stage requirements.");
      }
    } else if (!comparison.equals(rows) || rows.stream().anyMatch(row -> row.stage() != 0)) {
      throw new IllegalArgumentException(
          "An unstaged plan requires one row per position in stage zero.");
    }
    return rows;
  }

  /// A repeated read cannot replace the actual change or introduce a second design. Recompose each
  /// position once, then compare every supplied row with the derived stage footprint.
  public static List<PlanRow> comparisons(List<PlanRow> rows) {
    var positions = new TreeMap<Position, PlanRow>();
    for (var row : rows) {
      if (row.before().equals(row.after())) positions.putIfAbsent(row.at(), row);
      else positions.put(row.at(), row);
    }
    return List.copyOf(positions.values());
  }

  /// Every missing local name in the before states must be released, including hidden clears and
  /// legacy shares. A design contribution must belong to a declared local element or a rival.
  private static ClaimComposition.Selection selection(
      OpenedWorld world, PlanReading.Accepted plan, List<PlanRow> rows) {
    var names = new LinkedHashSet<>(plan.declared().elements());
    var removed = new LinkedHashSet<String>();
    var prefix = world.assembly() + ".";
    for (var row : rows) {
      for (var claim : row.design()) {
        var name = claim.setter().name();
        if (name.startsWith(prefix) && !names.contains(name)) {
          throw new IllegalArgumentException("Undeclared element " + name);
        }
      }
      row.before()
          .ifPresent(state -> {
            state.claims().forEach(claim -> removed.add(claim.setter().name()));
            state.result().owner().ifPresent(owner -> removed.add(owner.element()));
            removed.addAll(state.result().coOwners());
          });
    }
    removed.removeIf(name -> !name.startsWith(prefix) || names.contains(name));
    if (!removed.equals(Set.copyOf(plan.releases().names()))) {
      throw new IllegalArgumentException("Releases differ from the local before states.");
    }
    names.addAll(removed);
    return new ClaimComposition.Selection(world.assembly(), names);
  }

  /// A new claim takes its original from the snapshot. For a cell with no transaction entry the
  /// only available evidence is the visible before content or the newly recorded original.
  private static void checkRow(
      String dimension,
      List<Yields.Pair> pairs,
      ClaimComposition.Selection selection,
      PlanRow row,
      @org.jspecify.annotations.Nullable PlanCell actual,
      PlanReading.Accepted plan) {
    var unchanged =
        row.before()
            .map(state -> state.result().content())
            .orElseGet(() -> row.after().map(State::original).orElse(WriteCell.AIR));
    var snapshot =
        switch (actual) {
          case WriteCell write -> write.from();
          case ConfirmCell confirm -> confirm.from();
          case ConflictCell _ -> unchanged;
          case null -> unchanged;
        };
    var composition = new ClaimComposition(dimension, pairs, merges(row));
    var comparison =
        composition.compare(
            row.at(),
            row.stage(),
            selection,
            row.design(),
            new ClaimComposition.Initial(snapshot, row.before()));
    if (!comparison.row().yields().equals(row.yields())) throw new ChangedYield(row.at());
    if (!comparison.row().equals(row)
        || (comparison.blocked() && !plan.blocking())
        || !matchesCell(comparison, actual)) {
      throw new IllegalArgumentException("Inconsistent shared comparison at " + row.at());
    }
  }

  /// The reader has no extension code. Admit only a merge that reproduces the complete result from
  /// eligible overlays, using the minimal Boolean properties witnessed in the row.
  static Map<String, List<String>> merges(PlanRow row) {
    var merges = new LinkedHashMap<String, List<String>>();
    row.intended()
        .ifPresent(result -> merges.putAll(ClaimJson.requiredMerge(row.design(), result)));
    // A repeated local claim still recomposes the built winner, even when its source survives.
    row.after()
        .filter(state -> !state.claims().isEmpty())
        .ifPresent(state ->
            ClaimJson.requiredMerge(state.claims(), state.result())
                .forEach(
                    (block, properties) -> merges.merge(block, properties, SharedCells::combine)));
    return merges;
  }

  /// A foreign design can introduce additional Boolean properties on the same block.
  private static List<String> combine(List<String> intended, List<String> built) {
    var properties = new LinkedHashSet<>(intended);
    properties.addAll(built);
    return List.copyOf(properties);
  }

  /// A hidden or unbuilt pair still needs both rows, but only visible partners join writes.
  private static void checkPartners(
      Registry registry, Map<Position, PlanCell> cells, Map<Position, Integer> units) {
    for (var cell : cells.values()) {
      if (!(cell instanceof WriteCell write)) continue;
      for (var content : List.of(write.from(), write.to())) {
        var direction = CellPartners.partnerOf(registry, content);
        if (direction.isEmpty()) continue;
        var at = CellPrediction.step(write.at(), direction.orElseThrow());
        if (units.containsKey(at) && !units.get(at).equals(units.get(write.at()))) {
          throw new IllegalArgumentException("A visible unit was split at " + write.at());
        }
      }
    }
  }

  /// A dependency cannot be omitted even when it contributed no setter.
  private static void checkDependencies(PlanRow row, Set<Position> footprint) {
    var claims = new ArrayList<>(row.design());
    row.before().ifPresent(state -> claims.addAll(state.claims()));
    for (var claim : claims) {
      if (!footprint.containsAll(claim.unit()) || !footprint.containsAll(claim.supports())) {
        throw new IllegalArgumentException("Missing unit or support row at " + row.at());
      }
    }
  }
}

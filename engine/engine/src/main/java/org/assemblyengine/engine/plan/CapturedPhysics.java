package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.RegistrySelection;
import org.assemblyengine.engine.kit.Kit;
import org.assemblyengine.engine.kit.KitReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.ownership.OriginalHistory;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.plan.lower.KitView;
import org.assemblyengine.engine.plan.lower.SolverLowering;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.solve.CapturedKits;
import org.assemblyengine.engine.solve.CapturedSolverInputs;
import org.assemblyengine.engine.solve.CapturedSolverInputs.Cell;
import org.assemblyengine.engine.solve.CapturedSolverInputs.PhysicalCheck;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.CapturedWorld.BlockDefaults;
import org.assemblyengine.engine.solve.CapturedWorld.KitBlocks;
import org.assemblyengine.engine.solve.CapturedWorld.State;
import org.assemblyengine.engine.solve.FormLowering;
import org.assemblyengine.engine.solve.OriginalBlocks;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.FloatingComponents;
import org.assemblyengine.world.physics.Physics;
import org.assemblyengine.world.physics.PhysicsRules;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.jspecify.annotations.Nullable;

/// Rebuilds the physics operation from the same retained generation as the solver parts.
public final class CapturedPhysics {
  /// Bounds the number of positions retained by one planning pass across all saved members.
  private static final int REPLAY_CELL_BUDGET = 131_072;

  private static final ScopedValue<Replay> REPLAY = ScopedValue.newInstance();

  private CapturedPhysics() {}

  /// One guarded review checks many successive designs against the same stored world.
  public static <T, X extends Throwable> T sharingReplay(ScopedValue.CallableOp<T, X> operation)
      throws X {
    return ScopedValue.where(REPLAY, new Replay()).call(operation);
  }

  /// These are all the inputs to stranded besides the exact edit. No solver, loader, ownership or
  /// design state is part of the operation.
  record PhysicalInputs(SnapshotTiles snapshot, Registry registry, Map<String, Physics> rules) {
    PhysicalInputs {
      rules = Map.copyOf(rules);
    }
  }

  /// Retain only one world's bounded answers. A different input replaces the whole set.
  private static final class Replay {
    private @Nullable PhysicalInputs inputs;
    private @Nullable PhysicalCheck answers;

    /// Reuse only the operation for these same immutable inputs, never its caller's comparisons.
    private PhysicalCheck check(PhysicalInputs next, PhysicalCheck operation) {
      if (!next.equals(inputs)) {
        inputs = next;
        answers = sharedReplay(operation, REPLAY_CELL_BUDGET);
      }
      return Objects.requireNonNull(answers);
    }
  }

  /// Outside a review, keep the original lifetime of one planning world.
  static PhysicalCheck planningCheck(PhysicalInputs inputs, PhysicalCheck operation) {
    return REPLAY.isBound()
        ? REPLAY.get().check(inputs, operation)
        : sharedReplay(operation, REPLAY_CELL_BUDGET);
  }

  /// The world with no selected snapshot.
  public static CapturedWorld absentWorld() {
    return emptyWorld(RegistryReads.NONE, CapturedPhysics::absent);
  }

  /// Registry reads remain available when no snapshot could provide cells.
  private static CapturedWorld emptyWorld(RegistryReads registry, @Nullable PhysicalCheck check) {
    return new World(
        _ -> Optional.empty(),
        _ -> Optional.empty(),
        Optional.ofNullable(check),
        registry,
        Optional.empty(),
        null);
  }

  /// The cells of a world made here as the records of a store are compared with them, payloads and
  /// all.
  static Function<Position, Optional<Content>> contents(CapturedWorld world) {
    return ((World) world).cells()::at;
  }

  /// Only an immutable planning snapshot identifies the cell and biome answers across compiles.
  static @Nullable SnapshotTiles planningSnapshot(CapturedWorld world) {
    return world instanceof World captured ? captured.planningSnapshot() : null;
  }

  /// Adapts a stored snapshot view without composing planned changes.
  public static CapturedWorld world(SnapshotView view) {
    return new World(
        view::read, view::biomeAt, Optional.empty(), RegistryReads.NONE, Optional.of(view), null);
  }

  /// Source inspection can replay registry and snapshot reads independently.
  static CapturedWorld planningWorld(StoredInputs.Selection selection, Loaded components) {
    var registry = selection.registryInput().map(StoredInputs.RegistryInput::registry).orElse(null);
    var reads = RegistryReads.of(registry, components);
    if (selection.snapshot().isEmpty()) return emptyWorld(reads, CapturedPhysics::absent);
    if (!(selection.snapshot().orElseThrow().outcome() instanceof Outcome.Done(var load))) {
      return emptyWorld(reads, null);
    }
    return planningWorld(load.snapshot(), registry, components);
  }

  /// The full planning pass has both selected inputs.
  static CapturedWorld planningWorld(StoredInputs.Loaded stored, Loaded components) {
    return planningWorld(stored.snapshot(), stored.registry(), components);
  }

  /// A snapshot on its own can replay cell and biome observations.
  static CapturedWorld planningWorld(SnapshotTiles snapshot) {
    return new PlanningView(snapshot).world(RegistryReads.NONE, null);
  }

  /// Indexes the planning snapshot only if there is a world observation to replay.
  private static CapturedWorld planningWorld(
      SnapshotTiles snapshot, @Nullable Registry registry, Loaded components) {
    var planning = new PlanningView(snapshot);
    if (registry == null) return planning.world(RegistryReads.NONE, null);
    return planning.world(
        RegistryReads.of(registry, components),
        (removed, replacements) ->
            planning.check(registry, components).stranded(removed, replacements));
  }

  /// What a solve reads of the selected registry without a snapshot. All are absent without one.
  private record RegistryReads(
      Optional<BlockDefaults> defaults,
      Optional<FormLowering> lowering,
      Optional<CapturedKits> kits,
      Optional<KitBlocks> kitBlocks) {
    private static final RegistryReads NONE =
        new RegistryReads(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());

    /// Planning expands bare blocks from these same validated, complete defaults, and lowers
    /// elements under these same registrations and family declarations. A proposed kit's blocks are
    /// judged under the same registry and families.
    private static RegistryReads of(@Nullable Registry registry, Loaded components) {
      if (registry == null) return NONE;
      var families = Planner.declarationsOf(components.families());
      return new RegistryReads(
          Optional.of(block ->
              Optional.ofNullable(registry.blocks().get(block))
                  .map(family -> new State(block, family.states().defaults()))),
          Optional.of(
              new SolverLowering(
                  registry,
                  components.registrations(),
                  families.payloads(),
                  families.designSets())),
          Optional.of(CapturedPhysics.kits(() -> registry)),
          Optional.of(state -> KitReader.takes(state, registry, families)));
    }
  }

  /// The planner's snapshot view, indexed on demand and shared by all replayed reads.
  private static final class PlanningView {
    private final SnapshotTiles snapshot;
    private @Nullable SnapshotView indexed;
    private @Nullable PhysicalCheck physical;

    private PlanningView(SnapshotTiles snapshot) {
      this.snapshot = snapshot;
    }

    /// Registry reads do not need the lazy snapshot index. A compile gives the preflight the
    /// ownership it has at hand itself, so this world answers for no built cells.
    private World world(RegistryReads registry, @Nullable PhysicalCheck check) {
      return new World(
          at -> view().read(at),
          at -> view().biomeAt(at),
          Optional.ofNullable(check),
          registry,
          Optional.empty(),
          snapshot);
    }

    /// Builds the shared index at the first captured cell or biome lookup.
    private SnapshotView view() {
      SnapshotView view = indexed;
      if (view == null) {
        view = WorldFaults.view(snapshot);
        indexed = view;
      }
      return view;
    }

    /// Legacy solved files need neither a physical rule map nor a replay of the rules.
    private PhysicalCheck check(Registry registry, Loaded components) {
      PhysicalCheck check = physical;
      if (check == null) {
        var rules = physics(components);
        check =
            planningCheck(
                new PhysicalInputs(snapshot, registry, rules),
                physicalCheck(this::view, registry, rules));
        physical = check;
      }
      return check;
    }
  }

  /// A saved query's complete edit, independent of the result its member expects.
  private record Edit(List<Cell> clears, Map<Cell, State> replacements) {
    /// Keeps the edit apart from the caller's collections and refuses a missing cell or state.
    private Edit {
      clears = List.copyOf(clears);
      // As in StrandedQueries, Map.copyOf would take far too long for a large edit.
      var states = new LinkedHashMap<Cell, State>();
      replacements.forEach(
          (cell, state) -> states.put(Objects.requireNonNull(cell), Objects.requireNonNull(state)));
      replacements = Collections.unmodifiableMap(states);
    }

    /// Count the entry itself so even empty edits consume space.
    private long cost(List<Cell> result) {
      return 1L + clears.size() + replacements.size() + result.size();
    }
  }

  /// Shares successful physical checks only within one planning world. Each saved member still
  /// compares its own expected result. Refusals, faults and oversized results leave no entry.
  static PhysicalCheck sharedReplay(PhysicalCheck check, int budget) {
    return new PhysicalCheck() {
      private final LinkedHashMap<Edit, List<Cell>> answers = new LinkedHashMap<>();
      private long remaining = budget;

      @Override
      public List<Cell> stranded(List<Cell> clears, Map<Cell, State> replacements) {
        var edit = new Edit(clears, replacements);
        var saved = answers.get(edit);
        if (saved != null) return saved;
        var result = check.stranded(edit.clears(), edit.replacements());
        long cost = edit.cost(result);
        if (cost > budget) return result;
        while (remaining < cost) {
          var oldest = answers.pollFirstEntry();
          remaining += oldest.getKey().cost(oldest.getValue());
        }
        answers.put(edit, List.copyOf(result));
        remaining -= cost;
        return result;
      }
    };
  }

  /// Projects captured cells and their biomes without exposing block entity payloads.
  private record World(
      FloatingComponents.World cells,
      Function<Position, Optional<String>> biomes,
      Optional<PhysicalCheck> physicalCheck,
      RegistryReads registry,
      Optional<SnapshotView> snapshot,
      @Nullable SnapshotTiles planningSnapshot)
      implements CapturedWorld {
    @Override
    public Optional<String> snapshotDimension() {
      if (planningSnapshot != null) return Optional.of(planningSnapshot.dimension());
      return snapshot.map(SnapshotView::dimension);
    }

    @Override
    public OriginalBlocks.History originalHistory(Path site, String dimension) {
      return snapshot
          .filter(view -> dimension.equals(view.dimension()))
          .map(view ->
              OriginalHistory.open(
                  site, ElementWrites.Reads.of(site), dimension, view.tick(), cells::at))
          .orElseGet(() -> OriginalHistory.withoutSnapshot(site, dimension));
    }

    @Override
    public Optional<BuiltCells> builtCells(Path site, Set<String> elements) {
      return snapshot.map(view ->
          new StoreCells(
              new ElementWrites(
                  site,
                  ElementWrites.Reads.of(site),
                  view.dimension(),
                  cells::at,
                  elements,
                  _ -> true),
              () -> originalHistory(site, view.dimension())));
    }

    @Override
    public OriginalBlocks.History originalHistory(WorldView layout, String dimension) {
      OpenedWorld.requireValidated(layout);
      var reads = ownership(layout);
      return snapshot
          .filter(view -> dimension.equals(view.dimension()))
          .map(view -> OriginalHistory.open(layout, reads, dimension, view.tick(), cells::at))
          .orElseGet(() -> OriginalHistory.withoutSnapshot(layout, reads, dimension));
    }

    private static ElementWrites.Reads ownership(WorldView layout) {
      return layout.features().contains(WorldFormat.SHARED_CLAIMS)
          ? StoreReads.editor(layout)
          : ElementWrites.Reads.of(layout);
    }

    @Override
    public Optional<BuiltCells> builtCells(WorldView layout, Set<String> elements) {
      OpenedWorld.requireValidated(layout);
      return snapshot.map(view ->
          new StoreCells(
              new ElementWrites(
                  layout,
                  ownership(layout),
                  view.dimension(),
                  cells::at,
                  elements,
                  _ -> true),
              () -> originalHistory(layout, view.dimension())));
    }

    @Override
    public Optional<BlockDefaults> blockDefaults() {
      return registry.defaults();
    }

    @Override
    public Optional<FormLowering> formLowering() {
      return registry.lowering();
    }

    @Override
    public Optional<CapturedKits> kits() {
      return registry.kits();
    }

    @Override
    public Optional<KitBlocks> kitBlocks() {
      return registry.kitBlocks();
    }

    @Override
    public String block(int x, int y, int z) {
      return cells
          .at(new Position(x, y, z))
          .orElseThrow(() -> CapturedWorld.unknown(x, y, z))
          .block();
    }

    @Override
    public Optional<State> state(int x, int y, int z) {
      return cells
          .at(new Position(x, y, z))
          .map(content -> new State(content.block(), content.properties()));
    }

    @Override
    public Optional<Boolean> entity(int x, int y, int z) {
      return cells.at(new Position(x, y, z)).map(content -> content instanceof Content.WithPayload);
    }

    @Override
    public Optional<String> biome(int x, int y, int z) {
      return biomes.apply(new Position(x, y, z));
    }
  }

  /// Reconstructs the captured registry independently of whether a snapshot was selected.
  public static Optional<CapturedSolverInputs> prepare(
      ComponentRegistry.CapturedGeneration generation, EditorResult.SiteConstraints constraints)
      throws EngineIoException {
    return checked(constraints).map(world -> world.apply(generation));
  }

  /// Shares the selected registry and read-only snapshot index. The lowering, physics callbacks and
  /// store readers belong to the registration that asks for them.
  public static Optional<Function<ComponentRegistry.CapturedGeneration, CapturedSolverInputs>>
      checked(EditorResult.SiteConstraints constraints) throws EngineIoException {
    if (constraints.world().isEmpty()) return Optional.empty();
    var registry = capturedRegistry(constraints.registry().orElse(null));
    if (constraints.world().orElseThrow() instanceof EditorResult.WorldSelection.Absent) {
      return Optional.of(generation ->
          new CapturedSolverInputs(
              generation.parts(),
              emptyWorld(RegistryReads.of(registry, generation.loaded()), CapturedPhysics::absent),
              removed -> absent(removed, Map.of()),
              generation.loaded().referencePlaces()));
    }
    if (registry == null) return Optional.empty();
    var selected = (EditorResult.WorldSelection.Selected) constraints.world().orElseThrow();
    var files = new LinkedHashMap<String, byte[]>();
    selected.files().forEach((path, source) -> files.put(path, source.bytes()));
    var snapshot = SnapshotLoad.restore(selected.path(), files);
    if (snapshot.isEmpty()) return Optional.empty();
    var view = new SnapshotView(snapshot.orElseThrow().snapshot());
    return Optional.of(generation -> selectedWorld(generation, registry, view));
  }

  /// Each generation supplies its own executable physics and lowering rules.
  private static CapturedSolverInputs selectedWorld(
      ComponentRegistry.CapturedGeneration generation, Registry registry, SnapshotView view) {
    var reads = RegistryReads.of(registry, generation.loaded());
    var check = physicalCheck(() -> view, registry, physics(generation.loaded()));
    var world =
        new World(view::read, view::biomeAt, Optional.of(check), reads, Optional.of(view), null);
    return new CapturedSolverInputs(
        generation.parts(),
        world,
        removed -> check.stranded(removed, Map.of()),
        generation.loaded().referencePlaces());
  }

  /// The kits of a capture, read under the registry dump captured with it, which is parsed at the
  /// first kit and not before.
  public static CapturedKits kits(EditorResult.AuthoringCapture capture) {
    var selection =
        capture.constraints().flatMap(EditorResult.SiteConstraints::registry).orElse(null);
    return kits(() -> capturedRegistry(selection));
  }

  /// Kits read under the dump that `parse` gives. It is called for the first kit, and what it gives
  /// is kept for the others.
  static CapturedKits kits(Supplier<@Nullable Registry> parse) {
    return new Kits(parse);
  }

  /// The kits of one solve or one tool call. It is not safe for use from several threads, which
  /// read an element's kits before any component code runs.
  private static final class Kits implements CapturedKits {
    private final Supplier<@Nullable Registry> parse;
    private boolean parsed;
    private @Nullable Registry registry;

    private Kits(Supplier<@Nullable Registry> parse) {
      this.parse = parse;
    }

    @Override
    public Optional<org.assemblyengine.extension.api.kit.Kit> kit(
        String path, byte[] bytes, Consumer<String> turning) {
      return kit(path, bytes, turning, () -> {});
    }

    @Override
    public Optional<org.assemblyengine.extension.api.kit.Kit> kit(
        String path, byte[] bytes, Consumer<String> turning, Runnable surfaceRead) {
      if (!parsed) {
        registry = parse.get();
        parsed = true;
      }
      // No families: a solver or a tool gets a kit only of a bound site, so the compile has
      // already judged these bytes against them, and they add findings without changing a kit.
      return switch (KitReader.read(path, bytes, registry, null)) {
        case Outcome.Done<Kit> done ->
            Optional.of(new KitView(done.value(), registry, turning, surfaceRead));
        case Outcome.Refused<Kit> _ -> Optional.empty();
      };
    }
  }

  /// Uses only the checked selection held by the checkpoint, even when disk has changed.
  static @Nullable Registry capturedRegistry(@Nullable RegistrySelection selection) {
    if (selection instanceof RegistrySelection.Selected selected
        && Registry.read(selected.bytes().bytes()) instanceof Parsed.Accepted<Registry> accepted) {
      return accepted.value();
    }
    return null;
  }

  /// Uses the same block pack declarations in planning and in the retained worker.
  private static Map<String, Physics> physics(Loaded components) {
    var physics = new LinkedHashMap<String, Physics>();
    components
        .families()
        .forEach(family -> family.physics().ifPresent(value -> physics.put(family.block(), value)));
    return Map.copyOf(physics);
  }

  /// Converts the engine's exported cell types without requiring the extension API at that
  /// boundary.
  private static PhysicalCheck physicalCheck(
      Supplier<SnapshotView> snapshot, Registry registry, Map<String, Physics> physics) {
    return (removed, replacements) -> {
      var clears = List.copyOf(removed).stream().map(CapturedPhysics::position).toList();
      var states = new LinkedHashMap<Position, State>();
      replacements.forEach((at, state) -> states.put(position(at), state));
      var view = snapshot.get();
      return stranded(view::read, view.floorY(), registry, physics, clears, states).stream()
          .map(at -> new Cell(at.x(), at.y(), at.z()))
          .toList();
    };
  }

  private static Position position(Cell at) {
    return new Position(at.x(), at.y(), at.z());
  }

  /// Retains input validation and distinguishes absent data from a known empty edit.
  private static List<Cell> absent(List<Cell> removed, Map<Cell, State> replacements) {
    Objects.requireNonNull(removed).forEach(Objects::requireNonNull);
    Objects.requireNonNull(replacements)
        .forEach((cell, state) -> {
          Objects.requireNonNull(cell);
          Objects.requireNonNull(state);
        });
    throw new IllegalStateException("No stored snapshot");
  }

  /// Finds the cells affected by one simultaneous removal from the retained world.
  static List<Position> stranded(
      FloatingComponents.World before,
      long floorY,
      Registry registry,
      Map<String, Physics> physics,
      List<Position> removed) {
    return stranded(before, floorY, registry, physics, removed, Map.of());
  }

  /// Every edited position is a write for the physical rules, including replacements at clears.
  static List<Position> stranded(
      FloatingComponents.World before,
      long floorY,
      Registry registry,
      Map<String, Physics> physics,
      List<Position> removed,
      Map<Position, State> replacements) {
    var clears = List.copyOf(removed);
    var states = Map.copyOf(replacements);
    var overlay = checkedOverlay(before, registry, clears, states);
    if (overlay.isEmpty()) return List.of();
    FloatingComponents.World after =
        position -> {
          var replacement = overlay.get(position);
          return replacement == null ? before.at(position) : Optional.of(replacement);
        };
    var setters = new LinkedHashMap<Position, String>();
    overlay.keySet().forEach(position -> setters.put(position, "edit"));
    var evaluation = new PhysicsRules.Evaluation(physics, Map.of(), setters);
    var result = new TreeSet<Position>();
    FloatingComponents.newlyFloating(before, after, floorY, overlay.keySet())
        .forEach(result::addAll);
    PhysicsRules.falling(after, registry, evaluation).values().forEach(result::addAll);
    PhysicsRules.decaying(before, after, evaluation).values().forEach(result::addAll);
    for (Position position : clears) {
      if (!states.containsKey(position)) result.remove(position);
    }
    return List.copyOf(result);
  }

  /// Checks knownness and replacement states in footprint order before the rules see any edit.
  private static Map<Position, Content> checkedOverlay(
      FloatingComponents.World before,
      Registry registry,
      List<Position> clears,
      Map<Position, State> replacements) {
    var footprint = new TreeSet<>(clears);
    footprint.addAll(replacements.keySet());
    var overlay = new LinkedHashMap<Position, Content>();
    for (Position position : footprint) {
      if (before.at(position).isEmpty()) throw unknown(position);
      var state = replacements.get(position);
      overlay.put(position, state == null ? WriteCell.AIR : exact(registry, position, state));
    }
    return overlay;
  }

  /// An unregistered or incomplete state cannot enter the overlay as apparent support.
  private static Content exact(Registry registry, Position position, State state) {
    var family = registry.blocks().get(state.block());
    if (family == null) {
      throw new IllegalArgumentException(
          "Unregistered replacement block at " + coordinates(position) + ": " + state.block());
    }
    if (!family.states().contains(state.properties())) {
      throw new IllegalArgumentException(
          "Invalid exact replacement state at " + coordinates(position) + ": " + state.block());
    }
    return new Content.Plain(state.block(), state.properties());
  }

  private static IllegalStateException unknown(Position position) {
    return new IllegalStateException("Unknown cell at " + coordinates(position));
  }

  private static String coordinates(Position position) {
    return position.x() + "," + position.y() + "," + position.z();
  }
}

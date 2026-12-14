package org.assemblyengine.engine.plan;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Function;
import org.assemblyengine.engine.core.CapturedSolverInputs;
import org.assemblyengine.engine.core.CapturedWorld;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.registry.ComponentRegistry;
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
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  private CapturedPhysics() {}

  /// The world with no selected snapshot.
  public static CapturedWorld absentWorld() {
    return new World(_ -> Optional.empty(), _ -> Optional.empty());
  }

  /// Adapts a stored snapshot view without composing planned changes.
  public static CapturedWorld world(SnapshotView view) {
    return new World(view::read, view::biomeAt);
  }

  /// Indexes the planning snapshot only if there is a world observation to replay.
  static CapturedWorld planningWorld(SnapshotTiles snapshot) {
    var planning = new PlanningView(snapshot);
    return new World(at -> planning.view().read(at), at -> planning.view().biomeAt(at));
  }

  /// The planner's snapshot view, indexed on demand and shared by all replayed reads.
  private static final class PlanningView {
    private final SnapshotTiles snapshot;
    private @Nullable SnapshotView indexed;

    private PlanningView(SnapshotTiles snapshot) {
      this.snapshot = snapshot;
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
  }

  /// Projects captured cells and their biomes without exposing block entity payloads.
  private record World(FloatingComponents.World cells, Function<Position, Optional<String>> biomes)
      implements CapturedWorld {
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

  /// Reconstructs a selected snapshot and registry, or the explicit absent-world operation.
  public static Optional<CapturedSolverInputs> prepare(
      ComponentRegistry.CapturedGeneration generation, EditorResult.SiteConstraints constraints)
      throws EngineIoException {
    if (constraints.world().isEmpty()) return Optional.empty();
    if (constraints.world().orElseThrow() instanceof EditorResult.WorldSelection.Absent) {
      return Optional.of(
          new CapturedSolverInputs(generation.parts(), absentWorld(), CapturedPhysics::absent));
    }
    if (constraints.registry().isEmpty()
        || !(constraints.registry().orElseThrow()
            instanceof EditorResult.RegistrySelection.Selected selectedRegistry))
      return Optional.empty();
    if (!(Registry.read(selectedRegistry.bytes().bytes())
        instanceof Parsed.Accepted<Registry> registry)) return Optional.empty();
    var selected = (EditorResult.WorldSelection.Selected) constraints.world().orElseThrow();
    var files = new LinkedHashMap<String, byte[]>();
    selected.files().forEach((path, source) -> files.put(path, source.bytes()));
    var snapshot = SnapshotLoad.restore(selected.path(), files);
    if (snapshot.isEmpty()) return Optional.empty();
    var view = new SnapshotView(snapshot.orElseThrow().snapshot());
    var physics = new LinkedHashMap<String, Physics>();
    generation
        .loaded()
        .families()
        .forEach(family -> family.physics().ifPresent(value -> physics.put(family.block(), value)));
    return Optional.of(
        new CapturedSolverInputs(
            generation.parts(),
            world(view),
            removed -> {
              Objects.requireNonNull(removed).forEach(Objects::requireNonNull);
              var positions =
                  removed.stream().map(cell -> new Position(cell.x(), cell.y(), cell.z())).toList();
              return stranded(view::read, view.floorY(), registry.value(), physics, positions)
                  .stream()
                  .map(position ->
                      new CapturedSolverInputs.Cell(position.x(), position.y(), position.z()))
                  .toList();
            }));
  }

  private static List<CapturedSolverInputs.Cell> absent(List<CapturedSolverInputs.Cell> removed) {
    Objects.requireNonNull(removed).forEach(Objects::requireNonNull);
    throw new IllegalStateException("No stored snapshot");
  }

  /// Finds the cells affected by one simultaneous removal from the retained world.
  static List<Position> stranded(
      FloatingComponents.World before,
      long floorY,
      Registry registry,
      Map<String, Physics> physics,
      List<Position> removed) {
    Objects.requireNonNull(removed).forEach(Objects::requireNonNull);
    var footprint = new TreeSet<Position>(removed);
    for (Position position : footprint) {
      if (before.at(position).isEmpty()) throw unknown(position);
    }
    if (footprint.isEmpty()) return List.of();
    FloatingComponents.World after =
        position -> footprint.contains(position) ? Optional.of(AIR) : before.at(position);
    var setters = new LinkedHashMap<Position, String>();
    footprint.forEach(position -> setters.put(position, "removed"));
    var evaluation = new PhysicsRules.Evaluation(physics, Map.of(), setters);
    var result = new TreeSet<Position>();
    FloatingComponents.newlyFloating(before, after, floorY, footprint).forEach(result::addAll);
    PhysicsRules.falling(after, registry, evaluation).values().forEach(result::addAll);
    PhysicsRules.decaying(before, after, evaluation).values().forEach(result::addAll);
    result.removeAll(footprint);
    return List.copyOf(result);
  }

  private static IllegalStateException unknown(Position position) {
    return new IllegalStateException(
        "Unknown cell at " + position.x() + "," + position.y() + "," + position.z());
  }
}

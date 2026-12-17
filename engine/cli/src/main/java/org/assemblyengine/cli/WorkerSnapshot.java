package org.assemblyengine.cli;

import java.util.concurrent.ConcurrentSkipListMap;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.SolveInputs;
import org.assemblyengine.engine.solve.SolveInputs.Query;
import org.assemblyengine.engine.solve.SolveInputs.Read;
import org.assemblyengine.extension.api.space.BlockState;

/// Reads the retained world and records the exact projections used by a solver.
final class WorkerSnapshot implements SnapshotWorld {
  private final CapturedWorld world;
  private final ConcurrentSkipListMap<Query, JsonValue> observed = new ConcurrentSkipListMap<>();

  WorkerSnapshot(CapturedWorld world) {
    this.world = world;
  }

  @Override
  public String block(int x, int y, int z) {
    return world.block(x, y, z);
  }

  @Override
  public BlockState blockState(int x, int y, int z) {
    var state = world.state(x, y, z);
    var query = new Query(x, y, z, Read.STATE);
    observed.computeIfAbsent(
        query, _ -> state.<JsonValue>map(SolveInputs::state).orElse(JsonNull.NULL));
    return state
        .map(value -> new BlockState(value.block(), value.properties()))
        .orElseThrow(() -> CapturedWorld.unknown(x, y, z));
  }

  @Override
  public boolean hasBlockEntity(int x, int y, int z) {
    var present = world.entity(x, y, z);
    var query = new Query(x, y, z, Read.ENTITY);
    observed.computeIfAbsent(
        query,
        _ ->
            present
                .<JsonValue>map(value -> value ? JsonBoolean.TRUE : JsonBoolean.FALSE)
                .orElse(JsonNull.NULL));
    return present.orElseThrow(() -> CapturedWorld.unknown(x, y, z));
  }

  @Override
  public String biome(int x, int y, int z) {
    var query = new Query(x, y, z, Read.BIOME);
    JsonValue value =
        observed.computeIfAbsent(
            query,
            q ->
                world
                    .biome(q.x(), q.y(), q.z())
                    .<JsonValue>map(JsonString::new)
                    .orElse(JsonNull.NULL));
    if (value instanceof JsonString biome) return biome.value();
    throw CapturedWorld.unknown(x, y, z);
  }

  /// Encodes observations in position and read-kind order.
  JsonArray observations() {
    return new JsonArray(
        observed.entrySet().stream().map(e -> e.getKey().entry(e.getValue())).toList());
  }
}

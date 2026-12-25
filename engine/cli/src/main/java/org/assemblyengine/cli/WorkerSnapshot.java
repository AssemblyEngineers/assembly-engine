package org.assemblyengine.cli;

import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.Supplier;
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

/// Reads the retained world. For a solver it records the exact projections used.
final class WorkerSnapshot implements SnapshotWorld {
  private final CapturedWorld world;
  private final Reads reads;
  private final ConcurrentSkipListMap<Query, JsonValue> observed = new ConcurrentSkipListMap<>();

  /// Whether the reads are kept, which only a solve has a use for.
  enum Reads {
    RECORDED,
    UNRECORDED
  }

  WorkerSnapshot(CapturedWorld world) {
    this(world, Reads.RECORDED);
  }

  WorkerSnapshot(CapturedWorld world, Reads reads) {
    this.world = world;
    this.reads = reads;
  }

  @Override
  public String block(int x, int y, int z) {
    return world.block(x, y, z);
  }

  @Override
  public BlockState blockState(int x, int y, int z) {
    return observeState(x, y, z)
        .map(value -> new BlockState(value.block(), value.properties()))
        .orElseThrow(() -> CapturedWorld.unknown(x, y, z));
  }

  /// Records the state of a cell as a read, and gives it without refusing an unknown cell.
  Optional<CapturedWorld.State> observeState(int x, int y, int z) {
    var state = world.state(x, y, z);
    record(
        x, y, z, Read.STATE, () -> state.<JsonValue>map(SolveInputs::state).orElse(JsonNull.NULL));
    return state;
  }

  @Override
  public boolean hasBlockEntity(int x, int y, int z) {
    var present = world.entity(x, y, z);
    record(
        x,
        y,
        z,
        Read.ENTITY,
        () ->
            present
                .<JsonValue>map(value -> value ? JsonBoolean.TRUE : JsonBoolean.FALSE)
                .orElse(JsonNull.NULL));
    return present.orElseThrow(() -> CapturedWorld.unknown(x, y, z));
  }

  @Override
  public String biome(int x, int y, int z) {
    var biome = world.biome(x, y, z);
    record(x, y, z, Read.BIOME, () -> biome.<JsonValue>map(JsonString::new).orElse(JsonNull.NULL));
    return biome.orElseThrow(() -> CapturedWorld.unknown(x, y, z));
  }

  private void record(int x, int y, int z, Read read, Supplier<JsonValue> answer) {
    if (reads == Reads.UNRECORDED) return;
    observed.computeIfAbsent(new Query(x, y, z, read), _ -> answer.get());
  }

  /// Encodes observations in position and read-kind order.
  JsonArray observations() {
    return new JsonArray(
        observed.entrySet().stream().map(e -> e.getKey().entry(e.getValue())).toList());
  }
}

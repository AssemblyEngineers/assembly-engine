package org.assemblyengine.engine.render.scene;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.ResourceLocation;
import org.assemblyengine.engine.core.SceneReply;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredFile;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.FloatingComponents;
import org.assemblyengine.world.snapshot.SnapshotView;

/// Describes the first obstruction in a bounded column of saved cells. The face of that block is a
/// local observation. Connectivity through the resulting world is a separate planning rule.
public final class ColumnProbe {
  private static final Set<String> PARAMS = Set.of("snapshot", "registry", "columns", "blockIds");
  private static final Set<String> COLUMN = Set.of("x", "z", "minY", "maxY");
  private static final int MAX_COLUMNS = 16;
  private static final int MAX_BLOCK_IDS = 16;
  private static final int MAX_CELLS = 512;

  private ColumnProbe() {}

  /// Both identities are full fingerprints and the lists are in client order.
  private record Request(
      Fingerprint snapshot, Fingerprint registry, List<Column> columns, List<String> blockIds) {}

  /// A nonempty inclusive interval, bounded before the store is read.
  private record Column(long x, long z, long minY, long maxY) {
    /// Every observation echoes the interval, including when it yields no block to identify.
    private Map<String, JsonValue> observation(String status) {
      return new LinkedHashMap<>(
          Map.of(
              "x", new JsonInteger(x),
              "z", new JsonInteger(z),
              "minY", new JsonInteger(minY),
              "maxY", new JsonInteger(maxY),
              "status", new JsonString(status)));
    }
  }

  /// Validates the whole request before opening its files. A snapshot refusal takes precedence.
  public static SceneReply answer(SnapshotStore store, JsonValue params)
      throws EngineIoException, InterruptedException {
    Optional<Request> parsed = read(params);
    if (parsed.isEmpty()) return SceneReply.invalid();
    Request request = parsed.orElseThrow();
    checkInterrupted();
    return switch (store.loadSnapshot(new DigestPrefix(request.snapshot().digits()))) {
      case Outcome.Done<SnapshotLoad> snapshot -> answer(store, request, snapshot.value());
      case Outcome.Refused<SnapshotLoad> refused -> refusal(refused.findings().getFirst());
    };
  }

  /// The registry is opened only once the named snapshot has passed validation.
  private static SceneReply answer(SnapshotStore store, Request request, SnapshotLoad snapshot)
      throws EngineIoException, InterruptedException {
    checkInterrupted();
    String digest = request.registry().digits();
    Outcome<Registry> registry =
        switch (store.open(StoredKind.REGISTRY, new DigestPrefix(digest))) {
          case Outcome.Done<StoredFile> file -> StoreReader.readRegistry(file.value(), digest);
          case Outcome.Refused<StoredFile> refused -> refused.refusedAs();
        };
    return switch (registry) {
      case Outcome.Done<Registry> accepted -> probe(request, snapshot, accepted.value());
      case Outcome.Refused<Registry> refused -> refusal(refused.findings().getFirst());
    };
  }

  private static SceneReply refusal(Finding finding) {
    return new SceneReply.Refused(
        SceneReply.INVALID_PARAMS, "Invalid params", Optional.of(finding));
  }

  /// All columns share one snapshot view. The reply preserves list order, including repeats.
  private static SceneReply probe(Request request, SnapshotLoad snapshot, Registry registry)
      throws InterruptedException {
    checkInterrupted();
    var view = new SnapshotView(snapshot.snapshot());
    var columns = new ArrayList<JsonValue>(request.columns().size());
    for (Column column : request.columns()) {
      checkInterrupted();
      columns.add(probe(column, view, registry));
    }
    List<JsonValue> blocks =
        request.blockIds().stream()
            .<JsonValue>map(id ->
                new JsonObject(
                    Map.of(
                        "id",
                        new JsonString(id),
                        "listed",
                        registry.blocks().containsKey(id) ? JsonBoolean.TRUE : JsonBoolean.FALSE)))
            .toList();
    return new SceneReply.Result(
        new JsonObject(
            Map.of(
                "snapshot", new JsonString(request.snapshot().text()),
                "registry", new JsonString(request.registry().text()),
                "dimension", new JsonString(snapshot.snapshot().dimension()),
                "columns", new JsonArray(columns),
                "blocks", new JsonArray(blocks))));
  }

  /// Unknown evidence has priority over any block below it. Stop at the first non-air cell even
  /// when it cannot support the cell above. Finish at minY before decrementing the counter.
  private static JsonValue probe(Column column, SnapshotView view, Registry registry) {
    for (long y = column.maxY(); ; y--) {
      var at = view.read(new Position(column.x(), y, column.z()));
      if (at.isEmpty()) return new JsonObject(column.observation("unknown"));
      Content content = at.orElseThrow();
      if (!FloatingComponents.air(content)) return obstruction(column, y, content, registry);
      if (y == column.minY()) return new JsonObject(column.observation("clear"));
    }
  }

  /// An unclassified state is evidence of neither a sturdy nor a nonsturdy top face.
  private static JsonValue obstruction(Column column, long y, Content content, Registry registry) {
    var family = registry.blocks().get(content.block());
    if (family == null || !listedState(content.properties(), family.states().properties())) {
      return new JsonObject(column.observation("unknown"));
    }
    boolean sturdy =
        family.traits().sturdyFacesOf(content.properties()).contains(Registry.Direction.UP);
    var observed = column.observation(sturdy ? "sturdy" : "blocked");
    observed.put("y", new JsonInteger(y));
    observed.put("block", new JsonString(content.block()));
    return new JsonObject(observed);
  }

  /// A partial state can match a sturdy rule with fewer conditions than the registry's state has
  /// properties. Check the whole captured state before using that rule.
  private static boolean listedState(Map<String, String> state, Map<String, List<String>> listed) {
    return state.size() == listed.size()
        && state.entrySet().stream()
            .allMatch(property ->
                listed.getOrDefault(property.getKey(), List.of()).contains(property.getValue()));
  }

  private static void checkInterrupted() throws InterruptedException {
    if (Thread.interrupted()) throw new InterruptedException();
  }

  /// Bound the arrays before walking their members. A selector prefix cannot identify a probe.
  private static Optional<Request> read(JsonValue params) {
    if (!(params instanceof JsonObject(var fields))
        || !fields.keySet().equals(PARAMS)
        || !(fields.get("snapshot") instanceof JsonString(var snapshot))
        || !(fields.get("registry") instanceof JsonString(var registry))
        || !(fields.get("columns") instanceof JsonArray(var columns))
        || !(fields.get("blockIds") instanceof JsonArray(var blocks))
        || columns.isEmpty()
        || columns.size() > MAX_COLUMNS
        || blocks.size() > MAX_BLOCK_IDS) {
      return Optional.empty();
    }
    var snapshotId = Fingerprint.parse(snapshot);
    var registryId = Fingerprint.parse(registry);
    if (snapshotId.isEmpty() || registryId.isEmpty()) return Optional.empty();
    return readItems(snapshotId.orElseThrow(), registryId.orElseThrow(), columns, blocks);
  }

  /// Validate every entry before opening either file, retaining repeats in the supplied order.
  private static Optional<Request> readItems(
      Fingerprint snapshot, Fingerprint registry, List<JsonValue> columns, List<JsonValue> blocks) {
    var intervals = new ArrayList<Column>(columns.size());
    for (JsonValue value : columns) {
      var column = readColumn(value);
      if (column.isEmpty()) return Optional.empty();
      intervals.add(column.orElseThrow());
    }
    var blockIds = new ArrayList<String>(blocks.size());
    for (JsonValue value : blocks) {
      if (!(value instanceof JsonString(var id)) || !ResourceLocation.isValid(id)) {
        return Optional.empty();
      }
      blockIds.add(id);
    }
    return Optional.of(new Request(snapshot, registry, intervals, blockIds));
  }

  /// Check the inclusive span before any read, without letting either the difference or a final
  /// addition of one overflow.
  private static Optional<Column> readColumn(JsonValue value) {
    if (!(value instanceof JsonObject(var fields))
        || !fields.keySet().equals(COLUMN)
        || !(fields.get("x") instanceof JsonInteger(long x))
        || !(fields.get("z") instanceof JsonInteger(long z))
        || !(fields.get("minY") instanceof JsonInteger(long minY))
        || !(fields.get("maxY") instanceof JsonInteger(long maxY))) {
      return Optional.empty();
    }
    try {
      long distance = Math.subtractExact(maxY, minY);
      return distance >= 0 && distance < MAX_CELLS
          ? Optional.of(new Column(x, z, minY, maxY))
          : Optional.empty();
    } catch (ArithmeticException _) {
      return Optional.empty();
    }
  }
}

package org.assemblyengine.engine.solve;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.solve.CapturedWorld.BlockDefaults;
import org.assemblyengine.engine.solve.CapturedWorld.State;
import org.assemblyengine.sync.protocol.Content.Plain;
import org.jspecify.annotations.Nullable;

/// Keeps a solve's default state reads independent of all unqueried registry data.
public final class BlockDefaultObservations {
  private static final int MAX_BLOCK_ID_LENGTH = 256;
  private static final Pattern BLOCK_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

  private final @Nullable BlockDefaults registry;
  // A null value means the registry is known and does not contain this block.
  private final Map<String, @Nullable State> observed = new LinkedHashMap<>();
  private boolean registryObserved;

  /// Binds the observation set to one immutable registry selection.
  public BlockDefaultObservations(CapturedWorld world) {
    registry = world.blockDefaults().orElse(null);
  }

  /// Records a refusal before throwing it, since a solver may catch it and still finish.
  public synchronized Optional<State> observe(String block) {
    Objects.requireNonNull(block);
    registryObserved = true;
    var selected = registry;
    if (selected == null) {
      throw new IllegalStateException("No stored block registry");
    }
    // A malformed id cannot become registered, but its empty result requires a registry.
    if (!isBlockId(block)) return Optional.empty();
    if (!observed.containsKey(block)) observed.put(block, selected.state(block).orElse(null));
    return Optional.ofNullable(observed.get(block));
  }

  /// Records null for an unavailable registry and true when only its presence mattered. Per-block
  /// evidence also requires a registry. In that map, a null member marks an absent block and an
  /// empty object marks a registered propertyless block.
  public synchronized Optional<JsonValue> observation() {
    if (!registryObserved) return Optional.empty();
    if (registry == null) return Optional.of(JsonNull.NULL);
    if (observed.isEmpty()) return Optional.of(JsonBoolean.TRUE);
    var fields = new LinkedHashMap<String, JsonValue>();
    observed.forEach(
        (block, state) -> fields.put(block, state == null ? JsonNull.NULL : properties(state)));
    return Optional.of(new JsonObject(fields));
  }

  private static JsonObject properties(State state) {
    var fields = new LinkedHashMap<String, JsonValue>();
    state.properties().forEach((key, value) -> fields.put(key, new JsonString(value)));
    return new JsonObject(fields);
  }

  /// Validates recorded evidence before comparing it with a later registry selection.
  public static Predicate<CapturedWorld> read(CanonicalStream input) throws NotCanonical {
    Token type = input.next();
    if (type == Token.NULL) return world -> world.blockDefaults().isEmpty();
    if (type == Token.TRUE) return world -> world.blockDefaults().isPresent();
    if (type != Token.START_OBJECT) throw SolveInputs.invalid();
    var expected = new LinkedHashMap<String, @Nullable State>();
    for (Token key = input.next(); key != Token.END_OBJECT; key = input.next()) {
      if (key != Token.KEY) throw SolveInputs.invalid();
      String block = input.string();
      if (!isBlockId(block)) throw SolveInputs.invalid();
      expected.put(block, readState(input, block));
    }
    if (expected.isEmpty()) throw SolveInputs.invalid();
    return world ->
        world.blockDefaults().filter(defaults -> matches(defaults, expected)).isPresent();
  }

  private static boolean matches(BlockDefaults defaults, Map<String, @Nullable State> expected) {
    return expected.entrySet().stream()
        .allMatch(
            entry -> Objects.equals(defaults.state(entry.getKey()).orElse(null), entry.getValue()));
  }

  /// The canonical reader guarantees distinct properties in code point order. The protocol value
  /// checks their names and values without consulting a potentially different registry.
  private static @Nullable State readState(CanonicalStream input, String block)
      throws NotCanonical {
    Token type = input.next();
    if (type == Token.NULL) return null;
    if (type != Token.START_OBJECT) throw SolveInputs.invalid();
    var fields = new LinkedHashMap<String, String>();
    for (Token key = input.next(); key != Token.END_OBJECT; key = input.next()) {
      if (key != Token.KEY) throw SolveInputs.invalid();
      String property = input.string();
      SolveInputs.require(input, Token.STRING);
      fields.put(property, input.string());
    }
    var state = new Plain(block, fields);
    return new State(state.block(), state.properties());
  }

  private static boolean isBlockId(String block) {
    return block.length() <= MAX_BLOCK_ID_LENGTH && BLOCK_ID.matcher(block).matches();
  }
}

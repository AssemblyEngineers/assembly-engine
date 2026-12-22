package org.assemblyengine.engine.solve;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Box;
import org.jspecify.annotations.Nullable;

/// Runs a solve's lowerings and keeps what they depended on. The forms come from the solver and the
/// bounds are part of every context, so only the registry's blocks are recorded.
public final class LoweredBlockObservations {
  private final @Nullable FormLowering lowering;
  // A null value means the registry is known and does not contain this block.
  private final Map<String, @Nullable Fingerprint> observed = new LinkedHashMap<>();
  private boolean registryObserved;

  /// Binds the observations to one immutable registry selection.
  public LoweredBlockObservations(CapturedWorld world) {
    lowering = world.formLowering().orElse(null);
  }

  /// Lowers the forms. The blocks are recorded first, since a solver may catch a refusal and still
  /// finish.
  ///
  /// @throws IllegalStateException when there is no registry
  /// @throws IllegalArgumentException when a form reads the stored world or names another element
  public FormLowering.Result lower(String component, String kind, Box bounds, List<Form> forms) {
    var given = List.copyOf(forms);
    return observing(given).lower(component, kind, bounds, given);
  }

  /// Records a block that is turned for the solver outside a lowering, as [#lower] records a block
  /// of its forms. With no registry it records that there was none, and the turn is the caller's to
  /// refuse.
  public synchronized void turned(String block) {
    registryObserved = true;
    var selected = lowering;
    if (selected != null) {
      record(selected, block);
    }
  }

  /// The selected lowering, once every block the forms name is recorded.
  private synchronized FormLowering observing(List<Form> forms) {
    registryObserved = true;
    var selected = lowering;
    if (selected == null) {
      throw new IllegalStateException("No stored block registry");
    }
    for (String block : selected.blocks(forms)) {
      record(selected, block);
    }
    return selected;
  }

  /// Keeps what the registry says of a block. A name that is no block id is in no registry, so
  /// there is nothing about it to replay.
  private void record(FormLowering selected, String block) {
    if (BlockDefaultObservations.isBlockId(block) && !observed.containsKey(block)) {
      observed.put(block, selected.fingerprint(block).orElse(null));
    }
  }

  /// Records null for an unavailable registry and true when the forms named no block. In the map of
  /// blocks, null marks one the registry does not list.
  public synchronized Optional<JsonValue> observation() {
    if (!registryObserved) return Optional.empty();
    if (lowering == null) return Optional.of(JsonNull.NULL);
    if (observed.isEmpty()) return Optional.of(JsonBoolean.TRUE);
    var fields = new LinkedHashMap<String, JsonValue>();
    observed.forEach((block, print) ->
        fields.put(block, print == null ? JsonNull.NULL : new JsonString(print.text())));
    return Optional.of(new JsonObject(fields));
  }

  /// Validates recorded evidence before comparing it with a later registry selection.
  public static Predicate<CapturedWorld> read(CanonicalStream input) throws NotCanonical {
    Token type = input.next();
    if (type == Token.NULL) return world -> world.formLowering().isEmpty();
    if (type == Token.TRUE) return world -> world.formLowering().isPresent();
    if (type != Token.START_OBJECT) throw SolveInputs.invalid();
    var expected = new LinkedHashMap<String, @Nullable Fingerprint>();
    for (Token key = input.next(); key != Token.END_OBJECT; key = input.next()) {
      if (key != Token.KEY) throw SolveInputs.invalid();
      String block = input.string();
      if (!BlockDefaultObservations.isBlockId(block)) throw SolveInputs.invalid();
      Token value = input.next();
      if (value != Token.NULL && value != Token.STRING) throw SolveInputs.invalid();
      expected.put(block, value == Token.NULL ? null : new Fingerprint(input.string()));
    }
    if (expected.isEmpty()) throw SolveInputs.invalid();
    return world ->
        world.formLowering().filter(lowering -> matches(lowering, expected)).isPresent();
  }

  /// Whether a later selection gives every recorded block the same fingerprint, or still lists
  /// none.
  private static boolean matches(
      FormLowering lowering, Map<String, @Nullable Fingerprint> expected) {
    return expected.entrySet().stream()
        .allMatch(entry ->
            Objects.equals(lowering.fingerprint(entry.getKey()).orElse(null), entry.getValue()));
  }
}

package org.assemblyengine.engine.reference;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.ReferencePlace.Bound;
import org.assemblyengine.extension.api.ReferencePlace.Projection;
import org.assemblyengine.extension.api.ReferencePlace.Target;

/// Only verified registrations can supply reusable results. Each checked binding gets its own
/// table, even when it inherits the calculations of an earlier binding.
public final class BoundCalculations {
  private BoundCalculations() {}

  /// The registry recreates the component in a fresh loader on each invocation.
  public interface Isolated extends ReferencePlace.Calculation {
    /// The verified jars, including the declaring component and its dependencies.
    Map<String, Fingerprint> fingerprints();
  }

  /// Unwrap inherited calculations so a proposed or written design starts with an empty table.
  public static Map<Target, ReferencePlace> bind(Map<Target, ReferencePlace> available) {
    var result = new LinkedHashMap<Target, ReferencePlace>();
    available.forEach((target, place) -> {
      var calculation = place.calculation();
      if (calculation instanceof BoundCalculation bound) calculation = bound.isolated;
      if (calculation instanceof Isolated isolated) {
        place =
            new ReferencePlace(
                place.implementation(), place.inputs(), new BoundCalculation(isolated));
      }
      result.put(target, place);
    });
    return result;
  }

  /// The projection includes ordered nested references, effective values and their sources. The
  /// complete written members also distinguish inputs outside the projection.
  private record Key(
      Map<String, Fingerprint> fingerprints, Map<String, ?> members, Projection design) {}

  /// A failed calculation has the same spatial meaning as an explicit unknown. Retain only that
  /// immutable answer, so no component exception or loader escapes through the table.
  private record Answer(Optional<Bound> bound) {}

  /// Share the first answer for the complete input, including an unknown.
  public static Optional<Bound> calculate(
      ReferencePlace place, Map<String, ?> members, Projection design) {
    if (!(place.calculation() instanceof BoundCalculation bound)) {
      return invoke(place.calculation(), design).bound();
    }
    var key = new Key(bound.isolated.fingerprints(), members, design);
    return bound.results.computeIfAbsent(key, _ -> invoke(bound.isolated, design)).bound();
  }

  /// Run on this thread. Keep component failures separate from the engine's projection and
  /// validation, which must remain visible to the caller.
  private static Answer invoke(ReferencePlace.Calculation calculation, Projection design) {
    var task = new FutureTask<>(() -> calculation.calculate(design));
    task.run();
    if (task.state() != FutureTask.State.SUCCESS || task.resultNow() == null) {
      return new Answer(Optional.empty());
    }
    return new Answer(task.resultNow());
  }

  /// The table belongs to one kind in one binding and holds only immutable answers.
  private static final class BoundCalculation implements ReferencePlace.Calculation {
    private final Isolated isolated;
    private final Map<Key, Answer> results = new ConcurrentHashMap<>();

    BoundCalculation(Isolated isolated) {
      this.isolated = isolated;
    }

    /// Equal bindings can have independent tables at different stages of evaluation.
    @Override
    public boolean equals(Object other) {
      return other instanceof BoundCalculation bound && isolated.equals(bound.isolated);
    }

    /// Only the registration contributes to a binding's hash.
    @Override
    public int hashCode() {
      return isolated.hashCode();
    }

    /// A caller outside the checked path has no written members to supply.
    @Override
    public Optional<Bound> calculate(Projection design) {
      return isolated.calculate(design);
    }
  }
}

package org.assemblyengine.engine.reference;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.ReferencePlace.Bound;
import org.assemblyengine.extension.api.ReferencePlace.Projection;
import org.assemblyengine.extension.api.ReferencePlace.Target;
import org.assemblyengine.extension.api.space.Box;

/// Only verified registrations can supply reusable results. Each checked binding gets its own
/// table, even when it inherits the calculations of an earlier binding.
public final class BoundCalculations {
  private BoundCalculations() {}

  /// An isolated registration can be reconstructed in a fresh loader from the same jars.
  public record Registration(
      String implementation, List<ReferencePlace.Path> inputs, Map<String, Fingerprint> jars) {}

  /// A callback supplied directly by a caller has no verified identity across bindings.
  public static Optional<Map<Target, Registration>> registrations(
      Map<Target, ReferencePlace> calculations) {
    var result = new LinkedHashMap<Target, Registration>();
    for (var entry : calculations.entrySet()) {
      var place = entry.getValue();
      if (!(place.calculation() instanceof BoundCalculation bound)) return Optional.empty();
      result.put(
          entry.getKey(),
          new Registration(
              place.implementation(), place.inputs(), Map.copyOf(bound.isolated.fingerprints())));
    }
    return Optional.of(Map.copyOf(result));
  }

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

  /// Each table belongs to one immutable binding and one declaration. Within it the named element's
  /// written members determine its entire projection, including references and settings.
  private record Key(Map<String, Fingerprint> fingerprints, String name, Map<String, ?> members) {}

  /// A failed calculation has the same spatial meaning as an explicit unknown. Retain only that
  /// immutable answer, so no component exception or loader escapes through the table.
  private record Answer(Optional<Bound> bound) {}

  /// Project and calculate once per bound element. A projection failure never enters the table.
  public static Optional<Bound> calculate(
      ReferencePlace place, String name, Map<String, ?> members, Supplier<Projection> projection) {
    if (!(place.calculation() instanceof BoundCalculation bound)) {
      return invoke(place.calculation(), projection.get()).bound();
    }
    var key = new Key(bound.isolated.fingerprints(), name, members);
    return bound
        .results
        .computeIfAbsent(key, _ -> invoke(bound.isolated, projection.get()))
        .bound();
  }

  /// Run on this thread. Keep component failures separate from the engine's projection and
  /// validation, which must remain visible to the caller.
  private static Answer invoke(ReferencePlace.Calculation calculation, Projection design) {
    var task = new FutureTask<>(() -> calculation.calculate(design));
    task.run();
    if (task.state() != FutureTask.State.SUCCESS) return new Answer(Optional.empty());
    // A provider can bypass generic types. Inspect both containers before retaining their contents.
    Optional<?> result = task.resultNow();
    if (result == null || !(result.orElse(null) instanceof Bound bound)) {
      return new Answer(Optional.empty());
    }
    for (Object box : bound.boxes()) {
      if (!(box instanceof Box)) return new Answer(Optional.empty());
    }
    return new Answer(Optional.of(bound));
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

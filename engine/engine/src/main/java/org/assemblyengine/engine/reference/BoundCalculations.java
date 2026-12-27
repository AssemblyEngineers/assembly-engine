package org.assemblyengine.engine.reference;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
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

  /// Only a complete bound can be shared. Leave failures and unknowns on their original path.
  public static Optional<Bound> calculate(
      ReferencePlace place, Map<String, ?> members, Projection design) {
    if (!(place.calculation() instanceof BoundCalculation bound)) {
      return place.calculation().calculate(design);
    }
    var key = new Key(bound.isolated.fingerprints(), members, design);
    return Optional.ofNullable(
        bound.results.computeIfAbsent(key, _ -> bound.isolated.calculate(design).orElse(null)));
  }

  /// The table belongs to one kind in one binding and holds only immutable bounds.
  private static final class BoundCalculation implements ReferencePlace.Calculation {
    private final Isolated isolated;
    private final Map<Key, Bound> results = new ConcurrentHashMap<>();

    BoundCalculation(Isolated isolated) {
      this.isolated = isolated;
    }

    /// A caller outside the checked path has no written members to supply.
    @Override
    public Optional<Bound> calculate(Projection design) {
      return isolated.calculate(design);
    }
  }
}

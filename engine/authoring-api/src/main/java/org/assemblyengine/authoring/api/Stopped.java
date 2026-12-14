package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;

/// A solve that found no answer it could give, with its report and no data file.
///
/// @param summary what the solve says of itself
/// @param stops the places it stopped on, in the order `ae serve` reports them
public record Stopped(String summary, List<Stop> stops) implements Outcome {
  /// Copies the stops and checks the summary.
  ///
  /// @throws NullPointerException when a part is null or the list holds null
  public Stopped {
    Objects.requireNonNull(summary, "a stopped solve needs a summary");
    stops = List.copyOf(Objects.requireNonNull(stops, "a stopped solve needs its stops"));
  }
}

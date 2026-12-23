package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;

/// A completed solve or survey that reports why it could not propose anything.
///
/// @param summary a user-facing explanation of why the job stopped
/// @param stops the individual stops in report order, or an empty list if none apply
public record Stopped(String summary, List<Stop> stops) implements Outcome, SurveyOutcome {
  /// Copies the stops in report order.
  ///
  /// @throws NullPointerException when a part is null or the list holds null
  public Stopped {
    Objects.requireNonNull(summary, "a stopped solve needs a summary");
    stops = List.copyOf(Objects.requireNonNull(stops, "a stopped solve needs its stops"));
  }
}

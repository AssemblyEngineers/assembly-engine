package org.assemblyengine.authoring.api;

/// A solve's channel back to `ae serve`: what it reports as it goes, and whether the user cancelled
/// it.
public interface Job {
  /// Reports how much of the work is done of a known total.
  ///
  /// @throws IllegalArgumentException when `done` is below 0 or `total` is below `done`
  void progress(long done, long total);

  /// Reports how much of the work is done, for a solve that cannot tell its total.
  ///
  /// @throws IllegalArgumentException when `done` is below 0
  void progress(long done);

  /// Whether the job was cancelled. A solve that polls this between steps and returns once it is
  /// true ends its job well inside the time a cancel is given.
  boolean cancelled();
}

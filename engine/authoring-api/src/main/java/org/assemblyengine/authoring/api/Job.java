package org.assemblyengine.authoring.api;

/// Progress and cooperative cancellation for one solve or survey. The engine forwards progress only
/// while the callback runs and before cancellation.
public interface Job {
  /// Reports progress toward a known total.
  ///
  /// @param done the number of completed units of work
  /// @param total the total work in the same units, at least the number completed
  /// @throws IllegalArgumentException when `done` is below 0 or `total` is below `done`
  void progress(long done, long total);

  /// Reports progress when the total is unknown.
  ///
  /// @param done the number of completed units of work
  /// @throws IllegalArgumentException when `done` is below 0
  void progress(long done);

  /// Checks for a cancellation request. Poll between units of work so the callback can return
  /// promptly when the user cancels.
  ///
  /// @return true once cancellation has been requested
  boolean cancelled();
}

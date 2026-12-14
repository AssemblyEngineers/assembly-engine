package org.assemblyengine.sync.core;

/// The steps the mod takes in serving a stream, in order, for a test to read: `status 200`, `read
/// i` when box i begins to be read, `write i` once frame i is whole on the connection, `end
/// complete` or `end failed` once the end frame is, `closed` when the client has closed the
/// connection, `stalled` when the connection takes no byte of a frame, and `timed out` or `server
/// stopped` when the mod gives up waiting.
@FunctionalInterface
interface StreamTrace {
  /// A trace that records nothing.
  StreamTrace NONE = step -> {};

  /// Records a step.
  void step(String step);
}

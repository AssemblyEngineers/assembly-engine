package org.assemblyengine.sync.core;

import java.util.Optional;

/// The lines of a stream answer, made one at a time as the connection takes them, so that the
/// answer is never held whole and a line is read only after the one before it has been written.
interface FrameSource {
  /// The next line, or none once the last line was given.
  Optional<Line> next();

  /// A line of the answer: canonical JSON and the line feed after it.
  ///
  /// @param text the line, with its line feed
  /// @param written the step the trace records once the connection has taken the whole line
  record Line(String text, String written) {}
}

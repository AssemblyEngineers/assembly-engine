package org.assemblyengine.cli;

/// How a command's output is written: full text, short findings, or canonical JSON event lines.
enum Rendering {
  /// Finding lines and result lines for a reader.
  TEXT,
  /// One line for each explained finding.
  SHORT,
  /// One canonical JSON object for each event.
  JSON
}

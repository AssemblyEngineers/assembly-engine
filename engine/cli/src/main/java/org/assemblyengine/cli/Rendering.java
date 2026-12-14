package org.assemblyengine.cli;

/// How a command's output is written: the text rendering, or the canonical JSON event lines that
/// the global option `--json` selects.
enum Rendering {
  /// Finding lines and result lines for a reader.
  TEXT,
  /// One canonical JSON object for each event.
  JSON
}

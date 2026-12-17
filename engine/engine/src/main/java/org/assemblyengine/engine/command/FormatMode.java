package org.assemblyengine.engine.command;

/// What formatting does with a file that is not in canonical form.
public enum FormatMode {
  /// Rewrite the file.
  REWRITE,
  /// Refuse, and leave the file as it is.
  CHECK
}

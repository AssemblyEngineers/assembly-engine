package org.assemblyengine.engine.editor;

/// The kind and captured identity of a watched input.
public record WatchedInput(Kind kind, String path) {
  /// Input kinds that can affect an editor compile.
  public enum Kind {
    DESIGN,
    DATA,
    LOCK,
    JAR
  }
}

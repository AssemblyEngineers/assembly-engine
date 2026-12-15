package org.assemblyengine.authoring.api;

/// Signals an ordinary refusal from a pick, numeric range or gesture callback. Throw this before
/// mutating the session. The engine retains its previous state and accepts later input.
public final class ToolInputRefused extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /// Creates a refusal with the standard input message.
  public ToolInputRefused() {
    super("Input refused");
  }
}

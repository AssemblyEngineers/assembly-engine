package org.assemblyengine.authoring.api;

/// Refuses a pick, numeric range or geometric gesture without changing or ending the session.
public final class ToolInputRefused extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /// Signals an ordinary input refusal without a tool failure.
  public ToolInputRefused() {
    super("Input refused");
  }
}

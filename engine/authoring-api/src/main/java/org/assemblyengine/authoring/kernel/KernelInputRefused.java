package org.assemblyengine.authoring.kernel;

/// Refuses a member-backed operation without altering or ending its session.
public final class KernelInputRefused extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /// Signals an invalid kernel operation rather than a component failure.
  public KernelInputRefused() {
    super("Invalid params");
  }
}

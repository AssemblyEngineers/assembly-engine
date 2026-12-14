package org.assemblyengine.engine.reader;

import org.assemblyengine.engine.core.Cause;

/// Ends a read at the first invalid value and carries its refusal to the reader boundary.
public final class Abort extends RuntimeException {
  private static final long serialVersionUID = 1L;
  private final transient Refusal refusal;

  /// Carries a refusal and the model failure behind it.
  public Abort(Refusal refusal, Throwable cause) {
    super(refusal.reason(), cause);
    this.refusal = refusal;
  }

  /// Carries a refusal to the reader boundary.
  public Abort(Refusal refusal) {
    super(refusal.reason());
    this.refusal = refusal;
  }

  /// Carries a refusal that says only its cause.
  public static Abort because(Cause cause) {
    return new Abort(new Refusal(cause));
  }

  /// The reason the read stopped.
  public Refusal refusal() {
    return refusal;
  }
}

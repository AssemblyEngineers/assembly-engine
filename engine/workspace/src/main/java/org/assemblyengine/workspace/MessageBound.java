package org.assemblyengine.workspace;

/// How long a message may be. `ae serve` holds its queues to it, and both it and `ae lsp` refuse a
/// reply that is longer.
public final class MessageBound {
  /// The most bytes of body: 64 MiB.
  public static final int BYTES = 64 * 1024 * 1024;

  private MessageBound() {}
}

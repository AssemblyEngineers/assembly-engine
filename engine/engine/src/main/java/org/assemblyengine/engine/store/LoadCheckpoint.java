package org.assemblyengine.engine.store;

/// A boundary where a snapshot load can stop and discard its partial result.
@FunctionalInterface
interface LoadCheckpoint<E extends Exception> {
  LoadCheckpoint<RuntimeException> NONE = () -> {};
  LoadCheckpoint<InterruptedException> INTERRUPTIBLE =
      () -> {
        if (Thread.interrupted()) throw new InterruptedException();
      };

  /// Throws if the current load should stop at this boundary.
  void check() throws E;
}

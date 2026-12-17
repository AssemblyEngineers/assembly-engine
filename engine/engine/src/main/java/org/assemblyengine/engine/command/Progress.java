package org.assemblyengine.engine.command;

/// Receives the number of files read so far.
@FunctionalInterface
public interface Progress {
  /// Called after each file, with the files read and the files there are.
  void reached(int done, int total);
}

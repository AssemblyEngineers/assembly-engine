package org.assemblyengine.engine.plan.directory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/// Lists a directory tree. [Files#walk] reports a directory it cannot read as an unchecked
/// exception from the middle of the stream, which would reach the command boundary as an engine
/// fault, so the failure is turned back into the I/O failure it is. It is public for the renders
/// reader, which lists a plan's `renders/` the way the plan reader lists the plan.
public final class DirectoryTree {
  private DirectoryTree() {}

  /// The root and everything under it, in the order the walk finds them.
  public static List<Path> paths(Path root) throws IOException {
    try (Stream<Path> walk = Files.walk(root)) {
      return walk.toList();
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
  }
}

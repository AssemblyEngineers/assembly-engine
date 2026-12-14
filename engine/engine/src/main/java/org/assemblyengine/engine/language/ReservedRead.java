package org.assemblyengine.engine.language;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/// A no-follow read that refuses a replacement of the file or any directory below its owner.
record ReservedRead(Path root, Path file, List<Object> before) {
  /// Records the expected type and identity at every level below the site or library root.
  static ReservedRead prepare(Path root, Path file) throws IOException {
    var observations = new ArrayList<Object>();
    Path current = root;
    for (Path part : root.relativize(file)) {
      current = current.resolve(part);
      observations.add(identity(current, file));
    }
    return new ReservedRead(root, file, observations);
  }

  /// Notifications bracket the read at deterministic filesystem observation boundaries.
  enum Phase {
    BEFORE_OPEN,
    AFTER_READ
  }

  /// Observes an individual read without changing the process-wide filesystem provider.
  @FunctionalInterface
  interface Observer {
    /// Runs at one observation boundary.
    void at(Phase phase) throws IOException;
  }

  /// Opens only the named leaf with the supplied options.
  @FunctionalInterface
  interface Open {
    /// Returns a stream for the leaf, not any link target.
    java.io.InputStream open(Path path, java.nio.file.OpenOption... options) throws IOException;
  }

  /// Reads a listed regular file, refusing a changed leaf or parent before returning its bytes.
  byte[] read(Observer observer, Open open) throws IOException {
    observer.at(Phase.BEFORE_OPEN);
    verify();
    byte[] bytes;
    try (var in = open.open(file, LinkOption.NOFOLLOW_LINKS)) {
      bytes = in.readAllBytes();
    }
    observer.at(Phase.AFTER_READ);
    verify();
    return bytes;
  }

  /// Rechecks both the leaf and its chain of directories against the original observation.
  private void verify() throws IOException {
    Path current = root;
    int index = 0;
    for (Path part : root.relativize(file)) {
      current = current.resolve(part);
      if (!before.get(index++).equals(identity(current, file))) throw unsafe(current);
    }
  }

  /// Reads the expected type at every observation and copies fallback values, not live attributes.
  private static Object identity(Path current, Path file) throws IOException {
    var attrs = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if (!(current.equals(file) ? attrs.isRegularFile() : attrs.isDirectory()))
      throw unsafe(current);
    var key = attrs.fileKey();
    return key != null ? key : new Stamp(attrs.size(), attrs.lastModifiedTime());
  }

  /// Immutable comparison values for providers without file keys.
  private record Stamp(long size, java.nio.file.attribute.FileTime modified) {}

  private static IOException unsafe(Path path) {
    return new IOException("unsafe reserved entry: " + path);
  }
}

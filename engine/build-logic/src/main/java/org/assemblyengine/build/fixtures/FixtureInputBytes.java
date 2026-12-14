package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// Reads a fixture manifest input. The reference hosts judge solved files independently of the
/// engine.
final class FixtureInputBytes {
  private FixtureInputBytes() {}

  /// Checks each reserved ancestor as well as the leaf, using the site or linked library as its
  /// root.
  static Optional<byte[]> read(Path file, String path) throws IOException {
    return read(file, path, FixtureInputBytes::open);
  }

  @FunctionalInterface
  interface Read {
    byte[] bytes(Path file, LinkOption... options) throws IOException;
  }

  private static byte[] open(Path file, LinkOption... options) throws IOException {
    try (var input = Files.newInputStream(file, options)) {
      return input.readAllBytes();
    }
  }

  static Optional<byte[]> read(Path file, String path, Read read) throws IOException {
    String libraries = ".ae/libraries/";
    int start = path.startsWith(libraries) ? path.indexOf('/', libraries.length()) + 1 : 0;
    String below = path.substring(start);
    if (!below.startsWith("data/solved/")) {
      return Files.isRegularFile(file) ? Optional.of(Files.readAllBytes(file)) : Optional.empty();
    }
    Path root = file;
    for (int levels = Path.of(below).getNameCount(); levels > 0; levels--) root = root.getParent();
    List<Object> before;
    try {
      before = identities(root, file);
    } catch (java.nio.file.NoSuchFileException missing) {
      return Optional.empty();
    }
    byte[] bytes = read.bytes(file, LinkOption.NOFOLLOW_LINKS);
    if (!before.equals(identities(root, file)))
      throw new IOException("changed solved entry: " + file);
    return Optional.of(bytes);
  }

  /// Copies comparison values; a provider's attributes may change when the directory entry changes.
  private static List<Object> identities(Path root, Path file) throws IOException {
    var keys = new ArrayList<>();
    Path current = root;
    for (Path part : root.relativize(file)) {
      current = current.resolve(part);
      var attrs =
          Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      if (!(current.equals(file) ? attrs.isRegularFile() : attrs.isDirectory()))
        throw new IOException("invalid solved entry: " + current);
      var key = attrs.fileKey();
      keys.add(key != null ? key : new Stamp(attrs.size(), attrs.lastModifiedTime()));
    }
    return keys;
  }

  private record Stamp(long size, FileTime modified) {}
}

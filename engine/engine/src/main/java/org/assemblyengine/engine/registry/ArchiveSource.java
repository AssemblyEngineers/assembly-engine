package org.assemblyengine.engine.registry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineIoException;

/// The editor identity of a locked archive and the bytes read from that source, if present. The
/// registry treats the captured array as read-only.
record ArchiveSource(String inputPath, Optional<byte[]> bytes) {
  /// Uses the same resolved target for the input identity and the read, even if the locked link is
  /// retargeted. A dangling link still records the identity of its missing target.
  static ArchiveSource read(Path site, String path) throws EngineIoException {
    Path file = site.resolve(path);
    if (!Files.isRegularFile(file)) {
      return new ArchiveSource(inputPath(site, file, path), Optional.empty());
    }

    try {
      Path target = file.toRealPath();
      String input = identity(site.toRealPath(), target, path);
      return new ArchiveSource(input, Optional.of(Files.readAllBytes(target)));
    } catch (IOException failure) {
      throw new EngineIoException(path, "reading the jar", failure);
    }
  }

  /// A verdict needs no editor identity. Distinguish an absent archive from a failed lookup,
  /// including a disappearance between the regular file check and the read.
  static ArchiveSource readForCompatibility(Path site, String path) throws EngineIoException {
    Path file = site.resolve(path);
    try {
      if (!Files.readAttributes(file, BasicFileAttributes.class).isRegularFile()) {
        return new ArchiveSource(path, Optional.empty());
      }
      Path target = file.toRealPath();
      ComponentRegistry.latch.readingArchive(file);
      return new ArchiveSource(path, Optional.of(Files.readAllBytes(target)));
    } catch (IOException failure) {
      if (failure instanceof NoSuchFileException && Files.notExists(file)) {
        return new ArchiveSource(path, Optional.empty());
      }
      throw new EngineIoException(path, "reading the jar", failure);
    }
  }

  /// Names a linked jar without reading it, using its external target even when absent.
  static String inputPath(Path site, Path file, String path) throws EngineIoException {
    try {
      Path root = site.toRealPath();
      return resolvedPath(file, path).map(target -> identity(root, target, path)).orElse(path);
    } catch (IOException failure) {
      throw new EngineIoException(path, "resolving the jar", failure);
    }
  }

  /// Within the site, the lock's path is the input name even when it links to another local file.
  private static String identity(Path root, Path target, String path) {
    return target.startsWith(root) ? path : target.toUri().toString();
  }

  /// Resolves links and parents in filesystem order, including absent targets.
  static Optional<Path> resolvedPath(Path file, String path) throws EngineIoException {
    try {
      Path absolute = file.toAbsolutePath();
      Path candidate = absolute.getRoot();
      var pending = new ArrayDeque<Path>();
      absolute.forEach(pending::addLast);
      int followed = 0;
      while (!pending.isEmpty()) {
        Path part = pending.removeFirst();
        if (part.toString().equals("..")) {
          if (candidate.getParent() != null) candidate = candidate.getParent();
        } else if (!part.toString().equals(".")) {
          Path next = candidate.resolve(part);
          if (!Files.isSymbolicLink(next)) {
            candidate = next;
          } else {
            // Bound expansion even when a cycle grows the remaining path on every traversal.
            if (++followed > 40) return Optional.empty();
            Path target = Files.readSymbolicLink(next);
            if (target.isAbsolute()) candidate = target.getRoot();
            for (int i = target.getNameCount() - 1; i >= 0; i--) {
              pending.addFirst(target.getName(i));
            }
          }
        }
      }
      return Optional.of(candidate);
    } catch (IOException failure) {
      throw new EngineIoException(path, "resolving the jar", failure);
    }
  }
}

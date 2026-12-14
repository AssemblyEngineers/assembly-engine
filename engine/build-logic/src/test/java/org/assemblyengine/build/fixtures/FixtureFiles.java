package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/// Reads repository files into a throwaway fixture repository and mutates its copies.
final class FixtureFiles {
  private final Path repository;
  private final Path temp;

  FixtureFiles(Path repository, Path temp) {
    this.repository = repository;
    this.temp = temp;
  }

  // Copies a file or a directory tree from the repository without replacing a destination.
  void copy(String from, String to) {
    Path source = source(repository, from);
    try (Stream<Path> paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = temp.resolve(to).resolve(source.relativize(path).toString());
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
          Files.createDirectories(target);
        } else {
          Files.createDirectories(target.getParent());
          Files.copy(path, target, LinkOption.NOFOLLOW_LINKS);
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// Resolves real fixture inputs from the generated view without redirecting throwaway
  /// repositories.
  static Path source(Path repository, String relative) {
    String prefix = "engine/conformance/fixtures";
    Path checkout =
        Path.of(System.getProperty("assembly.engineDir")).getParent().toAbsolutePath().normalize();
    if (repository.toAbsolutePath().normalize().equals(checkout)
        && (relative.equals(prefix) || relative.startsWith(prefix + "/"))) {
      Path root = Path.of(System.getProperty("assembly.fixtureRoot"));
      return relative.equals(prefix) ? root : root.resolve(relative.substring(prefix.length() + 1));
    }
    return repository.resolve(relative);
  }

  // Replaces text in a copied file, failing when the text is not there.
  void replace(String relative, String from, String to) {
    String text = read(relative);
    assertTrue(text.contains(from), relative + " does not contain " + from);
    write(relative, text.replace(from, to));
  }

  void append(String relative, String text) {
    write(relative, read(relative) + text);
  }

  void replaceCreatingParents(String relative, String from, String to) {
    String text = read(relative);
    assertTrue(text.contains(from), relative + " does not contain " + from);
    writeCreatingParents(relative, text.replace(from, to));
  }

  void appendCreatingParents(String relative, String text) {
    writeCreatingParents(relative, read(relative) + text);
  }

  void writeCreatingParents(String relative, String text) {
    try {
      Path file = temp.resolve(relative);
      Files.createDirectories(file.getParent());
      Files.writeString(file, text, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  String read(String relative) {
    try {
      return Files.readString(temp.resolve(relative), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  void write(String relative, String text) {
    try {
      Files.writeString(temp.resolve(relative), text, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  void remove(String relative) {
    try (Stream<Path> paths = Files.walk(temp.resolve(relative))) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// What the conformance runs of the scene fixtures share: a case's site laid out on disk, the
/// digest of every file of a site, and the files a request is expected to write.
final class SceneCases {
  // A file of the site, or the target of a link, as the comparison of a site's files holds it.
  static final String LINK = "link to ";

  private SceneCases() {}

  /// Copies a case's site, every file but the case's own, keeping each symbolic link a link.
  static void lay(Path directory, Path site, Set<String> caseFiles) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path from : walk.skip(1).toList()) {
        Path relative = directory.relativize(from);
        if (caseFiles.contains(relative.getName(0).toString())) {
          continue;
        }

        Path to = site.resolve(relative.toString());
        if (Files.isSymbolicLink(from)) {
          Files.createSymbolicLink(to, Files.readSymbolicLink(from));
        } else if (Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS)) {
          Files.createDirectories(to);
        } else {
          Files.copy(from, to);
        }
      }
    }
  }

  /// Every file of a site and every link, by path: the SHA-256 of a file's bytes, or the target of
  /// a link, which is not followed. A link to a folder is not entered, so what lies behind it is
  /// held by the folder's own entries.
  static Map<String, String> files(Path site) throws IOException {
    var files = new TreeMap<String, String>();
    try (Stream<Path> walk = Files.walk(site)) {
      for (Path path : walk.toList()) {
        String name = site.relativize(path).toString().replace('\\', '/');
        if (Files.isSymbolicLink(path)) {
          files.put(name, LINK + Files.readSymbolicLink(path));
        } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
          files.put(name, sha256(Files.readAllBytes(path)));
        }
      }
    }
    return files;
  }

  /// The files a request case writes: those under `expected/.ae/scene/`, and those `files.txt`
  /// lists by path and digest.
  static Map<String, String> written(Path expected) throws IOException {
    var written = new TreeMap<String, String>();
    Path scene = expected.resolve(".ae").resolve("scene");
    if (Files.isDirectory(scene)) {
      for (Map.Entry<String, String> file : files(scene).entrySet()) {
        written.put(".ae/scene/" + file.getKey(), file.getValue());
      }
    }

    Path listed = expected.resolve("files.txt");
    if (Files.exists(listed)) {
      for (String line : CaseFiles.lines(listed)) {
        int space = line.indexOf(' ');
        written.put(line.substring(0, space), line.substring(space + 1));
      }
    }
    return written;
  }

  /// The case directories of a fixtures folder that hold the file, in name order.
  static List<Path> cases(Path fixtures, String marker) throws IOException {
    try (Stream<Path> list = Files.list(fixtures)) {
      return list.filter(directory -> Files.isRegularFile(directory.resolve(marker)))
          .sorted()
          .toList();
    }
  }

  static String name(Path directory) {
    return directory.getFileName().toString();
  }

  static JsonObject json(Path file) throws IOException {
    return json(Files.readString(file, StandardCharsets.UTF_8));
  }

  static JsonObject json(String text) {
    var read =
        assertInstanceOf(
            ReadResult.Accepted.class, CanonicalJson.read(text.getBytes(StandardCharsets.UTF_8)));
    return (JsonObject) read.value();
  }

  static String canonical(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }

  static String text(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8);
  }

  static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every JVM has SHA-256", e);
    }
  }
}

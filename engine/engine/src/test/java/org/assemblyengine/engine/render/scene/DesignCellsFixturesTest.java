package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.SceneReply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Answers every design cells request of the scene tiles fixtures over a copy of the case's site
/// and holds the answer, the error and every file the request writes to what the case expects, byte
/// for byte, with the symbolic links of the store left as the case has them and nothing read,
/// written or removed through one.
class DesignCellsFixturesTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "scene-tiles");
  // What a case holds beside the site it states.
  private static final Set<String> NOT_SITE =
      Set.of("expected", "case.txt", "request.json", "design.txt", "findings.txt");

  @TempDir Path work;

  @Test
  void everyDesignCellsCaseIsAnsweredAndLeavesTheStoreAsTheCaseExpects() throws Exception {
    int checked = 0;

    for (Path directory : cases()) {
      var request = (JsonObject) read(directory.resolve("request.json"));
      if (!request.members().get("method").equals(new JsonString(DesignCellsRequest.METHOD))) {
        continue;
      }

      check(directory, request.members().get("params"), work.resolve("case-" + checked));
      checked++;
    }

    assertTrue(checked >= 11, "the design cells cases checked: " + checked);
  }

  private static void check(Path directory, JsonValue params, Path site) throws Exception {
    copySite(directory, site);
    var before = files(site);
    Path facts = directory.resolve("design.txt");
    // A case with no facts is a session in which no compile has bound.
    List<String> lines = Files.exists(facts) ? Files.readAllLines(facts) : List.of();

    SceneReply reply = DesignCellsRequest.answer(site, params, DesignFacts.read(lines));

    Path expected = directory.resolve("expected");
    String name = directory.getFileName().toString();
    JsonValue answered =
        switch (reply) {
          case SceneReply.Result result -> result.value();
          case SceneReply.Refused refused -> refused.error();
        };
    String file = reply instanceof SceneReply.Result ? "result.json" : "error.json";
    assertArrayEquals(
        Files.readAllBytes(expected.resolve(file)), CanonicalJson.write(answered), name);

    // The store is what it was, with the files the request wrote and no others, a scratch file
    // among them.
    var wanted = new TreeMap<>(before);
    files(expected)
        .forEach((path, bytes) -> {
          if (path.startsWith(".ae/scene/")) {
            wanted.put(path, bytes);
          }
        });
    var after = files(site);
    assertEquals(wanted.keySet(), after.keySet(), name);
    for (var entry : wanted.entrySet()) {
      assertArrayEquals(entry.getValue(), after.get(entry.getKey()), name + " " + entry.getKey());
    }
  }

  /// The regular files under a folder by path, not following a link.
  private static Map<String, byte[]> files(Path root) throws IOException {
    var files = new TreeMap<String, byte[]>();
    try (Stream<Path> walk = Files.walk(root)) {
      for (Path path : walk.toList()) {
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
          files.put(root.relativize(path).toString(), Files.readAllBytes(path));
        }
      }
    }

    return files;
  }

  /// Copies the site a case states, keeping a symbolic link as the link it is.
  private static void copySite(Path directory, Path site) throws IOException {
    Files.createDirectories(site);
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.toList()) {
        Path relative = directory.relativize(path);
        boolean aside =
            relative.getNameCount() > 0 && NOT_SITE.contains(relative.getName(0).toString());
        if (relative.toString().isEmpty() || aside) {
          continue;
        }

        Path target = site.resolve(relative.toString());
        if (Files.isSymbolicLink(path)) {
          Files.createSymbolicLink(target, Files.readSymbolicLink(path));
        } else if (Files.isDirectory(path)) {
          Files.createDirectories(target);
        } else {
          Files.copy(path, target);
        }
      }
    }
  }

  private static List<Path> cases() throws IOException {
    try (Stream<Path> listing = Files.list(FIXTURES)) {
      return listing
          .filter(Files::isDirectory)
          .filter(directory -> Files.exists(directory.resolve("request.json")))
          .sorted()
          .toList();
    }
  }

  private static JsonValue read(Path file) throws IOException {
    return ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(file))).value();
  }
}

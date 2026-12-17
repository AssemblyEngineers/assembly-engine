package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.engine.editor.WatchedInput;
import org.assemblyengine.engine.editor.WatchedInput.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises watched input classification before and after disk changes.
class EditorWatchedPathTest {
  @TempDir Path site;

  @Test
  void classifiesSiteAndLockedLibraryFilesAcrossCreationAndDeletion() throws Exception {
    String library = ".ae/libraries/" + "c".repeat(64);
    Path target = Files.createTempDirectory(site.getParent(), "watched-library-");
    Files.createDirectories(site.resolve(".ae/libraries"));
    Files.createSymbolicLink(site.resolve(library), target);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.lib\":\"sha256:" + "c".repeat(64) + "\"}}");
    Files.createDirectories(site.resolve("data/.hidden"));
    Files.createDirectories(target.resolve("data/.hidden"));
    Files.createSymbolicLink(site.resolve("data/link"), target);
    Files.createSymbolicLink(target.resolve("data/link"), site);
    var engine = new Engine(site);

    for (String path :
        new String[] {
          "new.ae", library + "/new.ae", "data/.hidden/new.bin", library + "/data/.hidden/new.bin"
        }) {
      Kind kind = path.contains("data/") ? Kind.DATA : Kind.DESIGN;
      assertEquals(
          Optional.of(new WatchedInput(kind, path)),
          engine.editorWatchedPath(site.resolve(path)),
          path);
      Files.writeString(site.resolve(path), "content");
      assertEquals(
          Optional.of(new WatchedInput(kind, path)),
          engine.editorWatchedPath(site.resolve(path)),
          path);
      Files.delete(site.resolve(path));
      assertEquals(
          Optional.of(new WatchedInput(kind, path)),
          engine.editorWatchedPath(site.resolve(path)),
          path);
    }
    for (String path :
        new String[] {
          ".hidden/a.ae",
          "data/link/a",
          library + "/data/link/a",
          ".ae/libraries/unlocked/data/a",
          "readme.txt"
        }) {
      assertEquals(Optional.empty(), engine.editorWatchedPath(site.resolve(path)), path);
    }
  }

  @Test
  void watchesUnsafeSolvedEntriesButNotTheirTargets() throws Exception {
    var engine = new Engine(site);
    Path solved = Files.createDirectories(site.resolve("data/solved"));
    Files.createDirectory(solved.resolve("old"));
    Files.createSymbolicLink(solved.resolve("route.grade"), site.resolve("missing"));
    for (String path : new String[] {"data/solved/old", "data/solved/route.grade"}) {
      assertEquals(
          Optional.of(new WatchedInput(Kind.DATA, path)),
          engine.editorWatchedPath(site.resolve(path)));
    }
    assertEquals(Optional.empty(), engine.editorWatchedPath(solved.resolve("route.grade/hidden")));
  }

  @Test
  void classifiesLockAndLockedJarIncludingAnAbsentExternalTarget() throws Exception {
    String digest = "d".repeat(64);
    String jar = ".ae/components/" + digest + ".jar";
    Files.createDirectories(site.resolve(".ae/components"));
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"fixture.test\":\"sha256:" + digest + "\"},\"libraries\":{}}");
    Path external = site.getParent().toRealPath().resolve("missing-" + digest + ".jar");
    Path intermediate = site.resolve(".ae/components/target-link");
    Files.createSymbolicLink(intermediate, external);
    Files.createSymbolicLink(site.resolve(jar), intermediate.getFileName());
    var engine = new Engine(site);

    assertEquals(
        Optional.of(new WatchedInput(Kind.LOCK, "ae.lock")),
        engine.editorWatchedPath(site.resolve("ae.lock")));
    assertEquals(
        Optional.of(new WatchedInput(Kind.JAR, external.toUri().toString())),
        engine.editorWatchedPath(site.resolve(jar)));
    assertEquals(
        Optional.of(new WatchedInput(Kind.JAR, external.toUri().toString())),
        engine.editorWatchedPath(external));
    assertEquals(
        Optional.empty(), engine.editorWatchedPath(site.resolve(".ae/components/other.jar")));
  }

  @Test
  void classifiesInternalLockedJarTargetAcrossCreationAndDeletion() throws Exception {
    String digest = "e".repeat(64);
    String jar = ".ae/components/" + digest + ".jar";
    Files.createDirectories(site.resolve(".ae/components"));
    Files.createDirectories(site.resolve("vendor/nested"));
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"fixture.test\":\"sha256:" + digest + "\"},\"libraries\":{}}");
    Files.createSymbolicLink(
        site.resolve(".ae/components/vendor-link"), site.resolve("vendor/nested"));
    Files.createSymbolicLink(site.resolve(jar), Path.of("vendor-link/../component.jar"));
    Path target = site.resolve("vendor/component.jar");
    var engine = new Engine(site);
    var expected = Optional.of(new WatchedInput(Kind.JAR, jar));

    for (int i = 0; i < 3; i++) {
      assertEquals(expected, engine.editorWatchedPath(site.resolve(jar)));
      assertEquals(expected, engine.editorWatchedPath(target));
      assertEquals(Optional.empty(), engine.editorWatchedPath(site.resolve("vendor/other.jar")));
      assertEquals(
          Optional.empty(), engine.editorWatchedPath(site.resolve(".ae/components/unlocked.jar")));
      if (i == 0) Files.writeString(target, "not an archive");
      if (i == 1) Files.delete(target);
    }
  }

  @Test
  void refusedLockRetainsSiteInputsAndDoesNotAdmitLibraries() throws Exception {
    Files.writeString(site.resolve("ae.lock"), "{");
    var engine = new Engine(site);
    assertEquals(
        Optional.of(new WatchedInput(Kind.DESIGN, "new.ae")),
        engine.editorWatchedPath(site.resolve("new.ae")));
    assertEquals(
        Optional.of(new WatchedInput(Kind.DATA, "data/new.bin")),
        engine.editorWatchedPath(site.resolve("data/new.bin")));
    assertEquals(
        Optional.empty(),
        engine.editorWatchedPath(site.resolve(".ae/libraries/" + "c".repeat(64) + "/new.ae")));
  }
}

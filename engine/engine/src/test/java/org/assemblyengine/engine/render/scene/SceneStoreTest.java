package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.EngineIoException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/// Pins the scene store: a file is written whole under its own name or kept when it is there, no
/// scratch file survives a write that fails or faults, writes side by side never move or remove
/// each other's scratch files and no two share a name, the folders are made, and a symbolic link at
/// any of the three folders is found and never followed.
class SceneStoreTest {
  private static final String DIGEST = "a".repeat(64);

  @TempDir Path site;

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /// The names of the files and folders under `.ae/scene`, written with slashes, not following a
  /// link.
  private List<String> listing() throws IOException {
    Path scene = site.resolve(".ae/scene");
    if (!Files.exists(scene, LinkOption.NOFOLLOW_LINKS)) {
      return List.of();
    }

    try (Stream<Path> walk = Files.walk(scene)) {
      return walk.skip(1)
          .map(path -> scene.relativize(path).toString().replace('\\', '/'))
          .sorted()
          .toList();
    }
  }

  @Test
  void aFileIsWrittenUnderItsDigestInTheFolderOfItsKindAndTheFoldersAreMade() throws Exception {
    var store = new SceneStore(site);

    var tile = store.place(SceneStore.Folder.TILES, DIGEST, bytes("tile"));
    var cells = store.place(SceneStore.Folder.CELLS, DIGEST, bytes("cells"));

    assertEquals(new SceneStore.Placed(".ae/scene/tiles/" + DIGEST + ".json", true), tile);
    assertEquals(new SceneStore.Placed(".ae/scene/cells/" + DIGEST + ".json", true), cells);
    assertArrayEquals(bytes("tile"), Files.readAllBytes(site.resolve(tile.path())));
    assertArrayEquals(bytes("cells"), Files.readAllBytes(site.resolve(cells.path())));
  }

  @Test
  void aFileAtItsNameIsKeptAsItIsAndTheAnswerSaysItWasNotBuilt() throws Exception {
    var store = new SceneStore(site);
    store.place(SceneStore.Folder.CELLS, DIGEST, bytes("first"));

    var again = store.place(SceneStore.Folder.CELLS, DIGEST, bytes("second"));

    assertFalse(again.built());
    assertArrayEquals(bytes("first"), Files.readAllBytes(site.resolve(again.path())));
  }

  @Test
  void noScratchFileIsLeftBehindWhenAWriteEndsOrFails() throws Exception {
    var store = new SceneStore(site);
    store.place(SceneStore.Folder.CELLS, DIGEST, bytes("kept"));
    assertEquals(List.of("cells", "cells/" + DIGEST + ".json"), listing());

    // A folder with a file in it at the name cannot be replaced by the move.
    String other = "b".repeat(64);
    Path blocker = site.resolve(".ae/scene/cells/" + other + ".json");
    Files.createDirectories(blocker);
    Files.write(blocker.resolve("inside"), bytes("x"));

    assertThrows(
        EngineIoException.class,
        () -> store.place(SceneStore.Folder.CELLS, other, bytes("cannot move")));

    assertEquals(
        List.of(
            "cells",
            "cells/" + DIGEST + ".json",
            "cells/" + other + ".json",
            "cells/" + other + ".json/inside"),
        listing());
  }

  @Test
  void aLinkAtAnyOfTheThreeFoldersIsFoundWhereverItLeads() throws Exception {
    Path elsewhere = Files.createDirectories(site.resolve("elsewhere"));
    Path file = Files.write(site.resolve("a-file"), bytes("x"));

    assertFalse(new SceneStore(site).hasLink());

    Files.createDirectories(site.resolve(".ae/scene/tiles"));
    Files.createDirectories(site.resolve(".ae/scene/cells"));
    assertFalse(new SceneStore(site).hasLink());

    for (String folder : List.of(".ae/scene/cells", ".ae/scene/tiles")) {
      for (Path target : List.of(elsewhere, file)) {
        Path link = site.resolve(folder);
        Files.delete(link);
        Files.createSymbolicLink(link, target);

        assertTrue(new SceneStore(site).hasLink(), folder + " to " + target.getFileName());

        Files.delete(link);
        Files.createDirectories(link);
      }
    }

    Files.delete(site.resolve(".ae/scene/tiles"));
    Files.delete(site.resolve(".ae/scene/cells"));
    Files.delete(site.resolve(".ae/scene"));
    Files.createSymbolicLink(site.resolve(".ae/scene"), elsewhere);
    assertTrue(new SceneStore(site).hasLink());
  }

  @Test
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "The test keeps new files out of the folder with Unix permissions.")
  void theScratchFileIsMadeInTheSceneFolderAndNotInTheFolderTheFileIsMovedTo() throws Exception {
    Path scene = site.resolve(".ae/scene");
    Files.createDirectories(scene.resolve("cells"));
    Files.setPosixFilePermissions(scene, PosixFilePermissions.fromString("r-xr-xr-x"));

    try {
      // A user who may write a folder whatever its permissions has nothing to show here.
      assumeFalse(Files.isWritable(scene));

      assertThrows(
          EngineIoException.class,
          () -> new SceneStore(site).place(SceneStore.Folder.CELLS, DIGEST, bytes("cells")));
      assertEquals(List.of("cells"), listing());
    } finally {
      Files.setPosixFilePermissions(scene, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
  }

  @Test
  void aContentThatFailsWithAFaultLeavesNoScratchFile() throws Exception {
    var store = new SceneStore(site);

    assertThrows(
        IllegalStateException.class,
        () ->
            store.place(
                SceneStore.Folder.TILES,
                DIGEST,
                out -> {
                  out.write(bytes("half a tile"));
                  throw new IllegalStateException("a fault of the content");
                }));

    assertEquals(List.of("tiles"), listing());
  }

  @Test
  void writesSideBySideEachPutTheirOwnBytesAtTheirOwnNameAndNoneFails() throws Exception {
    var store = new SceneStore(site);
    int writers = 8;
    int writes = 600;
    var failures = new ConcurrentLinkedQueue<Exception>();
    var start = new CountDownLatch(1);

    // Each writer places files no other writer places, so a file holds its own digest's bytes
    // exactly when no write moved or removed another write's scratch file. The writers start
    // together, and files of a few kilobytes keep each write's scratch file there long enough to
    // overlap another's.
    var threads = new ArrayList<Thread>();
    for (int writer = 0; writer < writers; writer++) {
      int first = writer * writes;
      threads.add(
          Thread.ofPlatform().start(() -> placeEach(store, first, writes, start, failures)));
    }
    start.countDown();
    for (Thread thread : threads) {
      thread.join();
    }

    assertEquals(List.of(), List.copyOf(failures));
    for (int n = 0; n < writers * writes; n++) {
      Path file = site.resolve(".ae/scene/tiles/" + digest(n) + ".json");
      assertEquals(content(n), Files.readString(file, StandardCharsets.UTF_8), digest(n));
    }
    assertEquals(List.of(), listing().stream().filter(name -> !name.startsWith("tiles")).toList());
  }

  // Places the files `first` to `first + count - 1` once the start is given, and keeps each
  // failure.
  private static void placeEach(
      SceneStore store,
      int first,
      int count,
      CountDownLatch start,
      ConcurrentLinkedQueue<Exception> failures) {
    try {
      start.await();
    } catch (InterruptedException e) {
      failures.add(e);
      return;
    }

    for (int n = first; n < first + count; n++) {
      try {
        store.place(SceneStore.Folder.TILES, digest(n), bytes(content(n)));
      } catch (EngineIoException e) {
        failures.add(e);
      }
    }
  }

  @Test
  void twoWritesNeverShareAScratchName() throws Exception {
    var store = new SceneStore(site);
    var names = new ArrayList<String>();

    // Each write records the name of its scratch file while the file is still there.
    for (int n = 0; n < 3; n++) {
      store.place(
          SceneStore.Folder.TILES,
          digest(n),
          out -> {
            names.addAll(listing().stream().filter(name -> !name.startsWith("tiles")).toList());
            out.write(bytes("tile"));
          });
    }

    assertEquals(3, names.size(), names::toString);
    assertEquals(3, Set.copyOf(names).size(), names::toString);
    assertTrue(
        names.stream()
            .allMatch(name ->
                name.matches("scratch-" + ProcessHandle.current().pid() + "-[0-9]+-[0-9]+\\.tmp")));
  }

  @Test
  void recoveryRemovesOnlyValidDeadScratchFiles() throws Exception {
    Path scene = site.resolve(".ae/scene");
    Files.createDirectories(scene.resolve("tiles"));
    Files.createDirectories(scene.resolve("cells"));
    for (String name :
        List.of(
            "scratch-1-0-0.tmp",
            "scratch-2-0-0.tmp",
            "scratch-3-0-0.tmp",
            "scratch-1-9223372036854775807-0.tmp",
            "scratch-1-9223372036854775808-0.tmp",
            "scratch-1--0.tmp",
            "scratch-1-0-0.tmp.extra",
            "notes.tmp",
            "tiles/tile.json",
            "cells/design.json")) {
      Files.writeString(scene.resolve(name), "original");
    }
    Files.createDirectory(scene.resolve("scratch-1-1-0.tmp"));
    Files.createSymbolicLink(scene.resolve("scratch-1-2-0.tmp"), scene.resolve("notes.tmp"));

    new SceneStore(site)
        .recover(pid -> {
          if (pid == 3) {
            throw new SecurityException("unknown");
          }
          return pid == 2;
        });

    assertFalse(Files.exists(scene.resolve("scratch-1-0-0.tmp")));
    assertFalse(Files.exists(scene.resolve("scratch-1-9223372036854775807-0.tmp")));
    for (String name :
        List.of(
            "scratch-2-0-0.tmp",
            "scratch-3-0-0.tmp",
            "scratch-1-9223372036854775808-0.tmp",
            "scratch-1--0.tmp",
            "scratch-1-0-0.tmp.extra",
            "notes.tmp",
            "tiles/tile.json",
            "cells/design.json")) {
      assertEquals("original", Files.readString(scene.resolve(name)), name);
    }
    assertTrue(Files.isDirectory(scene.resolve("scratch-1-1-0.tmp")));
    assertTrue(Files.isSymbolicLink(scene.resolve("scratch-1-2-0.tmp")));
  }

  @Test
  void recoveryLeavesSceneLinksAndMissingDirectoriesAlone() throws Exception {
    var store = new SceneStore(site);
    store.recover(pid -> false);
    Path outside = Files.createDirectory(site.resolve("outside"));
    Path scratch = Files.writeString(outside.resolve("scratch-1-0-0.tmp"), "original");
    Files.createDirectories(site.resolve(".ae"));
    Files.createSymbolicLink(site.resolve(".ae/scene"), outside);

    store.recover(pid -> false);

    assertEquals("original", Files.readString(scratch));
    assertTrue(Files.isSymbolicLink(site.resolve(".ae/scene")));
  }

  @Test
  void recoveryKeepsAnEntryReplacedByALinkBeforeInspection() throws Exception {
    Path scene = Files.createDirectories(site.resolve(".ae/scene"));
    Path scratch = Files.writeString(scene.resolve("scratch-1-0-0.tmp"), "abandoned");
    Path outside = Files.writeString(site.resolve("outside"), "outside");

    new SceneStore(site)
        .recover(pid -> {
          try {
            Files.delete(scratch);
            Files.createSymbolicLink(scratch, outside);
          } catch (IOException failure) {
            throw new AssertionError(failure);
          }
          return false;
        });

    assertTrue(Files.isSymbolicLink(scratch));
    assertEquals("outside", Files.readString(outside));
  }

  @Test
  void recoveryReportsTheScenePathAndOriginalListingFailure() throws Exception {
    Files.createDirectories(site.resolve(".ae"));
    Files.writeString(site.resolve(".ae/scene"), "not a directory");

    EngineIoException failure =
        assertThrows(EngineIoException.class, () -> new SceneStore(site).recover());

    assertEquals(".ae/scene", failure.path());
    assertTrue(failure.getCause() instanceof IOException);
  }

  private static String digest(int n) {
    return String.format(Locale.ROOT, "%064x", n);
  }

  private static String content(int n) {
    return "tile " + n + " " + "x".repeat(4096 + n % 97);
  }

  @Test
  void aLinkAtTheFilesOwnNameIsReplacedAndNothingIsWrittenThroughIt() throws Exception {
    Path outside = Files.write(site.resolve("outside.json"), bytes("outside"));
    Path name = site.resolve(".ae/scene/cells/" + DIGEST + ".json");
    Files.createDirectories(name.getParent());
    Files.createSymbolicLink(name, outside);

    var placed = new SceneStore(site).place(SceneStore.Folder.CELLS, DIGEST, bytes("cells"));

    assertTrue(placed.built());
    assertFalse(Files.isSymbolicLink(name));
    assertArrayEquals(bytes("cells"), Files.readAllBytes(name));
    assertArrayEquals(bytes("outside"), Files.readAllBytes(outside));
  }
}

package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.assemblyengine.engine.command.ScenePruneRequest;
import org.assemblyengine.engine.command.ScenePruned;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what `ae prune scene` does that the fixture cases cannot show: a store that is not there,
/// or is a file, holds nothing, files deeper than `tiles` and `cells` are removed and their folders
/// kept, a digest that names only a folder at a tile's name is unknown while one that names a link
/// whose target is gone keeps it, a link at `tiles` hides what lies behind it, and a file that
/// cannot be removed ends the prune with an I/O failure naming it, after the files before it.
class ScenePrunerTest {
  private static final String A = "a".repeat(64);
  private static final String B = "b".repeat(64);

  @TempDir Path site;

  private Path file(String path) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    return Files.writeString(file, "{}", StandardCharsets.UTF_8);
  }

  private Outcome<ScenePruned> prune(List<String> keep) throws EngineIoException {
    return new ScenePruner(site).prune(new ScenePruneRequest(keep, false));
  }

  private static String cause(Outcome<ScenePruned> outcome) {
    var refused = assertInstanceOf(Outcome.Refused.class, outcome);
    return ((Finding) refused.findings().getFirst()).cause().text();
  }

  @Test
  void aSiteWithNoStoreHasNothingToRemoveAndKnowsNoDigest() throws Exception {
    assertEquals(new Outcome.Done<>(new ScenePruned(false, List.of())), prune(List.of()));
    assertEquals("unknown_keep", cause(prune(List.of(A))));
  }

  @Test
  void aStoreThatIsAFileAndNotAFolderHoldsNothingAndIsLeftAsItIs() throws Exception {
    Path store = file(".ae/scene");

    assertEquals(new Outcome.Done<>(new ScenePruned(false, List.of())), prune(List.of()));
    assertTrue(Files.isRegularFile(store));
  }

  @Test
  void aKeepThatNamesALinkAtATilesNameWhoseTargetIsGoneKeepsTheLink() throws Exception {
    Path link = site.resolve(".ae/scene/tiles/" + A + ".json");
    Files.createDirectories(link.getParent());
    Files.createSymbolicLink(link, site.resolve("gone.json"));
    file(".ae/scene/tiles/" + B + ".json");

    var pruned = prune(List.of(A));

    var removed = List.of(".ae/scene/tiles/" + B + ".json");
    assertEquals(new Outcome.Done<>(new ScenePruned(false, removed)), pruned);
    assertTrue(Files.isSymbolicLink(link));
  }

  @Test
  void filesInFoldersOfTheStoreAreRemovedInPathOrderAndTheFoldersKept() throws Exception {
    file(".ae/scene/tiles/" + A + ".json");
    file(".ae/scene/tiles/deeper/" + B + ".json");
    file(".ae/scene/cells/notes.txt");
    file(".ae/scene/.scratch-7");

    var pruned = prune(List.of(A));

    var expected =
        List.of(
            ".ae/scene/.scratch-7",
            ".ae/scene/cells/notes.txt",
            ".ae/scene/tiles/deeper/" + B + ".json");
    assertEquals(new Outcome.Done<>(new ScenePruned(false, expected)), pruned);
    assertTrue(Files.isDirectory(site.resolve(".ae/scene/tiles/deeper")));
    assertTrue(Files.exists(site.resolve(".ae/scene/tiles/" + A + ".json")));
  }

  @Test
  void aDigestThatNamesOnlyAFolderOrAFileBehindALinkedFolderIsUnknown() throws Exception {
    Files.createDirectories(site.resolve(".ae/scene/tiles/" + A + ".json"));
    file(".ae/elsewhere/" + B + ".json");
    Files.createDirectories(site.resolve(".ae/scene"));
    Files.createSymbolicLink(site.resolve(".ae/scene/cells"), site.resolve(".ae/elsewhere"));

    assertEquals("unknown_keep", cause(prune(List.of(A))));
    assertEquals("unknown_keep", cause(prune(List.of(B))));
    assertTrue(Files.exists(site.resolve(".ae/elsewhere/" + B + ".json")));
  }

  @Test
  void aFileThatCannotBeRemovedEndsThePruneNamingItAfterTheFilesBeforeIt() throws Exception {
    file(".ae/scene/cells/" + A + ".json");
    Path locked = file(".ae/scene/tiles/" + B + ".json");
    file(".ae/scene/tiles/" + "c".repeat(64) + ".json");
    Path folder = locked.getParent();
    boolean unix = folder.getFileSystem().supportedFileAttributeViews().contains("posix");

    try {
      // On Unix a folder that cannot be written keeps its files. Windows keeps a read-only file.
      if (unix) Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"));
      else Files.setAttribute(locked, "dos:readonly", true);

      var failure = assertThrows(EngineIoException.class, () -> prune(List.of()));

      assertEquals(".ae/scene/tiles/" + B + ".json", failure.path());
      assertTrue(Files.notExists(site.resolve(".ae/scene/cells/" + A + ".json")));
      assertTrue(Files.exists(locked));
    } finally {
      if (unix) Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
      else Files.setAttribute(locked, "dos:readonly", false);
    }
  }
}

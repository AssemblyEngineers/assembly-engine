package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.engine.core.EngineIoException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins which files of a site directory the language reads, and that a failure to read carries the
/// path.
class SiteDirectoryTest {
  // Enough that an inspection meets a file on its way out on every run seen without the handling.
  private static final int INSPECTIONS = 2000;

  @TempDir Path site;

  private void file(String path) throws IOException {
    Path target = site.resolve(path);
    Files.createDirectories(target.getParent());
    Files.writeString(target, "x", StandardCharsets.UTF_8);
  }

  @Test
  void listsSiteAeAndDesignFilesInCodePointOrder() throws IOException {
    for (String path :
        List.of(
            "site.ae",
            "b.ae",
            "a/z.ae",
            "data/x.ae",
            "a/data/y.ae",
            ".git/c.ae",
            "a/.old/d.ae",
            "n.txt",
            "._e.ae")) {
      file(path);
    }

    assertEquals(
        List.of("._e.ae", "a/data/y.ae", "a/z.ae", "b.ae", "site.ae"), SiteDirectory.list(site));
  }

  @Test
  void noOtherFolderIsSkippedForANameThatOnlyBeginsLikeData() {
    assertEquals(
        List.of("dat/a.ae", "database/a.ae", "kept/data/a.ae"),
        Language.files(List.of("database/a.ae", "data/a.ae", "kept/data/a.ae", "dat/a.ae")));
  }

  @Test
  void capturesOpenAndNewDesignsInALinkedLibrary() throws IOException {
    Path library = Files.createTempDirectory(site.getParent(), "library-");
    Files.writeString(library.resolve("old.ae"), "disk", StandardCharsets.UTF_8);
    Files.createDirectories(site.resolve(".ae/libraries"));
    Files.createSymbolicLink(site.resolve(".ae/libraries/locked"), library);
    byte[] open = "buffer".getBytes(StandardCharsets.UTF_8);
    String root = ".ae/libraries/locked";

    var captured =
        SiteDirectory.captureWithDisk(
                site,
                List.of(root),
                Map.of(
                    root + "/old.ae",
                    open,
                    root + "/new.ae",
                    "new".getBytes(StandardCharsets.UTF_8)))
            .effective();
    open[0] = 'X';

    assertArrayEquals("buffer".getBytes(StandardCharsets.UTF_8), captured.get(root + "/old.ae"));
    assertArrayEquals("new".getBytes(StandardCharsets.UTF_8), captured.get(root + "/new.ae"));
    assertEquals("disk", Files.readString(library.resolve("old.ae")));
  }

  @Test
  void capturesTheTextOfOpenKitsAsItDoesThatOfDesigns() throws IOException {
    String library = ".ae/libraries/locked";
    file("data/wall.aekit");
    file(library + "/data/deck.aekit");
    file("notes.aekit");
    Files.write(site.resolve("data/broken.aekit"), new byte[] {(byte) 0xff});
    byte[] open = "open".getBytes(StandardCharsets.UTF_8);

    var opened =
        SiteDirectory.captureOpen(
            site,
            List.of(library),
            Map.of(
                "data/wall.aekit",
                open,
                library + "/data/deck.aekit",
                open,
                "data/broken.aekit",
                open,
                "data/new.aekit",
                open,
                "notes.aekit",
                open));
    var data = opened.data().bytes();
    var disk = opened.designs().disk();

    assertArrayEquals(open, data.get("data/wall.aekit"));
    assertArrayEquals(open, data.get(library + "/data/deck.aekit"));
    assertArrayEquals(new byte[] {(byte) 0xff}, data.get("data/broken.aekit"));
    assertArrayEquals("x".getBytes(StandardCharsets.UTF_8), disk.get("data/wall.aekit"));
    // A kit with no file is no data, and a file outside the data directories is no kit.
    assertFalse(data.containsKey("data/new.aekit"));
    assertEquals(Set.of("data/new.aekit"), opened.designs().absent());
    assertFalse(disk.containsKey("notes.aekit"));
    assertTrue(opened.designs().effective().isEmpty());
  }

  @Test
  void retainsDiskBytesAndAbsenceSeparatelyFromEffectiveDesigns() throws IOException {
    Files.writeString(site.resolve("old.ae"), "disk");
    Files.write(site.resolve("invalid.ae"), new byte[] {(byte) 0xff});
    byte[] buffer = "buffer".getBytes(StandardCharsets.UTF_8);
    var captured =
        SiteDirectory.captureWithDisk(
            site, List.of(), Map.of("old.ae", buffer, "new.ae", buffer, "invalid.ae", buffer));

    Files.writeString(site.resolve("old.ae"), "changed");
    buffer[0] = 'X';
    captured.disk().get("old.ae")[0] = 'X';
    captured.effective().get("old.ae")[0] = 'X';

    assertArrayEquals("disk".getBytes(StandardCharsets.UTF_8), captured.disk().get("old.ae"));
    assertTrue(captured.absent().contains("new.ae"));
    assertArrayEquals(
        "buffer".getBytes(StandardCharsets.UTF_8), captured.effective().get("old.ae"));
    assertArrayEquals(new byte[] {(byte) 0xff}, captured.effective().get("invalid.ae"));
    assertArrayEquals(new byte[] {(byte) 0xff}, captured.disk().get("invalid.ae"));
  }

  @Test
  void capturesAllRegularDataFilesWithoutFollowingLinksBelowTheRoots() throws IOException {
    file("data/used.json");
    file("data/.hidden/unused.txt");
    file("data/stores/component/ground.bin");
    file("data/stores_extra/raw.bin");
    Path library = Files.createTempDirectory(site.getParent(), "library-data-");
    Files.createDirectories(library.resolve("data/stores/component"));
    Files.writeString(library.resolve("data/stores/component/ground.bin"), "library");
    Files.createDirectories(site.resolve(".ae/libraries"));
    Files.createSymbolicLink(site.resolve(".ae/libraries/locked"), library);
    Files.createSymbolicLink(site.resolve("data/link"), library.resolve("data"));

    var data = SiteDirectory.captureData(site, List.of(".ae/libraries/locked")).bytes();

    assertEquals(
        List.of(
            ".ae/libraries/locked/data/stores/component/ground.bin",
            "data/.hidden/unused.txt",
            "data/stores_extra/raw.bin",
            "data/used.json"),
        List.copyOf(data.keySet()));
    assertArrayEquals(
        "library".getBytes(StandardCharsets.UTF_8),
        data.get(".ae/libraries/locked/data/stores/component/ground.bin"));
  }

  // The directory of a library stays on disk after the lock stops naming it.
  @Test
  void aFileUnderTheLibrariesDirectoryIsADataFileOnlyOfAListedLibrary() throws IOException {
    String listed = ".ae/libraries/listed";
    String left = ".ae/libraries/left/data/hall.txt";
    file(listed + "/data/hall.txt");
    file(left);
    file("data/hall.txt");

    assertTrue(SiteDirectory.isDataFile(site, List.of(listed), listed + "/data/hall.txt"));
    assertTrue(SiteDirectory.isDataFile(site, List.of(listed), "data/hall.txt"));
    assertTrue(SiteDirectory.isDataFile(site, List.of(".ae/libraries/left"), left));
    assertFalse(SiteDirectory.isDataFile(site, List.of(listed), left));
    assertFalse(SiteDirectory.isDataFile(site, List.of(), left));
    assertFalse(SiteDirectory.isDataFile(site, List.of(), listed + "/data/hall.txt"));
  }

  @Test
  void aPrivateDesignSuffixUnderAnAliasedDataRootIsNotADesign() throws IOException {
    String alias = "Data/Stores/component/private.ae";
    file(alias);
    assertEquals(
        List.of(new SolvedFiles.Entry("Data", false, "data")),
        SiteDirectory.captureData(site, List.of()).solved());
    assertFalse(SiteDirectory.list(site).contains(alias));
    assertTrue(SiteDirectory.editorDocumentPath(site, List.of(), site.resolve(alias)).isEmpty());
    String unsaved = "Data/Stores/component/new.ae";
    assertFalse(
        SiteDirectory.captureWithDisk(site, List.of(), Map.of(unsaved, new byte[0]))
            .effective()
            .containsKey(unsaved));
  }

  @Test
  void storeMisspellingIsNeitherCapturedNorWatchedEvenAfterRemoval() throws IOException {
    String alias = "data/Stores/component/ground.bin";
    file(alias);
    var capture = SiteDirectory.captureData(site, List.of());
    assertFalse(capture.bytes().containsKey(alias));
    assertEquals(
        List.of(new SolvedFiles.Entry("data/Stores", false, "data/stores")), capture.solved());
    assertTrue(SiteDirectory.editorDataPath(site, List.of(), site.resolve(alias)).isEmpty());
    assertFalse(SiteDirectory.isDataFile(site, List.of(), alias));
    assertFalse(SiteDirectory.recordAbsence(site, List.of(), alias));
    Files.delete(site.resolve(alias));
    Files.delete(site.resolve("data/Stores/component"));
    Files.delete(site.resolve("data/Stores"));
    assertTrue(SiteDirectory.editorDataPath(site, List.of(), site.resolve(alias)).isEmpty());
    assertTrue(SiteDirectory.captureData(site, List.of()).solved().isEmpty());
  }

  /// A dangling link does not make a misspelled data root a watched entry.
  @Test
  void misspelledDataRootIsNotWatchedBeforeOrAfterRemoval() throws IOException {
    Path alias = site.resolve("Data");
    Files.createSymbolicLink(alias, Path.of("missing"));

    assertTrue(SiteDirectory.editorDataPath(site, List.of(), alias).isEmpty());
    Files.delete(alias);
    assertTrue(SiteDirectory.editorDataPath(site, List.of(), alias).isEmpty());
  }

  /// A misspelled solved directory is not a watched entry even after deletion.
  @Test
  void misspelledSolvedDirectoryIsNotWatchedBeforeOrAfterRemoval() throws IOException {
    Path alias = Files.createDirectories(site.resolve("data/Solved"));

    assertTrue(SiteDirectory.editorDataPath(site, List.of(), alias).isEmpty());
    Files.delete(alias);
    assertTrue(SiteDirectory.editorDataPath(site, List.of(), alias).isEmpty());
  }

  /// The answer has to be the collision whatever the volume does with letter case, so it cannot
  /// come from asking the volume about the path.
  @Test
  void aNewDesignStandsApartFromWhatAnyFolderListsUnderAnotherSpelling() throws Exception {
    file("Parts/Inner.ae");
    Path held = Files.createDirectories(site.resolve("held"));
    Files.createSymbolicLink(site.resolve("Linked"), held);

    for (String path : List.of("parts/inner.ae", "linked/new.ae")) {
      assertEquals(
          path + " collides with another file when letter case and composition are ignored",
          SiteDirectory.refusedCreation(site, List.of(), List.of(), path));
    }
    for (String path : List.of("parts/other.ae", "linked-too/new.ae")) {
      assertEquals("", SiteDirectory.refusedCreation(site, List.of(), List.of(), path));
    }
  }

  @Test
  void aNewDataFileNeedsANameAMemberCanWriteAndRoomThatNothingHas() throws IOException {
    file("data/Stone.aekit");
    file("data/blocks");
    Files.createDirectories(site.resolve("data/kits"));
    Files.createSymbolicLink(site.resolve("data/linked"), site.resolve("data/kits"));
    var open = List.of("data/drafts/open.aekit");
    var refused =
        List.of(
            "stone.aekit",
            "blocks",
            "blocks/inner",
            "kits",
            "linked/new.aekit",
            "drafts/open.aekit",
            "drafts",
            "Stone.aekit",
            "../out",
            "solved/x",
            "stores/a.b/x",
            "a".repeat(201));

    for (String path : refused) {
      assertFalse(SiteDirectory.refusedDataFile(site, open, path).isEmpty(), path);
    }
    for (String path : List.of("kits/new.aekit", "drafts/other", "a".repeat(200), "solved.txt")) {
      assertEquals("", SiteDirectory.refusedDataFile(site, open, path), path);
    }
    assertTrue(SiteDirectory.holdsDataFile(site, open, "stone.AEKIT"));
    assertTrue(SiteDirectory.holdsDataFile(site, open, "drafts/Open.aekit"));
    assertFalse(SiteDirectory.holdsDataFile(site, open, "kits"));
    assertFalse(SiteDirectory.holdsDataFile(site, open, "kits/new.aekit"));
  }

  @Test
  void aProposedDataFilePathHasAtMost500Bytes() throws IOException {
    String folders = "a".repeat(199) + "/" + "b".repeat(199) + "/";
    assertEquals("", SiteDirectory.refusedDataFile(site, List.of(), folders + "c".repeat(100)));

    // The second of these has 499 characters and 501 bytes. Judging the form of the third before
    // its length would run out of stack.
    for (String path :
        List.of(
            folders + "c".repeat(101), folders + "c".repeat(97) + "éé", "a/".repeat(6_000) + "a")) {
      assertEquals(
          "the path is longer than 500 bytes of UTF-8",
          SiteDirectory.refusedDataFile(site, List.of(), path));
    }
  }

  @Test
  void ordersByCodePointNotByUtf16Unit() {
    // U+FF61 is one UTF-16 unit above the surrogates, U+1F600 is a pair; by code point U+FF61 is
    // first. The paths are not made on disk, because the file system's name encoding follows the
    // locale of the machine that runs the test.
    List<String> paths = List.of("😀.ae", "｡.ae");

    assertEquals(List.of("｡.ae", "😀.ae"), Language.files(paths));
  }

  @Test
  void writesReplaceAFilesBytes() throws IOException {
    file("a.ae");

    SiteDirectory.write(site, "a.ae", new byte[] {'y'});

    assertArrayEquals(new byte[] {'y'}, SiteDirectory.read(site, "a.ae"));
  }

  @Test
  void scratchFilesAndDirectoriesTakeTheNextUnusedName() throws IOException {
    Files.createFile(site.resolve("x0.tmp"));
    Files.createDirectory(site.resolve("x1.tmp"));

    Path directory = SiteDirectory.createScratchDirectory(site, "x");
    Path file = SiteDirectory.createScratchFile(site, "x");

    assertEquals(site.resolve("x2.tmp"), directory);
    assertEquals(site.resolve("x3.tmp"), file);
    assertTrue(Files.isRegularFile(file));
    assertTrue(Files.isDirectory(directory));
  }

  @Test
  void aMissingFileFailsWithItsPath() {
    var failure = assertThrows(EngineIoException.class, () -> SiteDirectory.read(site, "gone.ae"));

    assertEquals("gone.ae", failure.path());
    assertEquals("reading the file failed: NoSuchFileException", failure.getMessage());
  }

  /// An editor saves through a scratch file beside the target, so a site is often inspected while
  /// one comes and goes. Each inspection must answer for the files that stay.
  @Test
  void filesThatComeAndGoDuringAnInspectionDoNotFailIt() throws Exception {
    file("kept.ae");
    file("data/kept.json");
    var stop = new AtomicBoolean();
    try (var editor = Executors.newSingleThreadExecutor()) {
      var saves =
          editor.submit(() -> {
            while (!stop.get()) {
              for (String path : List.of("save.tmp", "gone.ae", "data/save.tmp")) {
                Path scratch = site.resolve(path);
                Files.writeString(scratch, "x", StandardCharsets.UTF_8);
                Files.delete(scratch);
              }
            }
            return null;
          });
      try {
        for (int i = 0; i < INSPECTIONS; i++) {
          assertTrue(SiteDirectory.list(site).contains("kept.ae"));
          assertTrue(
              SiteDirectory.captureWithDisk(site, List.of(), Map.of())
                  .effective()
                  .containsKey("kept.ae"));
          assertTrue(
              SiteDirectory.captureData(site, List.of()).bytes().containsKey("data/kept.json"));
        }
      } finally {
        stop.set(true);
      }
      saves.get();
    }
  }

  @Test
  void aPathFarTooLongForAFileSystemNamesNoFile() throws IOException {
    file("data/a/kept.txt");

    // Long enough that copying the path once for each folder would not end in the time given.
    String folders = "data/" + "a/".repeat(500_000) + "kept.txt";
    String name = "data/" + "a".repeat(100_000) + ".txt";

    assertTimeoutPreemptively(
        Duration.ofSeconds(20),
        () -> {
          assertFalse(SiteDirectory.isDataFile(site, List.of(), folders));
          assertFalse(SiteDirectory.isDataFile(site, List.of(), name));
          assertFalse(SiteDirectory.holdsDataFile(site, Set.of(), folders.substring(5)));
        });
  }

  @Test
  void anOpenDocumentBelowManyFoldersIsResolvedInOnePass() {
    // Long enough that copying the path once for each folder would not end in the time given.
    String folders = "a/".repeat(100_000);
    String design = folders + "new.ae";
    String data = "data/" + folders + "new.csv";
    String kit = "data/" + folders + "new.aekit";
    byte[] text = "x".getBytes(StandardCharsets.UTF_8);

    assertTimeoutPreemptively(
        Duration.ofSeconds(30),
        () -> {
          assertEquals(
              design,
              SiteDirectory.editorDocumentPath(site, List.of(), site.resolve(design))
                  .orElseThrow());
          assertEquals(
              data,
              SiteDirectory.editorDataPath(site, List.of(), site.resolve(data)).orElseThrow());
          assertEquals(
              kit, SiteDirectory.editorKitPath(site, List.of(), site.resolve(kit)).orElseThrow());
          assertEquals(
              Set.of(design),
              SiteDirectory.captureWithDisk(site, List.of(), Map.of(design, text)).absent());
        });
  }

  @Test
  void aLinkIsSeenAfterFoldersThatAreNotThereAreLeftAgain() throws IOException {
    file("kept/a.ae");
    Files.createSymbolicLink(site.resolve("linked"), site.resolve("kept"));

    assertEquals(
        "kept/new.ae",
        SiteDirectory.editorDocumentPath(
                site, List.of(), site.resolve("gone/deeper/../../kept/./new.ae"))
            .orElseThrow());
    assertTrue(
        SiteDirectory.editorDocumentPath(
                site, List.of(), site.resolve("gone/deeper/../../linked/new.ae"))
            .isEmpty());
    assertTrue(
        SiteDirectory.editorDocumentPath(site, List.of(), site.resolve("gone/../../out.ae"))
            .isEmpty());
  }

  /// A kit's path is judged by the walk alone, and the volume follows a link in the middle of it. A
  /// `..` that leaves the walk in the wrong folder would hand the editor a file outside the site.
  @Test
  void aLinkOutOfTheSiteIsSeenBesideAFolderThatIsLeftAgain() throws IOException {
    Path outside = Files.createTempDirectory(site.getParent(), "outside-");
    Files.writeString(outside.resolve("k2.aekit"), "x", StandardCharsets.UTF_8);
    file("data/sub/kept.txt");
    Files.createSymbolicLink(site.resolve("data/link"), outside);

    // The folder left is there in the first, is not in the second, and the third leaves one of
    // each, so the walk has to know how deep it is after leaving the first.
    for (String path :
        List.of(
            "data/sub/../link/k2.aekit",
            "data/gone/../link/k2.aekit",
            "data/sub/../gone/../link/k2.aekit")) {
      assertEquals(
          Optional.empty(), SiteDirectory.editorKitPath(site, List.of(), site.resolve(path)), path);
    }
  }

  @Test
  void twoDotsDoNotLeaveTheDirectoryOfALibrary() throws IOException {
    String library = ".ae/libraries/locked";
    file(library + "/a.ae");
    file("kept.ae");

    assertEquals(
        Optional.empty(),
        SiteDirectory.editorDocumentPath(
            site, List.of(library), site.resolve(library + "/../../../kept.ae")));
  }

  @Test
  void aMissingSiteDirectoryFailsAtTheDirectory() {
    var failure =
        assertThrows(EngineIoException.class, () -> SiteDirectory.list(site.resolve("gone")));

    assertEquals(".", failure.path());
  }
}

package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.List;
import java.util.Set;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Refusal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how a stored file is found by the first digits of its name, in the directory of its kind
/// and nowhere else, without contacting a server.
class OpenStoredFileTest {
  @TempDir Path site;

  @Test
  void mapsEachReaderCauseToTheStoredFileFinding() {
    var found = new StoredFile("abcd.json", new byte[0]);
    for (Cause cause :
        List.of(Cause.NOT_CANONICAL, Cause.MISNAMED, Cause.INVALID_MEMBERS, Cause.INVALID_CHUNKS)) {
      Finding finding =
          StoredFindings.refused(StoredKind.SNAPSHOT, found, "ab", new Refusal(cause, "reason"));

      assertEquals(
          new Finding.Named(
              Code.STORED_FILE, cause, new Place.WholeFile(".ae/snapshots/abcd.json"), "ab"),
          finding);
    }
  }

  private void write(String path, String content) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
  }

  private Outcome<StoredFile> open(StoredKind kind, String prefix) throws IOException {
    return new SnapshotStore(site).open(kind, new DigestPrefix(prefix));
  }

  private StoredFile found(StoredKind kind, String prefix) throws IOException {
    return switch (open(kind, prefix)) {
      case Outcome.Done<StoredFile> done -> done.value();
      case Outcome.Refused<StoredFile> refused ->
          throw new AssertionError("no file was found: " + refused.findings());
    };
  }

  private void assertRefused(StoredKind kind, String prefix, Cause cause) throws IOException {
    var finding = new Finding.Named(Code.STORED_FILE, cause, Place.NONE, prefix);

    assertEquals(new Outcome.Refused<StoredFile>(List.of(finding)), open(kind, prefix));
  }

  @Test
  void aKindWithNoDirectoryHasNoFile() throws IOException {
    assertRefused(StoredKind.SNAPSHOT, "a", Cause.UNKNOWN);
  }

  @Test
  void findsTheOneFileWhoseNameStartsWithThePrefixAndReturnsItsNameAndBytes() throws IOException {
    write(".ae/snapshots/abcd.json", "first");
    write(".ae/snapshots/bcde.json", "second");

    var found = found(StoredKind.SNAPSHOT, "ab");

    assertEquals("abcd.json", found.fileName());
    assertArrayEquals("first".getBytes(StandardCharsets.UTF_8), found.bytes());
    assertEquals("bcde.json", found(StoredKind.SNAPSHOT, "b").fileName());
    assertEquals("abcd.json", found(StoredKind.SNAPSHOT, "abcd").fileName());
  }

  @Test
  void aPrefixIsMatchedFromTheStartOfTheNameNotAnywhereInIt() throws IOException {
    write(".ae/snapshots/abcd.json", "first");

    assertRefused(StoredKind.SNAPSHOT, "bc", Cause.UNKNOWN);
    assertRefused(StoredKind.SNAPSHOT, "cd", Cause.UNKNOWN);
    assertRefused(StoredKind.SNAPSHOT, "abcde", Cause.UNKNOWN);
  }

  @Test
  void twoFilesWithThePrefixAreAmbiguousWhateverTheirOrder() throws IOException {
    write(".ae/snapshots/abcd.json", "first");
    write(".ae/snapshots/abef.json", "second");

    assertRefused(StoredKind.SNAPSHOT, "ab", Cause.AMBIGUOUS);
    assertEquals("abef.json", found(StoredKind.SNAPSHOT, "abe").fileName());
  }

  @Test
  void onlyAFileThatEndsInJsonCountsAndOnlyTheDirectoryOfTheKind() throws IOException {
    write(".ae/snapshots/abcd.tmp", "partial");
    write(".ae/registry/abce.json", "other kind");

    assertRefused(StoredKind.SNAPSHOT, "ab", Cause.UNKNOWN);
    assertEquals("abce.json", found(StoredKind.REGISTRY, "ab").fileName());
  }

  @Test
  void aFileWhereTheDirectoryShouldBeHasNoFile() throws IOException {
    write(".ae/snapshots", "not a directory");

    assertRefused(StoredKind.SNAPSHOT, "a", Cause.UNKNOWN);
  }

  @Test
  void aDirectoryThatCannotBeListedIsAnIoFailureAtTheDirectory() throws IOException {
    write(".ae/snapshots/abcd.json", "first");
    Path directory = site.resolve(".ae/snapshots");
    assumeTrue(Files.getFileAttributeView(directory, PosixFileAttributeView.class) != null);
    var originalPermissions = Files.getPosixFilePermissions(directory);
    try {
      Files.setPosixFilePermissions(directory, Set.of());

      // A user who can list it anyway, such as root, cannot show the failure.
      assumeFalse(Files.isReadable(directory));

      var failure = assertThrows(EngineIoException.class, () -> open(StoredKind.SNAPSHOT, "ab"));

      assertEquals(".ae/snapshots", failure.path());
      assertEquals("listing the directory failed: AccessDeniedException", failure.getMessage());
    } finally {
      Files.setPosixFilePermissions(directory, originalPermissions);
    }
  }

  @Test
  void aFileThatCannotBeReadIsAnIoFailureAtItsPath() throws IOException {
    // A directory with the name of a stored file.
    Files.createDirectories(site.resolve(".ae/snapshots/abcd.json"));

    var failure = assertThrows(EngineIoException.class, () -> open(StoredKind.SNAPSHOT, "ab"));

    assertEquals(".ae/snapshots/abcd.json", failure.path());
  }
}

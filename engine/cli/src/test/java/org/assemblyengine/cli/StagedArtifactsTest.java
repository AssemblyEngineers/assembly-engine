package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that a job takes back what it wrote through the handles it wrote it with, and nothing else.
class StagedArtifactsTest {
  private static final Path JOB = Path.of("job");
  private static final Path STORE = Path.of("store");

  @TempDir Path temp;

  @Test
  void aJobDirectorySwappedForALinkLeadsNoRemovalOutsideIt() throws IOException {
    Path site = temp.toRealPath();
    Path job = Files.createDirectories(site.resolve(".ae/jobs").resolve(JOB));
    Path precious = Files.createDirectories(site.resolve("precious/store"));
    Files.writeString(precious.resolve("layout"), "theirs");
    Files.writeString(precious.resolveSibling("solution"), "theirs");
    Path moved = site.resolve("moved");

    try (var directory = CompanionDirectory.openJob(site, JOB)) {
      var staged = new StagedArtifacts(directory);
      stageStore(directory, staged, job);
      staged.write(directory, Path.of("solution"), bytes());
      Files.move(job, moved);
      Files.createSymbolicLink(job, precious.getParent());

      staged.remove(new IOException("cannot stage"));
    }

    assertEquals(List.of("solution", "store", "store/layout"), below(precious.getParent()));
    assertEquals("theirs", Files.readString(precious.resolve("layout")));
    assertEquals(List.of(), below(moved));
  }

  @Test
  void aStoreDirectorySwappedForALinkIsNotEntered() throws IOException {
    Path site = temp.toRealPath();
    Path job = Files.createDirectories(site.resolve(".ae/jobs").resolve(JOB));
    Path precious = Files.createDirectory(site.resolve("precious"));
    Files.writeString(precious.resolve("layout"), "theirs");
    var failure = new IOException("cannot stage");

    try (var directory = CompanionDirectory.openJob(site, JOB)) {
      var staged = new StagedArtifacts(directory);
      stageStore(directory, staged, job);
      Files.move(job.resolve(STORE), site.resolve("moved"));
      Files.createSymbolicLink(job.resolve(STORE), precious);

      staged.remove(failure);
    }

    assertEquals("theirs", Files.readString(precious.resolve("layout")));
  }

  @Test
  void whatTheJobDidNotWriteStays() throws IOException {
    Path site = temp.toRealPath();
    Path job = Files.createDirectories(site.resolve(".ae/jobs").resolve(JOB));
    Files.writeString(job.resolve("solution"), "theirs");
    var failure = new IOException("cannot stage");

    try (var directory = CompanionDirectory.openJob(site, JOB)) {
      var staged = new StagedArtifacts(directory);
      stageStore(directory, staged, job);
      assertThrows(
          FileAlreadyExistsException.class,
          () -> staged.write(directory, Path.of("solution"), bytes()));
      Files.writeString(job.resolve("store/other"), "theirs");

      staged.remove(failure);
    }

    assertEquals(List.of("solution", "store", "store/other"), below(job));
    assertEquals(1, failure.getSuppressed().length, "the directory that is not empty");
  }

  /// The store directory of a job and one file in it.
  private static void stageStore(StoreDirectory directory, StagedArtifacts staged, Path job)
      throws IOException {
    directory.createChild(job, STORE);
    staged.made(STORE);
    try (var store = directory.child(STORE)) {
      staged.write(store, STORE.resolve("layout"), bytes());
    }
  }

  private static ByteBuffer bytes() {
    return ByteBuffer.wrap(new byte[] {4, 2});
  }

  private static List<String> below(Path directory) throws IOException {
    var names = new ArrayList<String>();
    try (var walk = Files.walk(directory)) {
      for (Path path : walk.filter(path -> !path.equals(directory)).sorted().toList()) {
        names.add(directory.relativize(path).toString());
      }
    }
    return names;
  }
}

package org.assemblyengine.engine.conversion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.conversion.evidence.UndoArchive;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.store.FileDurability;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The original journal is opaque to conversion. Only its owner can safely settle it.
class AcceptExclusionTest {
  @TempDir Path temp;

  /// A minimal original site with no pre-existing store or lock.
  private Path site(String name) throws IOException {
    Path root = Files.createDirectory(temp.resolve(name)).toRealPath();
    Files.writeString(
        root.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(root.resolve("design.ae"), "cells part {}");
    return root;
  }

  private static String confirmation(JsonObject preview) {
    return ((JsonString) preview.members().get("fingerprint")).value();
  }

  /// Include sibling staging, hidden files and empty directories, even for an invalid journal.
  private Map<Path, String> tree() throws IOException {
    var bytes = new TreeMap<Path, String>();
    try (var paths = Files.walk(temp.toRealPath())) {
      for (Path path : paths.toList()) {
        if (Files.isDirectory(path)) {
          bytes.put(path, "directory");
        } else {
          try (var input = LockedInput.open(path)) {
            bytes.put(path, Fingerprint.of(input).text());
          }
        }
      }
    }
    return bytes;
  }

  /// A preview and its confirmation only need to know that the journal exists.
  @Test
  void refusesEveryJournalWithoutCreatingAnything() throws IOException {
    for (String form : List.of("readable", "unknown", "empty", "unreadable")) {
      for (boolean withLock : List.of(false, true)) {
        Path root = site(form + withLock);
        Path pending = Files.createDirectories(root.resolve(AcceptLock.PENDING));
        if (withLock) Files.createFile(root.resolve(AcceptLock.FILE));
        if (!form.equals("empty")) {
          Files.writeString(pending.resolve("design.backup"), "original");
          Files.writeString(pending.resolve("store.backup"), "old store");
          Files.writeString(pending.resolve("manifest"), form.equals("unknown") ? "2" : "1");
        }
        if (form.equals("unreadable")) Files.write(pending.resolve("manifest"), new byte[] {0, -1});
        var before = tree();
        var preview = Conversion.preview(root, "bay");
        assertTrue(preview.toString().contains(AcceptLock.PENDING));
        var result = Conversion.convert(root, "bay", confirmation(preview));
        assertEquals(new JsonString("refused"), result.members().get("status"));
        assertTrue(result.toString().contains(AcceptLock.PENDING));
        assertTrue(result.toString().contains("the client that started the accept"));
        assertTrue(result.toString().contains("convert again"));
        assertEquals(before, tree());
      }
    }
  }

  /// Simulate a writer completing its last journal write before the converter acquires the lock.
  @Test
  void aJournalPublishedAfterPreflightLeavesOnlyTheNewLock() throws IOException {
    Path root = site("race");
    AcceptLock.checkPending(root);
    Files.createDirectories(root.resolve(AcceptLock.PENDING));
    var before = tree();
    var blocked =
        assertThrows(
            WorldView.Invalid.class,
            () -> AcceptLock.acquireAfterPreflight(root, FileDurability.SYSTEM));
    assertEquals(AcceptLock.PENDING, blocked.path());
    before.put(root.resolve(AcceptLock.FILE), Fingerprint.of(new byte[0]).text());
    assertEquals(before, tree());
    assertEquals(1, probe(root));
  }

  /// Neither direction may split the exclusion or lose the original lock bytes.
  @Test
  void sharedExclusionSurvivesConversionAndUndoInBothOrders() throws IOException {
    Path root = site("shared");
    Path file = Files.createDirectories(root.resolve(".ae")).resolve("solver-store-accept.lock");
    Files.writeString(file, "original bytes");
    var original = tree();
    String identity = LockedInput.identity(file);
    var preview = Conversion.preview(root, "bay");
    assertEquals(original, tree());
    try (var accept = LockedInput.lockAccept(file)) {
      assertTrue(accept.lock.isValid());
      assertEquals(
          new JsonString("refused"),
          Conversion.convert(root, "bay", confirmation(preview)).members().get("status"));
      assertEquals(original, tree());
      assertEquals(0, probe(root));
    }
    var converted =
        Conversion.convertWithProgress(
            root, "bay", confirmation(preview), (done, total) -> checkExclusion(root, done, total));
    assertEquals(new JsonString("converted"), converted.result().members().get("status"));
    assertEquals(identity, LockedInput.identity(file));
    assertEquals(1, probe(root));
    var archive = UndoArchive.checked(WorldLayout.open(root)).orElseThrow();
    assertTrue(archive.entries().contains(ArchiveEntry.inspect(root, AcceptLock.FILE)));
    var undo = Conversion.undoPreview(root);
    var before = tree();
    try (var accept = LockedInput.lockAccept(file)) {
      assertTrue(accept.lock.isValid());
      assertEquals(
          new JsonString("refused"),
          Conversion.undo(root, confirmation(undo)).members().get("status"));
      assertEquals(before, tree());
      assertEquals(0, probe(root));
    }
    var restored =
        Conversion.undo(
            root, confirmation(undo), (done, total) -> checkExclusion(root, done, total));
    assertEquals(new JsonString("restored"), restored.result().members().get("status"));
    assertEquals(identity, LockedInput.identity(file));
    assertEquals(original, tree());
    assertEquals(1, probe(root));
  }

  /// Probe a different process so a JVM-only overlapping lock cannot mask a released inode.
  private static int probe(Path root) throws IOException {
    return InterruptionTest.runChild(InterruptionTest.Probe.class, root.resolve(AcceptLock.FILE));
  }

  /// The lock still excludes writers as the operation reports its last completed entry.
  private static void checkExclusion(Path root, int done, int total) {
    if (done != 1 && done != total) return;
    try {
      assertEquals(0, probe(root));
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  /// A writer that opened the old inode before publication must recheck its layout after waking.
  @Test
  void waitingWritersSeeTheNewLayoutInBothDirections() throws IOException, InterruptedException {
    Path root = site("waiting");
    Files.createFile(
        Files.createDirectories(root.resolve(".ae")).resolve("solver-store-accept.lock"));
    var waiting = new AtomicReference<Process>();
    var converted =
        Conversion.convertWithProgress(
            root,
            "bay",
            confirmation(Conversion.preview(root, "bay")),
            (_, _) -> startWaiting(root, waiting));
    assertEquals(new JsonString("converted"), converted.result().members().get("status"));
    assertEquals(0, waiting.getAndSet(null).waitFor());
    // Report a stationary path before the first quarantine move in the reverse direction.
    Files.createFile(Files.createDirectories(root.resolve("bay/.ae/index")).resolve("lock"));
    var restored =
        Conversion.undo(
            root,
            confirmation(Conversion.undoPreview(root)),
            (_, _) -> startWaiting(root, waiting));
    assertEquals(new JsonString("restored"), restored.result().members().get("status"));
    assertEquals(0, waiting.get().waitFor());
  }

  /// Wait for the worker to open the inode before allowing the transaction to continue.
  private static void startWaiting(Path root, AtomicReference<Process> waiting) {
    if (waiting.get() != null) return;
    try {
      var child = InterruptionTest.startChild(WaitingWriter.class, root);
      waiting.set(child);
      assertEquals(1, child.getInputStream().read());
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  /// The client begins with the original form and must observe the opposite after taking the lock.
  public static final class WaitingWriter {
    /// Model Studio's layout recheck without making any writes.
    public static void main(String[] args) throws IOException {
      Path root = Path.of(args[0]);
      Path file = root.resolve(AcceptLock.FILE);
      String identity = LockedInput.identity(file);
      boolean original = Files.isRegularFile(root.resolve("site.ae"));
      try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
        System.out.write(1);
        System.out.flush();
        try (var held = channel.lock()) {
          if (!held.isValid()
              || !identity.equals(LockedInput.identity(file))
              || original == Files.isRegularFile(root.resolve("site.ae"))
              || original != Files.isRegularFile(root.resolve("world.ae"))) {
            throw new IOException("The layout or its lock did not survive the transition.");
          }
        }
      }
    }
  }

  /// Reject a redirected store before creating a lock anywhere outside the original tree.
  @Test
  void refusesALinkedStore() throws IOException {
    Path root = site("linked");
    String confirmation = confirmation(Conversion.preview(root, "bay"));
    Path target = Files.createDirectory(temp.resolve("target"));
    Files.createSymbolicLink(root.resolve(".ae"), target);
    assertEquals(
        new JsonString("refused"),
        Conversion.convert(root, "bay", confirmation).members().get("status"));
    assertFalse(Files.exists(target.resolve("solver-store-accept.lock")));
  }

  /// A hand-copied original journal has no valid recovery destinations in the world.
  @Test
  void copiedJournalBlocksUndoAndRecoveryWithoutReplayingIt() throws IOException {
    Path root = site("world");
    String confirmation = confirmation(Conversion.preview(root, "bay"));
    assertFalse(Files.exists(root.resolve(".ae")));
    assertEquals(
        new JsonString("converted"),
        Conversion.convert(root, "bay", confirmation).members().get("status"));
    assertEquals(0, Files.size(root.resolve(AcceptLock.FILE)));
    var archive = UndoArchive.checked(WorldLayout.open(root)).orElseThrow();
    assertFalse(archive.entries().stream().anyMatch(e -> e.path().equals(AcceptLock.FILE)));
    var undo = Conversion.undoPreview(root);
    Path journal = Files.createDirectory(root.resolve(AcceptLock.PENDING));
    Files.writeString(journal.resolve("manifest"), "1");
    var before = tree();
    assertTrue(Conversion.undoPreview(root).toString().contains(AcceptLock.PENDING));
    assertTrue(Conversion.undo(root, confirmation(undo)).toString().contains(AcceptLock.PENDING));
    assertTrue(Conversion.recover(root).toString().contains(AcceptLock.PENDING));
    assertEquals(before, tree());
    Files.delete(journal.resolve("manifest"));
    Files.delete(journal);
    assertEquals(
        new JsonString("restored"),
        Conversion.undo(root, confirmation(undo)).members().get("status"));
    assertEquals(0, Files.size(root.resolve(AcceptLock.FILE)));
    assertTrue(SiteInventory.original(root, "bay").refusals().isEmpty());
  }
}

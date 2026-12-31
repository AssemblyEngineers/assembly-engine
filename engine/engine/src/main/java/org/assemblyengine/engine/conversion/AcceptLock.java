package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.conversion.evidence.AcceptJournal;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.store.FileDurability;
import org.jspecify.annotations.Nullable;

/// A client's original accept can replace several files under a single exclusion. Its journal
/// contains original paths, so even an unreadable journal must stay outside the archive.
public final class AcceptLock implements AutoCloseable {
  public static final String PENDING = AcceptJournal.PENDING;
  static final String FILE = LockedInput.ACCEPT;
  private final LockedInput held;
  private final List<String> created;

  private AcceptLock(LockedInput held, List<String> created) {
    this.held = held;
    this.created = List.copyOf(created);
  }

  /// A preview must recognize even a dangling link without opening or interpreting the journal.
  public static void checkPending(Path root) throws WorldView.Invalid {
    AcceptJournal.checkPending(root);
  }

  /// An older interrupted operation must never publish legacy journal paths during recovery.
  public static void checkInventory(List<ArchiveEntry> entries) throws WorldView.Invalid {
    AcceptJournal.checkInventory(entries);
  }

  /// Check before creating anything and again under the lock. A waiting client may already have
  /// opened the new inode, so even a refused operation must leave it in place.
  static AcceptLock acquire(Path root, FileDurability disk) throws IOException {
    checkPending(root);
    return acquireAfterPreflight(root, disk);
  }

  /// A lock recorded in the original inventory is evidence. Never recreate it on recovery.
  static AcceptLock recover(Path root, @Nullable ArchiveEntry original) throws IOException {
    checkPending(root);
    if (original == null) return acquireAfterPreflight(root, FileDurability.SYSTEM);
    var held = LockedInput.lockAccept(root.resolve(FILE));
    try {
      var lock = new AcceptLock(held, List.of());
      lock.verify(root);
      checkOriginal(root, original);
      return lock;
    } catch (IOException failure) {
      held.close();
      throw failure;
    }
  }

  /// The active world inventory excludes the stationary lock. Check its original evidence
  /// independently, including a newly created lock outside the confirmed inventory.
  static void checkOriginal(Path root, @Nullable ArchiveEntry original) throws IOException {
    if (original == null && Files.notExists(root.resolve(FILE), LinkOption.NOFOLLOW_LINKS)) return;
    var actual = ArchiveEntry.inspect(root, FILE);
    if (actual.fingerprint().isEmpty()
        || (original != null ? !original.equals(actual) : actual.size() != 0)) {
      throw new IOException("Changed original lock: " + FILE);
    }
  }

  /// A writer can publish its journal between the read-only preflight and acquisition.
  static AcceptLock acquireAfterPreflight(Path root, FileDurability disk) throws IOException {
    var created = new ArrayList<String>();
    Path store = root.resolve(".ae");
    Path file = root.resolve(LockedInput.ACCEPT);
    if (Files.notExists(store, LinkOption.NOFOLLOW_LINKS)) {
      Files.createDirectories(store);
      created.add(".ae");
    }
    if (!Files.isDirectory(store, LinkOption.NOFOLLOW_LINKS)) {
      throw new WorldView.Invalid(".ae", "Unsafe original store.");
    }
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
      try {
        Files.createFile(file);
        created.add(LockedInput.ACCEPT);
      } catch (FileAlreadyExistsException raced) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw raced;
      }
    }
    var held = LockedInput.lockAccept(file);
    try {
      checkPending(root);
      LockedInput.requireIdentity(file);
      for (String path : created) disk.syncParent(root.resolve(path));
      return new AcceptLock(held, created);
    } catch (IOException failure) {
      held.close();
      throw failure;
    }
  }

  /// Recheck the held inode before a transaction or recovery can change the tree.
  void verify(Path root) throws IOException {
    LockedInput.requireIdentity(root.resolve(FILE));
    checkPending(root);
  }

  /// Only entries created by this attempt are outside its confirmed original inventory.
  List<String> created() {
    return created;
  }

  /// Release the descriptor only after the operation and all cleanup have finished.
  @Override
  public void close() throws IOException {
    held.close();
  }
}

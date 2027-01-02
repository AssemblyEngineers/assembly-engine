package org.assemblyengine.engine.world;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SequencedMap;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.jspecify.annotations.Nullable;

/// Session ownership shares descriptor coordination with conversion in the same process.
public final class JobOwnership implements AutoCloseable {
  private final LockedInput held;
  private final Path file;
  private final long number;

  private JobOwnership(LockedInput held, Path file, long number) {
    this.held = held;
    this.file = file;
    this.number = number;
  }

  /// Reserve the first unused ledger in the original store.
  public static JobOwnership reserve(Path root) throws IOException {
    return reserve(root, null);
  }

  /// Reserve the first unused ledger in the selected world.
  public static JobOwnership reserve(WorldLayout world) throws IOException {
    return reserve(world.root(), world);
  }

  /// Check both sides of reservation. Once the ledger is visible, conversion must either acquire it
  /// before work begins or refuse the active session.
  private static JobOwnership reserve(Path root, @Nullable WorldLayout world) throws IOException {
    root = root.toRealPath();
    check(root, world);
    return reserveAfterCheck(root, world);
  }

  /// A fence can appear after the first check. Roll back only directories created by this attempt.
  static JobOwnership reserveAfterCheck(Path root, @Nullable WorldLayout world) throws IOException {
    var created = new LinkedHashMap<Path, String>();
    Path store = world == null ? root.resolve(".ae") : world.store();
    Path jobs = store.resolve("jobs");
    try {
      // A world already has a validated store. The front may write only inside its jobs directory.
      if (world == null) {
        ensureDirectory(store, created);
      } else if (!Files.isDirectory(store, LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("Missing world store or unsafe directory.");
      }
      ensureDirectory(jobs, created);
      var owner = create(jobs);
      try {
        check(root, world);
        return owner;
      } catch (IOException failure) {
        try (owner) {
          owner.remove();
        }
        throw failure;
      }
    } catch (IOException failure) {
      removeEmptyDirectories(created, failure);
      throw failure;
    }
  }

  /// Create one level at a time so existing directories never become cleanup candidates.
  private static void ensureDirectory(Path path, Map<Path, String> created) throws IOException {
    try {
      Files.createDirectory(path);
      created.put(path, LockedInput.identity(path));
    } catch (FileAlreadyExistsException occupied) {
      if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw occupied;
    }
  }

  /// The filesystem checks emptiness at deletion. Preserve any replacement or concurrent work.
  private static void removeEmptyDirectories(
      SequencedMap<Path, String> created, IOException failure) {
    for (var entry : created.reversed().entrySet()) {
      Path path = entry.getKey();
      try {
        if (entry.getValue().equals(LockedInput.identity(path))) Files.delete(path);
      } catch (IOException problem) {
        failure.addSuppressed(problem);
      }
    }
  }

  /// Never take over another session's file, even after its owner has exited.
  private static JobOwnership create(Path jobs) throws IOException {
    for (long number = 1; ; number++) {
      Path file = jobs.resolve("serve-" + number);
      try {
        return new JobOwnership(LockedInput.createLedger(file), file, number);
      } catch (FileAlreadyExistsException occupied) {
        if (number == Long.MAX_VALUE)
          throw new IOException("serve session numbers exhausted", occupied);
      }
    }
  }

  /// A session that waited for publication must still be opening the same layout.
  private static void check(Path root, @Nullable WorldLayout world) throws IOException {
    OpenedWorld.checkFence(root);
    if (world == null) {
      if (!Files.notExists(root.resolve("world.ae"), LinkOption.NOFOLLOW_LINKS)) {
        throw new WorldView.Invalid("world.ae", "Open the converted world again.");
      }
      return;
    }
    var current = world.reopenForSolve(root);
    if (!current.world().equals(world.world()) || !current.assembly().equals(world.assembly())) {
      throw new IOException("The world changed during initialization.");
    }
  }

  /// Append a registration through the channel that owns the session lock.
  public void append(ByteBuffer bytes) throws IOException {
    while (bytes.hasRemaining()) held.channel.write(bytes);
  }

  /// The directory shared by sessions in this store.
  public Path jobs() {
    return java.util.Objects.requireNonNull(file.getParent());
  }

  /// The number reserved for this session.
  public long number() {
    return number;
  }

  /// Remove only the file reserved by this owner while its lock is still held.
  public void remove() throws IOException {
    LockedInput.requireIdentity(file);
    Files.delete(file);
  }

  @Override
  public void close() throws IOException {
    held.close();
  }
}

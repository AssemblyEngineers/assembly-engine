package org.assemblyengine.engine.conversion.evidence;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.engine.layout.WorldView;
import org.jspecify.annotations.Nullable;

/// Share the locked descriptor without bringing conversion and recovery into archive verification.
public final class LockedInput implements AutoCloseable {
  public static final String LOCK = ".ae/index/lock";
  public static final String ACCEPT = ".ae/solver-store-accept.lock";
  public static final Object MONITOR = new Object();
  private static final Map<Path, LockedInput> ACTIVE = new LinkedHashMap<>();
  private static final Map<Path, Integer> PREVIEWS = new LinkedHashMap<>();
  public final FileChannel channel;
  public final FileLock lock;
  private final String identity;
  private final Path file;

  /// Associate a held channel with the inode checked during acquisition.
  public LockedInput(Path file, FileChannel channel, FileLock lock, String identity) {
    this.file = file;
    this.channel = channel;
    this.lock = lock;
    this.identity = identity;
  }

  /// Only numbered session files are ledgers. Job directories have a different namespace.
  public static boolean ledger(String name) {
    return name.matches("serve-[1-9][0-9]*");
  }

  /// The captured name must belong to this operation, not another session in the same JVM.
  public boolean owns(Path path) {
    return file.equals(path);
  }

  /// Reserve a new session without opening an existing owner's file.
  public static LockedInput createLedger(Path file) throws IOException {
    synchronized (MONITOR) {
      // Quarantine can leave the original name vacant while its descriptor is still registered.
      if (active(file)) {
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS))
          throw new FileAlreadyExistsException(file.toString());
        throw busy(file);
      }
      return lockLedger(
          file,
          null,
          FileChannel.open(
              file,
              StandardOpenOption.CREATE_NEW,
              StandardOpenOption.READ,
              StandardOpenOption.WRITE));
    }
  }

  /// Probe only existing files during inspection, before opening any descriptor in this process.
  public static LockedInput lockLedger(Path file) throws IOException {
    synchronized (MONITOR) {
      ArchiveEntry.checkFile(
          file, Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
      return lockExisting(file);
    }
  }

  /// The original accept lock stays in place through the entire conversion.
  public static LockedInput lockAccept(Path file) throws IOException {
    synchronized (MONITOR) {
      ArchiveEntry.checkFile(
          file, Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
      return lockExisting(file);
    }
  }

  /// A recorded restoration may already have linked the destination to its private source.
  public static LockedInput lockLinkedLedger(Path file, Path other) throws IOException {
    synchronized (MONITOR) {
      if (!identity(file).equals(identity(other))
          || !Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS).equals(2)) {
        throw new IOException("Unverifiable ledger links.");
      }
      return lockExisting(file);
    }
  }

  /// Test the inode as well as the name before opening a descriptor that could release a lock.
  private static LockedInput lockExisting(Path file) throws IOException {
    if (active(file)) throw busy(file);
    String key = identity(file);
    if (heldByIdentity(key) != null) throw busy(file);
    return lockLedger(
        file,
        key,
        FileChannel.open(
            file, StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS));
  }

  /// Publish a successfully locked channel before any other reader can open the file.
  static LockedInput lockLedger(Path file, @Nullable String key, FileChannel channel)
      throws IOException {
    try {
      String identity = key == null ? identity(file) : key;
      var lock = channel.tryLock();
      if (lock == null || !identity.equals(identity(file))) throw busy(file);
      var held = new LockedInput(file, channel, lock, identity);
      register(file, held);
      return held;
    } catch (OverlappingFileLockException failure) {
      channel.close();
      throw busy(file);
    } catch (IOException failure) {
      channel.close();
      throw failure;
    }
  }

  /// Name the active writer that must finish before the operation can proceed.
  private static WorldView.Invalid busy(Path file) {
    if (file.endsWith(ACCEPT)) {
      return new WorldView.Invalid(
          ACCEPT, "A client is accepting a solve. Wait for it to finish, then retry.");
    }
    return new WorldView.Invalid(
        ".ae/jobs/" + file.getFileName(), "Close ae serve and any running jobs, then retry.");
  }

  /// Keep the descriptor registered until closing it can no longer affect a new owner.
  @Override
  public void close() throws IOException {
    synchronized (MONITOR) {
      try (channel;
          lock) {
        forget(file, this);
      }
    }
  }

  /// Acquisition and release hold the same monitor as readers until the descriptor is registered or
  /// closed. A second open followed by a close can release every process-scoped lock.
  public static boolean active(Path file) {
    return ACTIVE.containsKey(file) || PREVIEWS.containsKey(file);
  }

  /// Publish the acquired descriptor while holding the monitor.
  public static void register(Path file, LockedInput held) throws IOException {
    if (ACTIVE.putIfAbsent(file, held) != null) throw new IOException("Already locked: " + file);
  }

  /// Remove only this operation's descriptor while holding the monitor.
  public static void forget(Path file, LockedInput held) {
    ACTIVE.remove(file, held);
  }

  /// Check the pathname against the still-locked inode before using the shared descriptor.
  public static String requireIdentity(Path file) throws IOException {
    synchronized (MONITOR) {
      var held = ACTIVE.get(file);
      if (held == null || !held.lock.isValid() || !held.identity.equals(identity(file))) {
        throw new IOException("Changed or unlocked original index lock.");
      }
      return held.identity;
    }
  }

  /// Bind the journal to the original directory and legacy lock inode across restarts.
  public static String identity(Path path) throws IOException {
    var info = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    Object key = info.fileKey();
    // Survey only: a stand-in that survives a rename, since Java names no file identity on Windows.
    if (key == null && java.io.File.separatorChar == '\\') key = info.creationTime();
    if (key == null || info.isSymbolicLink())
      throw new IOException("Unverifiable conversion identity.");
    return key.toString();
  }

  /// The registered pathname may be stale after either quarantine or its reversal.
  private static @Nullable LockedInput heldByIdentity(String key) {
    for (var candidate : ACTIVE.values()) {
      if (candidate.identity.equals(key) && candidate.lock.isValid()) return candidate;
    }
    return null;
  }

  /// Quarantine renames a ledger to a numbered slot. Follow its identity across that rename.
  public static InputStream open(Path file) throws IOException {
    Path absolute = file.toAbsolutePath();
    String name = absolute.getFileName().toString();
    if (!absolute.endsWith(LOCK)
        && !absolute.endsWith(ACCEPT)
        && !ledger(name)
        && !name.matches("(old|file)-[0-9]+"))
      return Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
    Path parent = Objects.requireNonNull(absolute.getParent());
    Path lockPath = parent.toRealPath().resolve(absolute.getFileName());
    synchronized (MONITOR) {
      var held = ACTIVE.get(lockPath);
      if (held == null && !absolute.endsWith(LOCK)) {
        held = heldByIdentity(identity(lockPath));
        if (held != null) return new PositionalInput(held.channel);
      }
      // Even a read-only open and close can drop another process-scoped lock in this JVM.
      if (held == null && absolute.endsWith(ACCEPT) && Files.size(lockPath) == 0)
        return InputStream.nullInputStream();
      if (held == null) return new Preview(lockPath);
      requireIdentity(lockPath);
      return new PositionalInput(held.channel);
    }
  }

  /// Exclude acquisition until the last preview descriptor has closed, without holding the monitor
  /// while hashing an arbitrarily large file.
  private static final class Preview extends FilterInputStream {
    private final Path file;
    private boolean closed;

    private Preview(Path file) throws IOException {
      super(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS));
      this.file = file;
      PREVIEWS.merge(file, 1, Integer::sum);
    }

    /// Close the descriptor before permitting acquisition, even when previews overlap.
    @Override
    public void close() throws IOException {
      synchronized (MONITOR) {
        if (closed) return;
        super.close();
        closed = true;
        int remaining = Objects.requireNonNull(PREVIEWS.get(file)) - 1;
        if (remaining == 0) PREVIEWS.remove(file);
        else PREVIEWS.put(file, remaining);
      }
    }
  }

  /// Each reader has its own position. Only the operation may close the shared channel.
  private static final class PositionalInput extends InputStream {
    private final FileChannel channel;
    private long position;

    private PositionalInput(FileChannel channel) {
      this.channel = channel;
    }

    /// Read one unsigned byte, or report the end of the locked file.
    @Override
    public int read() throws IOException {
      byte[] single = new byte[1];
      return read(single, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(single[0]);
    }

    /// Bound each positional read independently of the file size and caller's buffer.
    @Override
    public int read(byte[] bytes, int offset, int length) throws IOException {
      Objects.checkFromIndexSize(offset, length, bytes.length);
      if (length == 0) return 0;
      var buffer = ByteBuffer.wrap(bytes, offset, Math.min(length, 8192));
      int count = channel.read(buffer, position);
      if (count > 0) position += count;
      return count;
    }
  }
}

package org.assemblyengine.engine.store;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.jspecify.annotations.Nullable;

/// The lock files of the snapshot store, `.prune.lock`, `.fetch.lock` and `.plan.lock` in
/// `.ae/snapshots/`. A prune of the store must not run beside a fetch, which stores a tile before
/// its journal lists it, or beside a plan, which reads a snapshot that no plan names until its own
/// is published. So a fetch and a plan each hold a shared lock on their own file and wait while a
/// prune holds it. The locks are the operating system's, so a process that ends, killed or not,
/// releases them.
///
/// A lock file is part of the store's layout, made with the directory, and is no stored file. It is
/// created in place and only when it is absent, never written under another name and moved over,
/// since a move over a file a prune holds would give the next fetch or plan a lock on a new file
/// outside the prune's. Creating it plainly follows the process umask, as every stored file does.
/// It stays when its lock is released.
///
/// One process opens one channel for each lock file and takes one lock on it, which every shared
/// hold in the process counts on. A second lock through another channel would throw
/// `OverlappingFileLockException`, and on some systems closing any channel of a file releases every
/// lock the process holds on it. So a process never opens a second channel on a lock file it
/// already holds, shared or exclusive: a prune that meets such a file counts it as held, and a plan
/// or a fetch that meets a file this process's prune holds waits for it. A prune meets an
/// `OverlappingFileLockException` only for a lock taken outside this class, or for one lock file
/// under two real paths, such as a hard link; it counts the file as held, and closing the second
/// channel it opened then drops the lock the process holds through the first.
public final class StoreLocks {
  private static final String DIRECTORY = ".ae/snapshots";
  private static final String PRUNE = ".prune.lock";
  private static final String FETCH = ".fetch.lock";
  private static final String PLAN = ".plan.lock";
  private static final List<String> FILES = List.of(PRUNE, FETCH, PLAN);

  // A prune tries these in this order, and the first it cannot take names the command that holds
  // it.
  private static final List<Busy> BUSY =
      List.of(
          new Busy(PRUNE, Cause.PRUNE_RUNNING, "ae prune snapshots"),
          new Busy(FETCH, Cause.FETCH_RUNNING, "ae fetch snapshot"),
          new Busy(PLAN, Cause.PLAN_RUNNING, "ae plan"));

  // The lock files this process holds, by real path, each with its one channel. Every change to
  // the map, and every lock file this process creates or opens, is made while holding the map, so
  // no channel of this process is opened or closed on a file beside another's.
  private static final Map<Path, Shared> SHARED = new LinkedHashMap<>();

  // The lock files this process's prunes hold exclusively, by real path, guarded by the monitor of
  // SHARED, which a plan or fetch waits on until the prune ends.
  private static final Set<Path> EXCLUSIVE = new LinkedHashSet<>();

  private StoreLocks() {}

  /// Tries the locks of `ae prune snapshots`: an exclusive lock on `.prune.lock`, then on
  /// `.fetch.lock`, then on `.plan.lock`, without waiting, making the directory and any of the
  /// three files that is missing. It holds all three until closed. When one cannot be taken it
  /// holds none, and gives the `AE8023` finding of the first it could not take. A file this process
  /// already holds counts as taken by another command, and no second channel is opened on it.
  static Outcome<Prune> prune(Path site) throws EngineIoException {
    synchronized (SHARED) {
      var taken = new ArrayList<Taken>();
      try {
        create(site, FILES);
        Optional<Busy> busy = tryEach(site, taken);
        if (busy.isEmpty()) {
          return new Outcome.Done<>(new Prune(taken));
        }

        end(taken);
        Busy held = busy.orElseThrow();
        Finding finding = StoredFindings.busy(held.cause(), held.command(), DIRECTORY, held.file());
        return new Outcome.Refused<>(List.of(finding));
      } catch (IOException e) {
        try {
          end(taken);
        } catch (IOException ending) {
          e.addSuppressed(ending);
        }
        throw new EngineIoException(DIRECTORY, "taking the locks of a prune", e);
      }
    }
  }

  /// Tries the three locks in order and stops at the first that is held, giving it. Holding the
  /// monitor of `SHARED`.
  private static Optional<Busy> tryEach(Path site, List<Taken> taken) throws IOException {
    for (Busy lock : BUSY) {
      Path file = site.resolve(DIRECTORY).resolve(lock.file()).toRealPath();
      if (!tryExclusively(file, taken)) {
        return Optional.of(lock);
      }
    }
    return Optional.empty();
  }

  /// Takes the lock of `ae plan`: a shared lock on `.plan.lock`, waiting while a prune holds it. It
  /// creates `.plan.lock` alone when the store lacks it, and takes no lock and creates nothing when
  /// the site has no `.ae/snapshots/`, which then holds no snapshot to keep.
  public static Hold plan(Path site) throws EngineIoException {
    if (!Files.isDirectory(site.resolve(DIRECTORY))) {
      return new Hold(null);
    }
    return share(site, PLAN, List.of(PLAN));
  }

  /// Starts the lock of `ae fetch snapshot`, a shared lock on `.fetch.lock`, waiting while a prune
  /// holds it. It is taken now when the site has `.ae/snapshots/`, creating any of the three lock
  /// files the store lacks, and otherwise when [Fetch#beforeStore] makes the store.
  public static Fetch fetch(Path site) throws EngineIoException {
    var fetch = new Fetch(site);
    if (Files.isDirectory(site.resolve(DIRECTORY))) {
      fetch.take();
    }
    return fetch;
  }

  /// A shared lock this process holds on a lock file, or none, released when closed.
  public static final class Hold implements AutoCloseable {
    private @Nullable Shared shared;

    private Hold(@Nullable Shared shared) {
      this.shared = shared;
    }

    /// Ends this hold. The process keeps the lock while another of its holds counts on it.
    @Override
    public void close() throws EngineIoException {
      Shared held = shared;
      shared = null;
      if (held != null) {
        release(held);
      }
    }

    /// Ends this hold once the command it guards has its outcome, and gives that outcome whatever
    /// the release does.
    public <T> T keeping(T outcome) {
      try {
        close();
        return outcome;
      } catch (EngineIoException _) {
        // A channel that fails to close counts as closed all the same, and the operating system
        // drops its lock when the process ends, so a plan or a file already written stands.
        return outcome;
      }
    }
  }

  /// The lock of one fetch, taken once the store exists and held until the fetch ends.
  public static final class Fetch implements AutoCloseable {
    private final Path site;
    private Hold hold = new Hold(null);

    private Fetch(Path site) {
      this.site = site;
    }

    /// Makes `.ae/snapshots/` with its three lock files, if they are not there yet, and takes the
    /// lock if this fetch does not hold it, before the fetch stores its first file.
    public void beforeStore() throws EngineIoException {
      if (hold.shared == null) {
        take();
      }
    }

    private void take() throws EngineIoException {
      hold = share(site, FETCH, FILES);
    }

    /// Ends the fetch's hold on its lock.
    @Override
    public void close() throws EngineIoException {
      hold.close();
    }

    /// Ends the fetch's hold once the fetch has its outcome, as [Hold#keeping] does.
    public <T> T keeping(T outcome) {
      return hold.keeping(outcome);
    }
  }

  /// The three exclusive locks of one prune, held until closed.
  static final class Prune implements AutoCloseable {
    private final List<Taken> taken;

    private Prune(List<Taken> taken) {
      this.taken = taken;
    }

    /// Releases the locks, which lets a plan or a fetch of this process that waits go on.
    @Override
    public void close() throws EngineIoException {
      synchronized (SHARED) {
        try {
          end(taken);
        } catch (IOException e) {
          throw new EngineIoException(DIRECTORY, "releasing the locks of a prune", e);
        }
      }
    }

    /// Releases the locks once the prune has its outcome, and gives that outcome whatever the
    /// release does: a channel that fails to close counts as closed, and the operating system drops
    /// its lock when the process ends, so the files already removed stand.
    <T> T keeping(T outcome) {
      try {
        close();
        return outcome;
      } catch (EngineIoException _) {
        // Nothing is left to undo, and the outcome is what the person needs to see.
        return outcome;
      }
    }
  }

  /// A lock file of a prune, the finding for it when it is held, and the command that holds it.
  private record Busy(String file, Cause cause, String command) {}

  /// An exclusive lock this process has taken: its file and the channel that holds it.
  private record Taken(Path file, FileChannel channel) {}

  /// Takes an exclusive lock on the file without waiting, and notes it in `taken`, or says the file
  /// is held. A hold of this process is seen in the registry and the file is not opened, since a
  /// second channel could drop that hold when it is closed. Another process's hold, or a lock of
  /// this JVM that the registry does not know, ends the try. Holding the monitor of `SHARED`.
  private static boolean tryExclusively(Path file, List<Taken> taken) throws IOException {
    if (SHARED.containsKey(file) || EXCLUSIVE.contains(file)) {
      return false;
    }

    // An exclusive lock needs a channel open for writing.
    var channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE);
    FileLock lock;
    try {
      lock = channel.tryLock(0, Long.MAX_VALUE, false);
    } catch (OverlappingFileLockException _) {
      lock = null;
    } catch (IOException e) {
      channel.close();
      throw e;
    }

    if (lock == null) {
      channel.close();
      return false;
    }
    EXCLUSIVE.add(file);
    taken.add(new Taken(file, channel));
    return true;
  }

  /// Releases the locks in the list, closing each channel even when another fails to close, and
  /// wakes what waits for them. Holding the monitor of `SHARED`.
  private static void end(List<Taken> taken) throws IOException {
    IOException failure = null;
    for (Taken lock : taken) {
      EXCLUSIVE.remove(lock.file());
      try {
        lock.channel().close();
      } catch (IOException e) {
        if (failure == null) {
          failure = e;
        } else {
          failure.addSuppressed(e);
        }
      }
    }
    taken.clear();
    SHARED.notifyAll();

    if (failure != null) {
      throw failure;
    }
  }

  /// One lock file of this process: its channel, its lock once taken, and the holds that count on
  /// it.
  private static final class Shared {
    private final Path file;
    private final String path;
    private final FileChannel channel;
    private @Nullable FileLock lock;
    private int holds;

    private Shared(Path file, String path, FileChannel channel) {
      this.file = file;
      this.path = path;
      this.channel = channel;
    }

    /// Takes the shared lock if no hold has yet, waiting while another process holds the file
    /// exclusively. Holds of one file take turns here, so only the first waits and takes it.
    private synchronized void take() throws IOException {
      if (lock == null) {
        lock = channel.lock(0, Long.MAX_VALUE, true);
      }
    }
  }

  /// Creates the store and the `created` lock files it lacks, and holds the lock file `name`.
  private static Hold share(Path site, String name, List<String> created) throws EngineIoException {
    String path = DIRECTORY + "/" + name;
    Shared shared;
    synchronized (SHARED) {
      try {
        create(site, created);
        Path file = site.resolve(path).toRealPath();
        awaitPrune(file);
        shared = SHARED.get(file);
        if (shared == null) {
          shared = open(file, path);
          SHARED.put(file, shared);
        }
        shared.holds++;
      } catch (IOException e) {
        throw new EngineIoException(path, "opening the lock file", e);
      }
    }

    try {
      shared.take();
    } catch (IOException e) {
      release(shared);
      throw new EngineIoException(path, "taking the lock", e);
    }
    return new Hold(shared);
  }

  /// Waits while a prune of this process holds the file. A second channel on it would meet the
  /// prune's lock as an `OverlappingFileLockException` and not as a wait. Holding the monitor of
  /// `SHARED`, which the wait lets go.
  private static void awaitPrune(Path file) throws InterruptedIOException {
    while (EXCLUSIVE.contains(file)) {
      try {
        SHARED.wait();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException("interrupted while a prune holds the lock");
      }
    }
  }

  /// Creates `.ae/snapshots/` and each of the named lock files that is absent, each in place.
  private static void create(Path site, List<String> names) throws IOException {
    Path directory = Files.createDirectories(site.resolve(DIRECTORY));
    for (String name : names) {
      Path file = directory.resolve(name);
      try {
        Files.createFile(file);
      } catch (FileAlreadyExistsException present) {
        // A lock file that is there is kept as it is, so a lock another process holds on it stays
        // on the file every later fetch and plan opens. Anything else at its name cannot be locked.
        if (!Files.isRegularFile(file)) {
          throw present;
        }
      }
    }
  }

  /// Opens the one channel of this process on a lock file. A shared lock needs a channel open for
  /// reading alone, so a lock file the process may read but not write, as in a store a group shares
  /// under a umask of 022, still takes it.
  private static Shared open(Path file, String path) throws IOException {
    var channel = FileChannel.open(file, StandardOpenOption.READ);
    return new Shared(file, path, channel);
  }

  /// Ends one hold, and closes the channel, which releases the lock, when it was the last.
  private static void release(Shared shared) throws EngineIoException {
    synchronized (SHARED) {
      shared.holds--;
      if (shared.holds > 0) {
        return;
      }

      SHARED.remove(shared.file);
      try {
        shared.channel.close();
      } catch (IOException e) {
        throw new EngineIoException(shared.path, "releasing the lock", e);
      }
    }
  }
}

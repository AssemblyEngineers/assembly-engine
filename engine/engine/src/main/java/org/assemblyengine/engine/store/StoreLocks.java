package org.assemblyengine.engine.store;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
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
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.jspecify.annotations.Nullable;

/// The locks of the snapshot store and plan publication. The snapshot locks are `.prune.lock`,
/// `.fetch.lock` and `.plan.lock` in `.ae/snapshots/`. A prune of the store must not run beside a
/// fetch, which stores a tile before its journal lists it, or beside a plan, which reads a snapshot
/// that no plan names until its own is published. So a fetch and a plan each hold a shared lock on
/// their own file and wait while a prune holds it. The locks are the operating system's, so a
/// process that ends, killed or not, releases them.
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
  private static final String PRUNE = ".prune.lock";
  private static final String FETCH = ".fetch.lock";
  private static final String PLAN = ".plan.lock";
  private static final String PUBLICATION = ".ae/.publish.lock";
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

  // Files reserved for one local holder, including a publication read with a shared OS lock.
  // Guarded by the monitor of SHARED, including while a holder waits on another process.
  private static final Set<Path> RESERVED = new LinkedHashSet<>();

  private StoreLocks() {}

  /// Tries the locks of `ae prune snapshots`: an exclusive lock on `.prune.lock`, then on
  /// `.fetch.lock`, then on `.plan.lock`, without waiting, making the directory and any of the
  /// three files that is missing. It holds all three until closed. When one cannot be taken it
  /// holds none, and gives the `AE8023` finding of the first it could not take. A file this process
  /// already holds counts as taken by another command, and no second channel is opened on it.
  static Outcome<Prune> prune(Path site) throws EngineIoException {
    return prune(site, StorePaths.SITE);
  }

  /// Locks the same snapshot directory a fetch or plan uses.
  public static Outcome<Prune> prune(Path site, StorePaths paths) throws EngineIoException {
    String directory = paths.snapshots();
    synchronized (SHARED) {
      var taken = new ArrayList<Taken>();
      try {
        create(site.resolve(directory), FILES);
        Optional<Busy> busy = tryEach(site.resolve(directory), taken);
        if (busy.isEmpty()) {
          return new Outcome.Done<>(new Prune(directory, taken));
        }

        end(taken);
        Busy held = busy.orElseThrow();
        Finding finding = StoredFindings.busy(held.cause(), held.command(), directory, held.file());
        return new Outcome.Refused<>(List.of(finding));
      } catch (IOException e) {
        try {
          end(taken);
        } catch (IOException ending) {
          e.addSuppressed(ending);
        }
        throw new EngineIoException(directory, "taking the locks of a prune", e);
      }
    }
  }

  /// Tries the three locks in order and stops at the first that is held, giving it. Holding the
  /// monitor of `SHARED`.
  private static Optional<Busy> tryEach(Path directory, List<Taken> taken) throws IOException {
    for (Busy lock : BUSY) {
      Path file = directory.resolve(lock.file()).toRealPath();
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
    return plan(site, StorePaths.SITE);
  }

  /// Protects the world's snapshots through plan publication.
  public static Hold plan(WorldView layout) throws EngineIoException {
    OpenedWorld.requireWritable(layout);
    return plan(layout.root(), StorePaths.world(layout));
  }

  /// A preview pins an existing snapshot lock without creating a store or any lock files.
  public static Hold previewPlan(WorldView layout) throws EngineIoException {
    String directory = StorePaths.world(layout).snapshots();
    if (Files.notExists(
        layout.root().resolve(directory).resolve(PLAN), LinkOption.NOFOLLOW_LINKS)) {
      return new Hold(null);
    }
    return share(layout.root(), directory, PLAN, List.of());
  }

  /// Pin the snapshot during a shared comparison without granting publication authority.
  public static Hold sharedPlan(OpenedWorld layout) throws EngineIoException {
    if (!layout.features().contains(WorldFormat.SHARED_CLAIMS)) {
      throw new IllegalArgumentException("Expected shared_claims.");
    }
    return plan(layout.root(), StorePaths.world(layout));
  }

  /// An absent store needs no lock until a snapshot exists.
  private static Hold plan(Path site, StorePaths paths) throws EngineIoException {
    if (!Files.isDirectory(site.resolve(paths.snapshots()))) {
      return new Hold(null);
    }
    return share(site, paths.snapshots(), PLAN, List.of(PLAN));
  }

  /// Takes the site's exclusive publication lock after compilation, while the snapshot lock is
  /// still held. Publication never takes the index lock, which Apply may already hold when it reads
  /// protections under the publication lock.
  public static Publication publish(Path site) throws EngineIoException {
    return publication(site, PUBLICATION, PublicationAccess.WRITE);
  }

  /// Serializes publication of world protections and plans.
  public static Publication publish(WorldView layout) throws EngineIoException {
    OpenedWorld.requireWritable(layout);
    var held = publication(layout.root(), publicationPath(layout), PublicationAccess.WRITE);
    try {
      OpenedWorld.requireWritable(layout);
      return held;
    } catch (EngineIoException failure) {
      held.close();
      throw failure;
    }
  }

  /// Serialize a shared plan and its sibling proof, without authorizing other world writes.
  public static Publication sharedPublication(OpenedWorld layout) throws EngineIoException {
    return sharedPublication(layout, PublicationAccess.WRITE);
  }

  /// A durable decision requires the publisher's original lock file. Do not create a new lock inode
  /// beside an interrupted operation whose lock has disappeared.
  public static Publication recoverSharedPublication(OpenedWorld layout) throws EngineIoException {
    return sharedPublication(layout, PublicationAccess.RECOVER);
  }

  /// Recovery takes the existing lock before any layout can be issued.
  public static Publication recoverActivation(Path root) throws EngineIoException {
    WorldView.checkPublication(root, root.resolve(".ae-world"));
    return publication(root, ".ae-world/.publish.lock", PublicationAccess.RECOVER);
  }

  /// A waiting publisher or recovery must still have authority when the lock becomes available.
  private static Publication sharedPublication(OpenedWorld layout, PublicationAccess access)
      throws EngineIoException {
    OpenedWorld.requireSharedPublication(layout);
    var held = publication(layout.root(), publicationPath(layout), access);
    try {
      OpenedWorld.requireSharedPublication(layout);
      return held;
    } catch (EngineIoException failure) {
      held.close();
      throw failure;
    }
  }

  /// Takes a shared publication lock on an existing lock file. The file is opened for reading so a
  /// dry run can use it without write permission.
  public static Publication readPublication(Path site) throws EngineIoException {
    return publication(site, PUBLICATION, PublicationAccess.READ);
  }

  /// Reads the committed protections while a world publisher may be active.
  public static Publication readPublication(WorldView layout) throws EngineIoException {
    return publication(layout.root(), publicationPath(layout), PublicationAccess.READ);
  }

  /// A missing lock allows a legacy protections file to be read without creating any files. The
  /// reader must check again after reading, since the first publisher could have created it.
  public static boolean publicationLockAbsent(Path site) {
    return Files.notExists(site.resolve(PUBLICATION));
  }

  /// The first publication creates the lock before making any provisional protections visible.
  public static boolean publicationLockAbsent(WorldView layout) {
    return Files.notExists(layout.root().resolve(publicationPath(layout)));
  }

  private static String publicationPath(WorldView layout) {
    return layout.store().getFileName() + "/.publish.lock";
  }

  /// A reader takes a shared OS lock, while a publisher takes an exclusive one.
  private enum PublicationAccess {
    READ,
    WRITE,
    RECOVER
  }

  /// Reserves the file before opening the channel and hands the reservation to the returned hold.
  private static Publication publication(Path site, String path, PublicationAccess access)
      throws EngineIoException {
    try {
      WorldView.checkManagedParent(site, site.resolve(path));
      Path file = reservePublication(site.resolve(path), access);
      boolean acquired = false;
      try {
        var hold = new Publication(path, new Taken(file, lockPublication(file, access)));
        acquired = true;
        return hold;
      } finally {
        if (!acquired) {
          releaseReservation(file);
        }
      }
    } catch (IOException e) {
      throw new EngineIoException(path, "taking the plan publication lock", e);
    }
  }

  /// Waits for a local holder and marks the file reserved before releasing the monitor.
  private static Path reservePublication(Path path, PublicationAccess access) throws IOException {
    synchronized (SHARED) {
      if (access == PublicationAccess.WRITE) {
        Files.createDirectories(path.getParent());
        createLockFile(path);
      }
      if (access == PublicationAccess.RECOVER
          && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("Missing or invalid publication lock.");
      }
      Path file = path.toRealPath();
      while (RESERVED.contains(file) || SHARED.containsKey(file)) {
        try {
          SHARED.wait();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          var interrupted =
              new InterruptedIOException("interrupted while waiting for plan publication");
          interrupted.initCause(e);
          throw interrupted;
        }
      }
      RESERVED.add(file);
      return file;
    }
  }

  /// Waits for other processes outside the registry monitor so unrelated sites can take locks.
  private static FileChannel lockPublication(Path file, PublicationAccess access)
      throws IOException {
    boolean shared = access == PublicationAccess.READ;
    var channel =
        FileChannel.open(file, shared ? StandardOpenOption.READ : StandardOpenOption.WRITE);
    try {
      channel.lock(0, Long.MAX_VALUE, shared);
      return channel;
    } catch (IOException | OverlappingFileLockException e) {
      try {
        channel.close();
      } catch (IOException closing) {
        e.addSuppressed(closing);
      }
      throw e;
    }
  }

  /// Lets a local waiter open a channel only after the earlier channel has closed.
  private static void releaseReservation(Path file) {
    synchronized (SHARED) {
      RESERVED.remove(file);
      SHARED.notifyAll();
    }
  }

  /// The publication lock of one operation. A same-process reader or writer waits without opening a
  /// second channel on the lock file.
  public static final class Publication implements AutoCloseable {
    private final Taken taken;
    private final String path;

    private Publication(String path, Taken taken) {
      this.path = path;
      this.taken = taken;
    }

    @Override
    public synchronized void close() throws EngineIoException {
      // In particular, a second close must not release a different holder's reservation.
      if (!taken.channel().isOpen()) {
        return;
      }
      try {
        taken.channel().close();
      } catch (IOException e) {
        throw new EngineIoException(path, "releasing the plan publication lock", e);
      } finally {
        releaseReservation(taken.file());
      }
    }

    /// Gives the committed outcome even if releasing its lock fails.
    public <T> T keeping(T outcome) {
      try {
        close();
      } catch (EngineIoException _) {
        // The channel counts as closed and the installed files stand.
        return outcome;
      }
      return outcome;
    }
  }

  /// Starts the lock of `ae fetch snapshot`, a shared lock on `.fetch.lock`, waiting while a prune
  /// holds it. It is taken now when the site has `.ae/snapshots/`, creating any of the three lock
  /// files the store lacks, and otherwise when [Fetch#beforeStore] makes the store.
  public static Fetch fetch(Path site) throws EngineIoException {
    return fetch(site, StorePaths.SITE);
  }

  /// Delays lock creation until the first write when the store is absent.
  static Fetch fetch(Path site, StorePaths paths) throws EngineIoException {
    var fetch = new Fetch(site, paths.snapshots());
    if (Files.isDirectory(site.resolve(paths.snapshots()))) {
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
    private final String directory;
    private Hold hold = new Hold(null);

    private Fetch(Path site, String directory) {
      this.site = site;
      this.directory = directory;
    }

    /// Makes `.ae/snapshots/` with its three lock files, if they are not there yet, and takes the
    /// lock if this fetch does not hold it, before the fetch stores its first file.
    public void beforeStore() throws EngineIoException {
      if (hold.shared == null) {
        take();
      }
    }

    private void take() throws EngineIoException {
      hold = share(site, directory, FETCH, FILES);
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
  public static final class Prune implements AutoCloseable {
    private final String directory;
    private final List<Taken> taken;

    private Prune(String directory, List<Taken> taken) {
      this.directory = directory;
      this.taken = taken;
    }

    /// Releases the locks, which lets a plan or a fetch of this process that waits go on.
    @Override
    public void close() throws EngineIoException {
      synchronized (SHARED) {
        try {
          end(taken);
        } catch (IOException e) {
          throw new EngineIoException(directory, "releasing the locks of a prune", e);
        }
      }
    }

    /// Releases the locks once the prune has its outcome, and gives that outcome whatever the
    /// release does: a channel that fails to close counts as closed, and the operating system drops
    /// its lock when the process ends, so the files already removed stand.
    public <T> T keeping(T outcome) {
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
    if (SHARED.containsKey(file) || RESERVED.contains(file)) {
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
    RESERVED.add(file);
    taken.add(new Taken(file, channel));
    return true;
  }

  /// Releases the locks in the list, closing each channel even when another fails to close, and
  /// wakes what waits for them. Holding the monitor of `SHARED`.
  private static void end(List<Taken> taken) throws IOException {
    IOException failure = null;
    for (Taken lock : taken) {
      RESERVED.remove(lock.file());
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
  private static Hold share(Path site, String directory, String name, List<String> created)
      throws EngineIoException {
    String path = directory + "/" + name;
    Shared shared;
    synchronized (SHARED) {
      try {
        WorldView.checkManagedParent(site, site.resolve(directory));
        WorldView.checkManagedParent(site, site.resolve(path));
        if (!created.isEmpty()) create(site.resolve(directory), created);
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
    while (RESERVED.contains(file)) {
      try {
        SHARED.wait();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException("interrupted while a prune holds the lock");
      }
    }
  }

  /// Creates `.ae/snapshots/` and each of the named lock files that is absent, each in place.
  private static void create(Path directory, List<String> names) throws IOException {
    Files.createDirectories(directory);
    for (String name : names) {
      createLockFile(directory.resolve(name));
    }
  }

  /// Keeps an existing lock file in place so all holders and waiters use the same inode.
  private static void createLockFile(Path file) throws IOException {
    try {
      Files.createFile(file);
    } catch (FileAlreadyExistsException present) {
      // Replacing a lock file would let a later command lock a different file at the same name.
      if (!Files.isRegularFile(file)) {
        throw present;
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
      } finally {
        SHARED.notifyAll();
      }
    }
  }
}

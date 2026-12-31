package org.assemblyengine.engine.index;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.FileDurability;
import org.jspecify.annotations.Nullable;

/// The index lock and the commit point: a change is staged under `.ae/index/`, made by
/// `pending.json` reaching its place, and then put in `index/`, recorded in its receipt and
/// cleared. A stop at any point leaves either the index as it was or a pending change that the next
/// holder of the lock completes. It also makes the change of an acceptance of drift, which names no
/// receipt.
public final class IndexFiles {
  private static final String DIRECTORY = ".ae/index";
  private static final String LOCK = DIRECTORY + "/lock";
  private static final Set<Path> RESERVED = new LinkedHashSet<>();
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final Pattern RECEIPT = Pattern.compile("r-[0-9]{12}");

  private final FileDurability durability;
  private final @Nullable WorldView layout;
  private final String directory;
  private final String index;
  private final String stagedPath;
  private final String pendingPath;

  /// Keep the journal and its destinations in the namespace selected by the lock.
  private IndexFiles(FileDurability durability, @Nullable WorldView layout) {
    this.durability = durability;
    this.layout = layout;
    directory = layout == null ? DIRECTORY : IndexReader.directory(layout);
    index = layout == null ? IndexReader.INDEX : directory;
    stagedPath = directory + "/staged";
    pendingPath = layout == null ? IndexReader.PENDING : IndexReader.pending(layout);
  }

  /// The site's index lock, held until it is closed. Holding one is what the methods that change
  /// the index ask for.
  public static final class Lock implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;
    private final IndexFiles files;
    private final String path;
    private final Path reservation;

    /// The channel and its one exclusive lock share a lifetime.
    private Lock(
        FileChannel channel, FileLock lock, IndexFiles files, String path, Path reservation) {
      this.channel = channel;
      this.lock = lock;
      this.path = path;
      this.files = files;
      this.reservation = reservation;
    }

    /// Releases the lock. The lock file stays, since removing it would let two writers lock two
    /// files of one name.
    @Override
    public synchronized void close() throws EngineIoException {
      if (!channel.isOpen()) return;
      try (channel) {
        lock.release();
      } catch (IOException e) {
        throw new EngineIoException(path, "releasing the index lock", e);
      } finally {
        release(reservation);
      }
    }
  }

  /// Takes the exclusive lock on `.ae/index/lock`, waiting while another process holds it. One
  /// process holds it at most once at a time: a second take while the first is held fails with
  /// `OverlappingFileLockException`, a fault of the caller.
  public static Lock lock(Path site) throws EngineIoException {
    return lock(site, FileDurability.SYSTEM);
  }

  /// Takes the index lock with the persistence boundary used by its writer.
  static Lock lock(Path site, FileDurability durability) throws EngineIoException {
    return lock(site, LOCK, new IndexFiles(durability, null));
  }

  /// Serializes publication, reconciliation and ownership changes for the entire world.
  public static Lock lock(WorldView layout) throws EngineIoException {
    return lock(layout, FileDurability.SYSTEM);
  }

  /// The same journal is used when exercising interruption at a durability boundary.
  static Lock lock(WorldView layout, FileDurability durability) throws EngineIoException {
    OpenedWorld.requireWritable(layout);
    return worldLock(layout, durability, Access.WRITE);
  }

  /// The two paths share exclusivity but only a writer can acquire a journal handle.
  private enum Access {
    WRITE,
    PLAN
  }

  /// A shared plan needs the same exclusive lock as apply. Its handle cannot authorize recovery or
  /// index changes, even when the caller holds an opened assembly.
  public static final class PlanningLock implements AutoCloseable {
    private final Lock held;

    private PlanningLock(Lock held) {
      this.held = held;
    }

    @Override
    public void close() throws EngineIoException {
      held.close();
    }
  }

  /// Only the checked shared declaration can inspect claims under the world lock. The planner
  /// reopens the full world and checks pending work while holding it.
  public static PlanningLock planningLock(OpenedWorld layout) throws EngineIoException {
    if (!layout.features().contains(WorldFormat.SHARED_CLAIMS)) {
      throw new IllegalArgumentException("Expected shared_claims.");
    }
    String directory = IndexReader.directory(layout);
    WorldView.checkPublication(layout.root(), layout.root().resolve(directory));
    return new PlanningLock(worldLock(layout, FileDurability.SYSTEM, Access.PLAN));
  }

  /// Share the same lock path and overlap handling between planning and ownership changes.
  private static Lock worldLock(WorldView layout, FileDurability durability, Access access)
      throws EngineIoException {
    String directory = IndexReader.directory(layout);
    if (Files.isSymbolicLink(layout.root().resolve(directory))) {
      throw new EngineIoException(
          directory, "taking the world lock", new IOException("Linked ownership directory"));
    }
    String path = directory + "/lock";
    try {
      return lock(layout.root(), path, new IndexFiles(durability, layout), access);
    } catch (OverlappingFileLockException e) {
      throw new EngineIoException(
          path,
          "taking the world lock",
          new IOException("Another operation holds the world lock", e));
    }
  }

  /// The lock file is created in place and keeps its inode between operations.
  private static Lock lock(Path site, String path, IndexFiles files) throws EngineIoException {
    return lock(site, path, files, Access.WRITE);
  }

  /// Writers recheck their authority after waiting. A planning handle instead reopens all headers.
  private static Lock lock(Path site, String path, IndexFiles files, Access access)
      throws EngineIoException {
    Path file = site.resolve(path);
    try {
      Files.createDirectories(file.getParent());
      var reservation = reserve(file);
      @Nullable Lock acquired = null;
      try {
        acquired = acquire(file, path, files, access, reservation);
        return acquired;
      } finally {
        if (acquired == null) release(reservation);
      }
    } catch (IOException e) {
      throw new EngineIoException(path, "taking the index lock", e);
    }
  }

  /// Closing any channel on a locked file can release the process's lock. Reject overlapping
  /// attempts before opening another channel, including waits and aliases of the same file.
  private static Path reserve(Path file) throws IOException {
    Path key = Objects.requireNonNull(file.getParent()).toRealPath().resolve(file.getFileName());
    synchronized (RESERVED) {
      if (RESERVED.contains(key)) throw new OverlappingFileLockException();
      try {
        Files.createFile(key);
      } catch (FileAlreadyExistsException present) {
        for (var held : RESERVED) {
          if (Files.exists(held) && Files.isSameFile(held, key))
            throw new OverlappingFileLockException();
        }
      }
      RESERVED.add(key);
      return key;
    }
  }

  /// The reservation outlives the channel, including failure during acquisition.
  private static void release(Path reservation) {
    synchronized (RESERVED) {
      RESERVED.remove(reservation);
    }
  }

  /// Keep the channel open only when both exclusivity and the writer's declaration hold.
  private static Lock acquire(
      Path file, String path, IndexFiles files, Access access, Path reservation)
      throws IOException {
    FileChannel channel =
        FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    @Nullable Lock acquired = null;
    try {
      var held = channel.lock();
      if (access == Access.WRITE && files.layout != null) OpenedWorld.requireWritable(files.layout);
      acquired = new Lock(channel, held, files, path, reservation);
      return acquired;
    } finally {
      if (acquired == null) channel.close();
    }
  }

  /// What a change does to one path of the index.
  private sealed interface Entry permits Entry.Put, Entry.Remove {
    /// The change writes the staged file of this fingerprint at the path.
    record Put(String fingerprint) implements Entry {}

    /// The change removes the path.
    record Remove() implements Entry {}
  }

  /// A change named in `pending.json`, with the receipt it is for, which an acceptance of drift
  /// does not have.
  private record Pending(String after, Map<String, Entry> files, Optional<String> receipt) {}

  /// The receipt and additional files that accompany an index change.
  private record ChangeFiles(Optional<String> receipt, Map<String, byte[]> others) {}

  /// Completes the change that `pending.json` gives, if there is one, and returns the receipts with
  /// the one it names given its `index`.
  public static List<StoredReceipt> completePending(
      Lock held, Path site, ReceiptStore store, List<StoredReceipt> receipts)
      throws EngineIoException {
    if (held.files.layout != null) OpenedWorld.requireWritable(held.files.layout);
    Path file = site.resolve(held.files.pendingPath);
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return receipts;
    }
    Pending change = held.files.pending(read(file, held.files.pendingPath));
    // A stopped writer may have renamed the journal without making its entry durable yet.
    held.files.syncJournal(site);
    return held.files.complete(site, store, receipts, change);
  }

  /// Reads the receipt store under the lock and completes a pending change, giving the receipts as
  /// they are afterward, or the `AE6008` finding when the store breaks a rule. Nothing is completed
  /// for a store that is refused.
  public static Outcome<List<StoredReceipt>> settled(Lock held, Path site, ReceiptStore store)
      throws EngineIoException {
    return switch (store.checked()) {
      case Outcome.Refused<List<StoredReceipt>> refused -> refused;
      case Outcome.Done<List<StoredReceipt>> read ->
          new Outcome.Done<>(completePending(held, site, store, read.value()));
    };
  }

  /// Stages the change, makes it by writing `pending.json`, and completes it. The receipt the
  /// change's manifest names must be among the receipts. Returns the receipts with that one given
  /// its `index`.
  public static List<StoredReceipt> commit(
      Lock held, Path site, ReceiptStore store, List<StoredReceipt> receipts, IndexChange change)
      throws EngineIoException {
    if (held.files.layout != null) OpenedWorld.requireWritable(held.files.layout);
    return held.files.make(
        site,
        store,
        receipts,
        change,
        new ChangeFiles(Optional.of(change.manifest().receipt()), Map.of()));
  }

  /// Stages the change of an acceptance of drift with its acceptance file at the path relative to
  /// `index/`, makes it by writing a `pending.json` that names no receipt, and completes it. The
  /// change keeps the manifest's `receipt`, and the acceptance's `after` is the fingerprint of the
  /// manifest it writes. No receipt gains `index`.
  public static void accept(
      Lock held,
      Path site,
      ReceiptStore store,
      List<StoredReceipt> receipts,
      IndexChange change,
      String path,
      IndexAcceptance acceptance)
      throws EngineIoException {
    if (held.files.layout != null) OpenedWorld.requireWritable(held.files.layout);
    if (!acceptance
        .after()
        .equals(Fingerprint.of(change.manifest().bytes(held.files.layout)).text())) {
      throw new EngineFault(
          "index-acceptance-names-its-manifest", path + " gives another manifest's fingerprint");
    }

    held.files.make(
        site,
        store,
        receipts,
        change,
        new ChangeFiles(Optional.empty(), Map.of(path, acceptance.bytes(held.files.layout))));
  }

  /// Stages the manifest, the chunk files and the other files of a change, makes it by writing
  /// `pending.json`, and completes it.
  private List<StoredReceipt> make(
      Path site,
      ReceiptStore store,
      List<StoredReceipt> receipts,
      IndexChange change,
      ChangeFiles changeFiles)
      throws EngineIoException {
    byte[] manifest = change.manifest().bytes(layout);
    Path staged = site.resolve(stagedPath);
    try {
      Files.createDirectories(staged);
    } catch (IOException e) {
      throw new EngineIoException(stagedPath, "staging the index change", e);
    }

    var files = new TreeMap<String, Entry>(CodePointOrder.INSTANCE);
    files.put(IndexManifest.NAME, stage(site, staged, manifest));
    if (layout != null
        && Files.exists(site.resolve(index).resolve("scope.json"), LinkOption.NOFOLLOW_LINKS)) {
      files.put("scope.json", new Entry.Remove());
    }
    for (var chunk : change.chunks().entrySet()) {
      files.put(
          chunk.getKey(),
          chunk.getValue().isEmpty()
              ? new Entry.Remove()
              : stage(site, staged, ChunkFile.write(chunk.getValue())));
    }

    for (var other : new TreeMap<>(changeFiles.others()).entrySet()) {
      files.put(other.getKey(), stage(site, staged, other.getValue()));
    }

    sync(staged, stagedPath);
    syncJournal(site);
    var pending = new Pending(Fingerprint.of(manifest).text(), files, changeFiles.receipt());
    Path journal = site.resolve(directory);
    place(site, journal, "pending.json", pendingBytes(pending), pendingPath);
    return complete(site, store, receipts, pending);
  }

  /// Anchors the staged directory before a pending marker can refer to it. On replay this also
  /// forces the marker itself before recovery can change the index.
  private void syncJournal(Path site) throws EngineIoException {
    sync(site.resolve(directory), directory);
    String metadata = layout == null ? ".ae" : layout.store().getFileName().toString();
    sync(site.resolve(metadata), metadata);
    sync(site, ".");
  }

  /// Writes the bytes durably as `.ae/index/staged/<digest>`.
  private Entry stage(Path site, Path staged, byte[] bytes) throws EngineIoException {
    String print = Fingerprint.of(bytes).text();
    place(site, staged, digits(print), bytes, stagedPath + "/" + digits(print));
    return new Entry.Put(print);
  }

  /// Puts each staged file in place and removes each path given null, gives the receipt its `index`
  /// when the change names one, then removes `pending.json` and the staged files. Each step is safe
  /// to repeat, and the order is the durability order: the files and their directories are durable
  /// before the receipt records the index, and the receipt is recorded before `pending.json` goes,
  /// so a stop between any two steps is completed by the next holder of the lock.
  private List<StoredReceipt> complete(
      Path site, ReceiptStore store, List<StoredReceipt> receipts, Pending pending)
      throws EngineIoException {
    Set<Path> touched = putInPlace(site, pending);
    for (Path directory : touched) {
      if (!Files.notExists(directory)) {
        sync(directory, SiteDirectory.relative(site, directory));
      }
    }
    sync(site, ".");

    List<StoredReceipt> updated = markIndexed(site, store, receipts, pending);

    clear(site, pending);
    return updated;
  }

  /// Puts each staged file of the change in place under `index/` and removes each path the change
  /// removes, with the directories that become empty. Returns the destination ancestors deepest
  /// first, including directories already present from a previous attempt whose entries may still
  /// be volatile.
  private Set<Path> putInPlace(Path site, Pending pending) throws EngineIoException {
    Path index = site.resolve(this.index);
    var touched =
        new TreeSet<>(
            Comparator.comparingInt(Path::getNameCount)
                .reversed()
                .thenComparing(Comparator.naturalOrder()));
    touched.add(index);

    for (var file : pending.files().entrySet()) {
      Path target = index.resolve(file.getKey());
      Path parent = Objects.requireNonNull(target.getParent(), "a path of the index has a parent");
      String shown = this.index + "/" + file.getKey();

      if (file.getValue() instanceof Entry.Put put) {
        install(site, target, parent, put, shown);
      } else {
        try {
          Files.deleteIfExists(target);
        } catch (IOException e) {
          throw new EngineIoException(shown, "removing a chunk file", e);
        }
        removeEmpty(index, parent);
      }
      noteAncestors(parent, touched);
    }
    return touched;
  }

  /// Ancestors above a directory already noted are in the set, up to and including `index/`.
  private static void noteAncestors(Path directory, Set<Path> touched) {
    Path current = directory;
    while (touched.add(current)) {
      current =
          Objects.requireNonNull(current.getParent(), "a directory under index/ has a parent");
    }
  }

  /// Checks a staged file before creating or replacing its destination.
  private void install(Path site, Path target, Path parent, Entry.Put put, String shown)
      throws EngineIoException {
    String staged = stagedPath + "/" + digits(put.fingerprint());
    byte[] bytes = read(site.resolve(staged), staged);
    if (!Fingerprint.of(bytes).text().equals(put.fingerprint())) {
      throw new EngineFault("index-staged-file-unchanged", staged + " is not its digest");
    }

    try {
      Files.createDirectories(parent);
    } catch (IOException e) {
      throw new EngineIoException(shown, "writing the index", e);
    }
    place(site, parent, String.valueOf(target.getFileName()), bytes, shown);
  }

  /// The receipts with the one the change names given its `index`, or the receipts as they are for
  /// a change that names none.
  private List<StoredReceipt> markIndexed(
      Path site, ReceiptStore store, List<StoredReceipt> receipts, Pending pending)
      throws EngineIoException {
    var updated = new ArrayList<StoredReceipt>(receipts.size());
    if (pending.receipt().isPresent()) {
      String named = pending.receipt().get();
      boolean found = false;

      for (StoredReceipt receipt : receipts) {
        if (receipt.id().equals(named)) {
          updated.add(store.markIndexed(receipt, pending.after()));
          if (receipt.indexAfter().isPresent()) {
            // The store skips the rewrite on replay, but the earlier rename may be volatile.
            String directory = store.directory() + "/" + named;
            sync(site.resolve(directory), directory);
          }
          found = true;
        } else {
          updated.add(receipt);
        }
      }

      if (!found) {
        throw new EngineFault(
            "index-change-names-a-stored-receipt", named + " is not in the store");
      }
    } else {
      updated.addAll(receipts);
    }
    return List.copyOf(updated);
  }

  /// Removes `pending.json`, which ends the change, and then the staged files.
  private void clear(Path site, Pending pending) throws EngineIoException {
    Path staged = site.resolve(stagedPath);
    delete(site.resolve(pendingPath), pendingPath);
    sync(site.resolve(directory), directory);

    for (Entry entry : pending.files().values()) {
      if (entry instanceof Entry.Put put) {
        delete(
            staged.resolve(digits(put.fingerprint())),
            stagedPath + "/" + digits(put.fingerprint()));
      }
    }
  }

  /// Removes the directories from `directory` up to, and not including, `index/` while they are
  /// empty. The caller forces the surviving ancestors even if replay finds a directory gone.
  private static void removeEmpty(Path index, Path directory) throws EngineIoException {
    Path current = directory;
    while (current.startsWith(index) && !current.equals(index) && Files.isDirectory(current)) {
      try (var entries = Files.list(current)) {
        if (entries.findAny().isPresent()) {
          return;
        }
      } catch (IOException e) {
        throw new EngineIoException(SiteDirectory.relative(index, current), "listing the index", e);
      }

      try {
        Files.delete(current);
      } catch (IOException e) {
        throw new EngineIoException(
            SiteDirectory.relative(index, current), "removing a directory", e);
      }
      current =
          Objects.requireNonNull(current.getParent(), "a directory under index/ has a parent");
    }
  }

  /// The 64 hexadecimal digits of a fingerprint, which name its staged file.
  private static String digits(String fingerprint) {
    return fingerprint.substring("sha256:".length());
  }

  /// The bytes of `pending.json`, canonical JSON.
  private static byte[] pendingBytes(Pending pending) {
    var files = new LinkedHashMap<String, JsonValue>();
    pending
        .files()
        .forEach((path, entry) ->
            files.put(
                path,
                switch (entry) {
                  case Entry.Put put -> new JsonString(put.fingerprint());
                  case Entry.Remove _ -> JsonNull.NULL;
                }));

    var members = new LinkedHashMap<String, JsonValue>();
    members.put("after", new JsonString(pending.after()));
    members.put("files", new JsonObject(files));
    pending.receipt().ifPresent(receipt -> members.put("receipt", new JsonString(receipt)));
    return CanonicalJson.write(new JsonObject(members));
  }

  /// The change `pending.json` names. One that is not canonical JSON or not of its schema was not
  /// written by a change, so it is a fault rather than something to complete.
  private Pending pending(byte[] bytes) {
    try {
      JsonValue value =
          switch (CanonicalJson.read(bytes)) {
            case ReadResult.Accepted accepted -> accepted.value();
            case ReadResult.Refused refused ->
                throw new EngineFault("index-pending-is-valid", refused.reason());
          };

      Tree root =
          Tree.of(value, Cause.INCONSISTENT, pendingPath)
              .object(List.of("after", "files"), List.of("receipt"));
      String after = root.member("after").string(FINGERPRINT, "must be a fingerprint");

      Map<String, Entry> files = files(root);
      if (!(files.get(IndexManifest.NAME) instanceof Entry.Put manifest)
          || !manifest.fingerprint().equals(after)) {
        throw root.mismatch("files must write manifest.json");
      }

      Optional<String> receipt =
          root.optional("receipt").map(tree -> tree.string(RECEIPT, "must be a receipt id"));
      return new Pending(after, files, receipt);
    } catch (Abort abort) {
      throw new EngineFault("index-pending-is-valid", abort.refusal().reason());
    }
  }

  /// Reads the paths and changes in the files of a pending index change.
  private Map<String, Entry> files(Tree root) {
    Map<String, Entry> files =
        root.member("files").entries().entrySet().stream()
            .collect(
                Collectors.toMap(
                    Map.Entry::getKey,
                    file -> {
                      String path = file.getKey();
                      Tree value = file.getValue();
                      if (layout != null
                          && layout.legacy()
                          && path.equals("scope.json")
                          && value.value() == JsonNull.NULL) {
                        return new Entry.Remove();
                      }
                      if (!(path.equals(IndexManifest.NAME)
                          || Chunk.parse(path).isPresent()
                          || IndexAcceptance.number(path).isPresent())) {
                        throw value.mismatch("is not a path of the index");
                      }

                      return value.value() == JsonNull.NULL
                          ? new Entry.Remove()
                          : new Entry.Put(value.string(FINGERPRINT, "must be a fingerprint"));
                    },
                    (first, _) -> first,
                    () -> new TreeMap<>(CodePointOrder.INSTANCE)));

    return files;
  }

  /// Writes a file as a whole or not at all: to a scratch file in `.ae/index/`, made durable, then
  /// moved into place by an atomic rename, and the directory's entry made durable.
  private void place(Path site, Path directory, String name, byte[] bytes, String shown)
      throws EngineIoException {
    // An interruption before rename must leave no unrecognized file in the ownership listing.
    Path scratch = layout == null ? site.resolve(this.directory) : layout.store();
    Path temporary;
    try {
      Files.createDirectories(scratch);
      temporary = SiteDirectory.createScratchFile(scratch, "index");
    } catch (IOException e) {
      throw new EngineIoException(shown, "writing the index", e);
    }

    try {
      durability.write(temporary, bytes, StandardOpenOption.WRITE);
      Files.move(temporary, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      try {
        Files.deleteIfExists(temporary);
      } catch (IOException cleanup) {
        e.addSuppressed(cleanup);
      }
      throw new EngineIoException(shown, "writing the index", e);
    }
    sync(directory, shown);
  }

  /// Removes a file of the change if it is there, so a repeated completion can pass over it.
  private static void delete(Path file, String shown) throws EngineIoException {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      throw new EngineIoException(shown, "removing a file of the index change", e);
    }
  }

  /// The bytes of a file of the change, with its path in the site for a failure.
  private static byte[] read(Path file, String shown) throws EngineIoException {
    try {
      return Files.readAllBytes(file);
    } catch (IOException e) {
      throw new EngineIoException(shown, "reading the index change", e);
    }
  }

  /// Makes a directory's entries durable.
  private void sync(Path directory, String shown) throws EngineIoException {
    try {
      durability.force(directory);
    } catch (IOException e) {
      throw new EngineIoException(shown, "making the directory durable", e);
    }
  }
}

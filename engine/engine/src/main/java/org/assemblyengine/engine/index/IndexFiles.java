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
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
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
    PLAN,
    READ,
    RECOVER
  }

  /// A shared plan needs the same exclusive lock as apply. Its handle cannot authorize recovery or
  /// index changes, even when the caller holds an opened assembly.
  public static final class PlanningLock implements AutoCloseable {
    private final @Nullable Lock held;

    private PlanningLock(@Nullable Lock held) {
      this.held = held;
    }

    @Override
    public void close() throws EngineIoException {
      if (held != null) held.close();
    }
  }

  /// Preview can inspect a pristine world without writing the first lock. Its caller must recheck
  /// the absence after reading and repeat the whole check under writer locks to commit.
  public static PlanningLock previewActivation(OpenedWorld layout) throws EngineIoException {
    var file = layout.root().resolve(IndexReader.directory(layout)).resolve("lock");
    WorldView.checkPublication(layout.root(), file);
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return new PlanningLock(null);
    return new PlanningLock(worldLock(layout, FileDurability.SYSTEM, Access.RECOVER));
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

  /// An interrupted activation cannot issue a layout. Take only the existing world lock, without
  /// exposing an index writer or creating a replacement lock.
  public static PlanningLock recoverActivation(Path root) throws EngineIoException {
    String path = ".ae-world/ownership/lock";
    WorldView.checkPublication(root, root.resolve(path));
    if (!Files.isRegularFile(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
      throw new EngineIoException(path, "recovering activation", new IOException("Missing lock"));
    }
    return new PlanningLock(
        lock(root, path, new IndexFiles(FileDurability.SYSTEM, null), Access.RECOVER));
  }

  /// The index owns durability. The claim reader supplies its evidence checks without introducing a
  /// dependency from ownership on plan compilation.
  public interface SharedHistory {
    /// Compare all projections against the checked history. Only a pending change can supply the
    /// last head from staging.
    void verifyHeads(
        OpenedWorld world, IndexView index, List<StoredReceipt> history, byte @Nullable [] appended)
        throws IOException;

    /// Prove the whole sequence including a possible failed proposal.
    void verifyHistory(OpenedWorld world, IndexView index, List<StoredReceipt> history)
        throws IOException;

    /// Check the last sent proposal against its original plan when still available.
    void verifyProposal(OpenedWorld world, IndexView index, List<StoredReceipt> history)
        throws IOException;

    /// Prove the proposed state with every changed file supplied by the journal.
    void verify(
        OpenedWorld world,
        IndexView index,
        List<StoredReceipt> history,
        Map<String, byte[]> staged,
        Set<String> removed)
        throws IOException;

    /// A shared acceptance has no new receipt. Prove its rows against the same checked history.
    void verifyAcceptance(
        OpenedWorld world,
        IndexView index,
        List<StoredReceipt> history,
        Map<String, byte[]> staged,
        Set<String> removed)
        throws IOException;
  }

  /// An offline decision names a prepared receipt. A write names the durable server result.
  public record SharedChange(
      StoredReceipt receipt,
      IndexManifest manifest,
      Map<String, byte[]> chunks,
      Set<String> removed) {}

  /// A decision or offline proposal can finish locally, leaving no sent receipt for lookup.
  public record SharedRecovery(boolean hadWork, Optional<StoredReceipt> unfinished) {}

  /// A broken decision or inconsistent evidence must stay pending for inspection.
  public static final class Refusal extends IOException {
    private static final long serialVersionUID = 1L;
    private final String path;
    private final String reason;

    /// Keep the evidence path and diagnosis separate for structured settlement findings.
    private Refusal(String path, String reason) {
      super(
          "AE4407 " + path + " " + reason + " After correcting the problem, run ae world settle.");
      this.path = path;
      this.reason = reason;
    }

    /// The evidence that failed its check, relative to the world.
    public String path() {
      return path;
    }

    /// The diagnosis without the command's retry instruction.
    public String reason() {
      return reason;
    }
  }

  /// A rehearsal pins the existing world lock without acquiring journal authority.
  public static sealed class SharedReadLock implements AutoCloseable permits SharedLock {
    private final Lock held;
    private final OpenedWorld world;

    private SharedReadLock(Lock held, OpenedWorld world) {
      this.held = held;
      this.world = world;
    }

    private void check() throws EngineIoException {
      if (!held.lock.isValid()) throw new IllegalStateException("The world lock is closed.");
      OpenedWorld.requireSharedPublication(world);
    }

    /// Read only the world protected by this lock.
    public OpenedWorld world() throws EngineIoException {
      check();
      return world;
    }

    @Override
    public void close() throws EngineIoException {
      held.close();
    }
  }

  /// The shared writer has no authority to commit ordinary merges or acceptances.
  public static final class SharedLock extends SharedReadLock {
    private SharedLock(Lock held, OpenedWorld world) {
      super(held, world);
    }

    /// The caller keeps this lock across preflight, preparation and the pending decision.
    public StoredReceipt commit(SharedChange change, SharedHistory history) throws IOException {
      return super.held.files.commitShared(world(), change, history);
    }

    /// Make a receipt-free shared decision under the same lock as the snapshot judgment.
    public void accept(
        IndexManifest manifest,
        Map<String, byte[]> chunks,
        Set<String> removed,
        long number,
        IndexAcceptance acceptance,
        SharedHistory history)
        throws IOException {
      super.held.files.acceptShared(
          world(), manifest, chunks, removed, number, acceptance, history);
    }

    /// Finish a pending decision. Without one, return a sent receipt that still needs settlement.
    public Optional<StoredReceipt> recover(SharedHistory history) throws IOException {
      return recoverWithStatus(history).unfinished();
    }

    /// Report the work observed during the same locked replay.
    public SharedRecovery recoverWithStatus(SharedHistory history) throws IOException {
      return super.held.files.recoverShared(world(), history);
    }
  }

  /// A published shared plan already has a world lock. Never replace a missing lock on a dry run.
  public static SharedReadLock sharedReadLock(OpenedWorld world) throws EngineIoException {
    OpenedWorld.requireSharedPublication(world);
    WorldView.checkPublication(world.root(), world.root().resolve(IndexReader.directory(world)));
    var locked = new SharedReadLock(worldLock(world, FileDurability.SYSTEM, Access.READ), world);
    try {
      locked.check();
      return locked;
    } catch (EngineIoException failure) {
      locked.close();
      throw failure;
    }
  }

  /// Check the feature on both sides of the wait, as for ordinary ownership writes.
  public static SharedLock sharedLock(OpenedWorld world, FileDurability durability)
      throws EngineIoException {
    OpenedWorld.requireSharedPublication(world);
    WorldView.checkPublication(world.root(), world.root().resolve(IndexReader.directory(world)));
    var locked = new SharedLock(worldLock(world, durability, Access.PLAN), world);
    try {
      locked.world();
      return locked;
    } catch (EngineIoException failure) {
      locked.close();
      throw failure;
    }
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
      if (access != Access.RECOVER && access != Access.READ) {
        Files.createDirectories(file.getParent());
      }
      var reservation = reserve(file, access);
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
  private static Path reserve(Path file, Access access) throws IOException {
    Path key = Objects.requireNonNull(file.getParent()).toRealPath().resolve(file.getFileName());
    synchronized (RESERVED) {
      if (RESERVED.contains(key)) throw new OverlappingFileLockException();
      try {
        if (access != Access.RECOVER && access != Access.READ) Files.createFile(key);
      } catch (FileAlreadyExistsException present) {
        if (!Files.isRegularFile(key, LinkOption.NOFOLLOW_LINKS)) throw present;
      }
      // Both a new waiter and a recovery must check for aliases of the same inode.
      for (var held : RESERVED) {
        if (Files.exists(held) && Files.isSameFile(held, key))
          throw new OverlappingFileLockException();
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
    boolean read = access == Access.READ;
    FileChannel channel =
        FileChannel.open(
            file,
            read ? StandardOpenOption.READ : StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS);
    @Nullable Lock acquired = null;
    try {
      var held = channel.lock(0, Long.MAX_VALUE, read);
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
  private record Pending(
      String after,
      Optional<String> before,
      Map<String, Entry> files,
      Optional<String> receipt,
      Optional<String> prepared,
      Optional<String> rollsBack) {}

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
    var pending =
        new Pending(
            Fingerprint.of(manifest).text(),
            Optional.empty(),
            files,
            changeFiles.receipt(),
            Optional.empty(),
            Optional.empty());
    Path journal = site.resolve(directory);
    place(site, journal, "pending.json", pendingBytes(pending), pendingPath);
    return complete(site, store, receipts, pending);
  }

  /// Only the journal commits an offline change. A write already has its durable answer.
  private StoredReceipt commitShared(OpenedWorld world, SharedChange change, SharedHistory history)
      throws IOException {
    var site = world.root();
    var store = new ReceiptStore(world);
    var receipts = checkedReceipts(store);
    if (receipts.isEmpty()
        || !receipts.getLast().equals(change.receipt())
        || change.receipt().indexAfter().isPresent()
        || !(change.receipt().status() instanceof StoredReceipt.Status.Prepared
            || change.receipt().status() instanceof StoredReceipt.Status.Done)
        || change.receipt().indexOnly()
            != (change.receipt().status() instanceof StoredReceipt.Status.Prepared)
        || !Files.notExists(site.resolve(pendingPath), LinkOption.NOFOLLOW_LINKS)) {
      throw new Refusal(pendingPath, "Expected one unindexed change and no pending work.");
    }
    var pending =
        stageShared(world, change.manifest(), change.chunks(), change.removed(), change.receipt());
    verifyShared(world, store, receipts, pending, history);
    OpenedWorld.requireSharedPublication(world);
    place(site, site.resolve(directory), "pending.json", pendingBytes(pending), pendingPath);
    return finishShared(site, store, receipts, pending);
  }

  /// Both kinds of shared decision anchor the staged directory before writing the journal.
  private Pending stageShared(
      OpenedWorld world,
      IndexManifest proposed,
      Map<String, byte[]> chunks,
      Set<String> removed,
      @Nullable StoredReceipt receipt)
      throws IOException {
    var site = world.root();
    var staged = site.resolve(stagedPath);
    WorldView.checkManagedParent(site, staged);
    Files.createDirectories(staged);
    var files = new TreeMap<String, Entry>(CodePointOrder.INSTANCE);
    var previous = site.resolve(index).resolve(IndexManifest.NAME);
    WorldView.checkManagedParent(site, previous);
    Optional<String> before = Optional.empty();
    if (!Files.notExists(previous, LinkOption.NOFOLLOW_LINKS)) {
      var retained = stage(site, staged, Files.readAllBytes(previous));
      before = Optional.of(retained.fingerprint());
    }
    var manifest = proposed.bytes(world);
    files.put(IndexManifest.NAME, stage(site, staged, manifest));
    for (var path : removed) files.put(path, new Entry.Remove());
    for (var file : chunks.entrySet()) {
      if (IndexReader.isHead(file.getKey())
          && !Files.notExists(
              site.resolve(index).resolve(file.getKey()), LinkOption.NOFOLLOW_LINKS)) {
        throw new Refusal(file.getKey(), "Expected a new history head.");
      }
      files.put(file.getKey(), stage(site, staged, file.getValue()));
    }
    sync(staged, stagedPath);
    syncJournal(site);
    return new Pending(
        Fingerprint.of(manifest).text(),
        before,
        files,
        receipt == null ? Optional.empty() : Optional.of(receipt.id()),
        receipt == null
            ? Optional.empty()
            : Optional.of(new ReceiptStore(world).preparedFingerprint(receipt)),
        Optional.ofNullable(receipt).flatMap(IndexFiles::target));
  }

  /// Verify the complete proposed index before the receipt-free decision becomes durable.
  private void acceptShared(
      OpenedWorld world,
      IndexManifest manifest,
      Map<String, byte[]> chunks,
      Set<String> removed,
      long number,
      IndexAcceptance acceptance,
      SharedHistory history)
      throws IOException {
    var site = world.root();
    var store = new ReceiptStore(world);
    var receipts = checkedReceipts(store);
    if (!Files.notExists(site.resolve(pendingPath), LinkOption.NOFOLLOW_LINKS))
      throw new Refusal(pendingPath, "Another change is pending.");
    var files = new TreeMap<>(chunks);
    files.put(IndexAcceptance.path(number), acceptance.bytes(world));
    if (receipts.isEmpty()) throw new Refusal(pendingPath, "Missing acceptance receipt.");
    var pending = stageShared(world, manifest, files, removed, null);
    verifyAcceptance(world, receipts, pending, history);
    OpenedWorld.requireSharedPublication(world);
    place(site, site.resolve(directory), "pending.json", pendingBytes(pending), pendingPath);
    complete(site, store, receipts, pending);
  }

  /// Refuse a damaged receipt sequence before either committing or discarding work.
  private static List<StoredReceipt> checkedReceipts(ReceiptStore store) throws IOException {
    return switch (store.read()) {
      case Reading.Accepted<List<StoredReceipt>>(var receipts) -> receipts;
      case Reading.Refused<List<StoredReceipt>>(var refusal) ->
          throw new Refusal(store.directory(), refusal.reason());
    };
  }

  /// A pending decision is sufficient to finish publication without a plan or a server.
  private SharedRecovery recoverShared(OpenedWorld world, SharedHistory history)
      throws IOException {
    var site = world.root();
    // Neither side of the index decision can safely settle beside a plan publication.
    for (var publication : List.of(PlanPaths.pending(world), PlanPaths.SHARED_PENDING)) {
      if (!Files.notExists(site.resolve(publication), LinkOption.NOFOLLOW_LINKS)) {
        throw new Refusal(publication, "Another publication is pending beside the index change.");
      }
    }
    var store = new ReceiptStore(world);
    var receipts = checkedReceipts(store);
    var marker = site.resolve(pendingPath);
    WorldView.checkManagedParent(site, marker);
    if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
      return withoutDecision(world, store, receipts, history);
    }
    Pending pending;
    try {
      pending = pending(read(marker, pendingPath));
    } catch (EngineFault broken) {
      throw new Refusal(pendingPath, Objects.requireNonNull(broken.getMessage()));
    }
    if (pending.receipt().isEmpty()) {
      verifyAcceptance(world, receipts, pending, history);
      syncJournal(site);
      complete(site, store, receipts, pending);
      return new SharedRecovery(true, Optional.empty());
    }
    verifyShared(world, store, receipts, pending, history);
    syncJournal(site);
    finishShared(site, store, receipts, pending);
    return new SharedRecovery(true, Optional.empty());
  }

  /// Check the proposal against the unchanged index without advancing the chain. Only an offline
  /// proposal can be settled as failed merely because its decision is missing.
  private SharedRecovery withoutDecision(
      OpenedWorld world, ReceiptStore store, List<StoredReceipt> receipts, SharedHistory checks)
      throws IOException {
    var history = new ArrayList<>(receipts);
    boolean unfinished =
        !history.isEmpty()
            && history.getLast().indexAfter().isEmpty()
            && (history.getLast().status() instanceof StoredReceipt.Status.Prepared
                || history.getLast().status() instanceof StoredReceipt.Status.Done);
    if (unfinished) {
      var receipt = history.removeLast();
      checkShared(receipt);
      if (receipt.indexOnly() && !(receipt.status() instanceof StoredReceipt.Status.Prepared)) {
        throw new Refusal(receipt.id(), "An offline change needs its pending decision.");
      }
      history.add(receipt.withStatus(new StoredReceipt.Status.FailedUnanswered()));
    }
    var index = checkedIndex(IndexReader.shared(world, history));
    if (unfinished && !receipts.getLast().indexOnly()) {
      checks.verifyProposal(world, index, history);
    } else {
      checks.verifyHistory(world, index, history);
    }
    checks.verifyHeads(world, index, history, null);
    discardStaging(world);
    if (!unfinished) return new SharedRecovery(false, Optional.empty());
    var receipt = receipts.getLast();
    if (!receipt.indexOnly()) return new SharedRecovery(true, Optional.of(receipt));
    store.complete(receipt, history.getLast().status());
    return new SharedRecovery(true, Optional.empty());
  }

  /// Without a durable marker no staged digest can authorize publication.
  private void discardStaging(OpenedWorld world) throws IOException {
    var staged = world.root().resolve(stagedPath);
    WorldView.checkManagedParent(world.root(), staged);
    if (Files.exists(staged, LinkOption.NOFOLLOW_LINKS)) {
      try (var entries = Files.list(staged)) {
        for (var file : entries.toList()) {
          if (!file.getFileName().toString().matches("[0-9a-f]{64}")
              || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new Refusal(stagedPath, "Unexpected staging entry.");
          }
          Files.delete(file);
        }
      }
      sync(staged, stagedPath);
    }
  }

  /// Preserve the exact ownership refusal during recovery.
  private static IndexView checkedIndex(Reading<IndexView> read) throws Refusal {
    return switch (read) {
      case Reading.Accepted<IndexView>(var view) -> view;
      case Reading.Refused<IndexView>(var refusal) ->
          throw new Refusal(refusal.file().orElse("ownership"), refusal.reason());
    };
  }

  /// A sent inverse uses the write journal. An offline inverse can also leave every unit.
  private static void checkShared(StoredReceipt receipt) throws Refusal {
    boolean supported =
        switch (receipt.kind()) {
          case StoredReceipt.Kind.Apply apply -> !receipt.indexOnly() || apply.stage().isEmpty();
          case StoredReceipt.Kind.Rollback _ -> true;
        };
    if (!supported
        || receipt.claimEntry().flatMap(StoredReceipt.ClaimEntry::fingerprint).isEmpty()) {
      throw new Refusal(receipt.id(), "Expected a shared apply or inverse.");
    }
  }

  private static Optional<String> target(StoredReceipt receipt) {
    return receipt.indexOnly() && receipt.kind() instanceof StoredReceipt.Kind.Rollback undo
        ? Optional.of(undo.rollsBack())
        : Optional.empty();
  }

  /// A write must have a durable server answer. Only an offline marker can complete a prepared
  /// receipt, and it must name the original prepared bytes even on replay.
  private StoredReceipt decided(ReceiptStore store, List<StoredReceipt> receipts, Pending pending)
      throws IOException {
    if (receipts.isEmpty() || !pending.receipt().orElseThrow().equals(receipts.getLast().id())) {
      throw new Refusal(pendingPath, "Expected the last receipt.");
    }
    var receipt = receipts.getLast();
    checkShared(receipt);
    boolean offline = receipt.indexOnly();
    if (!(receipt.status() instanceof StoredReceipt.Status.Done
            || (offline && receipt.status() instanceof StoredReceipt.Status.Prepared))
        || !target(receipt).equals(pending.rollsBack())
        || !store.preparedFingerprint(receipt).equals(pending.prepared().orElseThrow())
        || receipt.indexAfter().filter(after -> !after.equals(pending.after())).isPresent()) {
      throw new Refusal(pendingPath, "Receipt differs from the pending change.");
    }
    var done =
        offline ? receipt.withStatus(new StoredReceipt.Status.Done(Optional.empty())) : receipt;
    return done.withIndexAfter(pending.after());
  }

  /// Validate all bytes and replay the proposed history before touching any destination.
  private void verifyShared(
      OpenedWorld world,
      ReceiptStore store,
      List<StoredReceipt> receipts,
      Pending pending,
      SharedHistory history)
      throws IOException {
    var receipt = decided(store, receipts, pending);
    var proposed = new ArrayList<>(receipts);
    proposed.removeLast();
    proposed.add(receipt);
    var files = new TreeMap<String, byte[]>();
    var removed = new TreeSet<String>();
    for (var entry : pending.files().entrySet()) {
      var path = entry.getKey();
      boolean companion = Chunk.parseClaims(path).isPresent();
      if (entry.getValue() instanceof Entry.Put put
          && (path.equals(IndexManifest.NAME)
              || path.equals("heads/" + receipt.id() + ".json")
              || companion
              || Chunk.parse(path).isPresent())) {
        files.put(path, checkedPut(world.root(), path, put));
      } else if (entry.getValue() instanceof Entry.Remove
          && (companion
              || (receipt.kind() instanceof StoredReceipt.Kind.Rollback
                  && Chunk.parse(path).isPresent()))) {
        WorldView.checkManagedParent(world.root(), world.root().resolve(index).resolve(path));
        removed.add(path);
      } else {
        throw new Refusal(pendingPath, "Unexpected shared index destination.");
      }
    }
    var manifest = Objects.requireNonNull(files.remove(IndexManifest.NAME));
    var index =
        checkedIndex(
            IndexReader.proposed(
                world, proposed, manifest, files, removed, before(world, pending)));
    var appended = appendedHead(index, files);
    history.verify(world, index, proposed, files, removed);
    history.verifyHeads(world, index, proposed, appended);
  }

  /// The receipt-free journal admits exactly one acceptance and the chunks it changes.
  private void verifyAcceptance(
      OpenedWorld world, List<StoredReceipt> receipts, Pending pending, SharedHistory history)
      throws IOException {
    var files = new TreeMap<String, byte[]>();
    var removed = new TreeSet<String>();
    String acceptance = "";
    for (var entry : pending.files().entrySet()) {
      var path = entry.getKey();
      boolean chunk = Chunk.parse(path).isPresent() || Chunk.parseClaims(path).isPresent();
      if (entry.getValue() instanceof Entry.Put put
          && (chunk
              || path.equals(IndexManifest.NAME)
              || IndexReader.isHead(path)
              || IndexAcceptance.number(path).isPresent())) {
        files.put(path, checkedPut(world.root(), path, put));
        if (IndexAcceptance.number(path).isPresent()) {
          if (!acceptance.isEmpty()) throw new Refusal(pendingPath, "Multiple acceptances.");
          acceptance = path;
        }
      } else if (chunk && entry.getValue() instanceof Entry.Remove) {
        WorldView.checkManagedParent(world.root(), world.root().resolve(index).resolve(path));
        removed.add(path);
      } else throw new Refusal(pendingPath, "Unexpected acceptance destination.");
    }
    if (acceptance.isEmpty()) throw new Refusal(pendingPath, "Missing acceptance.");
    var manifest = Objects.requireNonNull(files.remove(IndexManifest.NAME));
    var proposed =
        checkedIndex(
            IndexReader.proposed(
                world, receipts, manifest, files, removed, before(world, pending)));
    var appended = appendedHead(proposed, files);
    files.remove(acceptance);
    history.verifyAcceptance(world, proposed, receipts, files, removed);
    history.verifyHeads(world, proposed, receipts, appended);
  }

  /// The preceding manifest has no destination. Its staged bytes are mandatory even after the
  /// proposed manifest has been installed.
  private byte @Nullable [] before(OpenedWorld world, Pending pending) throws IOException {
    if (pending.before().isEmpty()) return null;
    var print = pending.before().orElseThrow();
    var path = world.root().resolve(stagedPath).resolve(digits(print));
    WorldView.checkManagedParent(world.root(), path);
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
      throw new Refusal(stagedPath, "Missing preceding manifest.");
    var bytes = Files.readAllBytes(path);
    if (!Fingerprint.of(bytes).text().equals(print))
      throw new Refusal(stagedPath, "Wrong preceding manifest fingerprint.");
    return bytes;
  }

  /// A head is evidence for the checked change, not a chunk supplied to claim replay.
  private static byte[] appendedHead(IndexView proposed, Map<String, byte[]> files) {
    var history = proposed.manifest().heads().orElseThrow();
    return Objects.requireNonNull(files.remove("heads/" + history.getLast().id() + ".json"));
  }

  /// A missing staged file is safe only when its destination already has the committed bytes.
  private byte[] checkedPut(Path site, String path, Entry.Put put) throws IOException {
    var staged = site.resolve(stagedPath).resolve(digits(put.fingerprint()));
    var target = site.resolve(index).resolve(path);
    WorldView.checkManagedParent(site, staged);
    WorldView.checkManagedParent(site, target);
    var file = Files.notExists(staged, LinkOption.NOFOLLOW_LINKS) ? target : staged;
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      throw new Refusal(index + "/" + path, "Missing staged or installed bytes.");
    }
    var bytes = Files.readAllBytes(file);
    if (!Fingerprint.of(bytes).text().equals(put.fingerprint())) {
      throw new Refusal(SiteDirectory.relative(site, file), "Pending fingerprint differs.");
    }
    return bytes;
  }

  /// Record the outcome after the decision and keep the marker until the index is durable.
  private StoredReceipt finishShared(
      Path site, ReceiptStore store, List<StoredReceipt> receipts, Pending pending)
      throws EngineIoException {
    var current = new ArrayList<>(receipts);
    var receipt = current.getLast();
    if (receipt.status() instanceof StoredReceipt.Status.Prepared) {
      current.removeLast();
      current.add(store.complete(receipt, new StoredReceipt.Status.Done(Optional.empty())));
    } else if (receipt.kind() instanceof StoredReceipt.Kind.Rollback) {
      // The done rename may have survived without its directory force. Make it durable before
      // the target can depend on it, even if recovery is interrupted a second time.
      syncReceipt(site, store, receipt.id());
    }
    if (receipt.kind() instanceof StoredReceipt.Kind.Rollback undo) {
      markTarget(site, store, current, undo);
    }
    return complete(site, store, current, pending).getLast();
  }

  /// A crash may leave the inverse done and the target already marked. Force the target directory
  /// on replay too, before publishing the index and clearing the decision.
  private void markTarget(
      Path site, ReceiptStore store, List<StoredReceipt> receipts, StoredReceipt.Kind.Rollback undo)
      throws EngineIoException {
    for (int i = 0; i < receipts.size(); i++) {
      var target = receipts.get(i);
      if (!target.id().equals(undo.rollsBack())) continue;
      if (target.status() instanceof StoredReceipt.Status.Done) {
        receipts.set(i, store.markRolledBack(target, receipts.getLast()));
      }
      syncReceipt(site, store, target.id());
      return;
    }
    throw new EngineFault("index-rollback-names-a-stored-receipt", undo.rollsBack());
  }

  private void syncReceipt(Path site, ReceiptStore store, String id) throws EngineIoException {
    var path = store.directory() + "/" + id;
    sync(site.resolve(path), path);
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
  private Entry.Put stage(Path site, Path staged, byte[] bytes) throws EngineIoException {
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
    if (pending.prepared().isEmpty()) syncTouched(site, touched);
    sync(site, ".");

    List<StoredReceipt> updated = markIndexed(site, store, receipts, pending);
    if (pending.prepared().isPresent()) {
      syncReceipt(site, store, pending.receipt().orElseThrow());
    }

    clear(site, pending);
    return updated;
  }

  /// Persist the entries of surviving directories deepest first, including the parent of a removed
  /// subtree. Replay may find a directory already removed by an interrupted attempt.
  private void syncTouched(Path site, Set<Path> touched) throws EngineIoException {
    for (Path directory : touched) {
      if (!Files.notExists(directory)) {
        sync(directory, SiteDirectory.relative(site, directory));
      }
    }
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

    var ordered = new ArrayList<>(pending.files().entrySet());
    if (sharedDecision(pending)) {
      ordered.sort(Comparator.comparingInt(file -> publicationOrder(file.getKey())));
    }
    for (var file : ordered) {
      Path target = index.resolve(file.getKey());
      Path parent = Objects.requireNonNull(target.getParent(), "a path of the index has a parent");
      String shown = this.index + "/" + file.getKey();

      if (file.getValue() instanceof Entry.Put put) {
        // The installed manifest is proof that all chunk entries already survived a crash.
        if (sharedDecision(pending) && publicationOrder(file.getKey()) > 0) {
          syncTouched(site, touched);
        }
        install(site, target, parent, put, shown, pending);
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

  /// Force the change's evidence before its head, and the head before its manifest.
  private static int publicationOrder(String path) {
    if (path.equals(IndexManifest.NAME)) return 2;
    return IndexReader.isHead(path) ? 1 : 0;
  }

  /// Ancestors above a directory already noted are in the set, up to and including `index/`.
  private static void noteAncestors(Path directory, Set<Path> touched) {
    Path current = directory;
    while (touched.add(current)) {
      current =
          Objects.requireNonNull(current.getParent(), "a directory under index/ has a parent");
    }
  }

  private boolean sharedDecision(Pending pending) {
    return pending.prepared().isPresent()
        || (layout != null && layout.features().contains(WorldFormat.SHARED_CLAIMS));
  }

  /// Checks a staged file before creating or replacing its destination.
  private void install(
      Path site, Path target, Path parent, Entry.Put put, String shown, Pending pending)
      throws EngineIoException {
    String staged = stagedPath + "/" + digits(put.fingerprint());
    if (sharedDecision(pending)
        && Files.notExists(site.resolve(staged), LinkOption.NOFOLLOW_LINKS)) {
      if (!Fingerprint.of(read(target, shown)).text().equals(put.fingerprint())) {
        throw new EngineFault("index-staged-file-unchanged", shown + " is not its digest");
      }
      return;
    }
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

    if (pending.before().isPresent()) {
      var name = digits(pending.before().orElseThrow());
      delete(staged.resolve(name), stagedPath + "/" + name);
    }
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
  private byte[] pendingBytes(Pending pending) {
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
    if (sharedDecision(pending)) {
      members.put("before", pending.before().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL));
    }
    members.put("files", new JsonObject(files));
    pending.receipt().ifPresent(receipt -> members.put("receipt", new JsonString(receipt)));
    pending.prepared().ifPresent(print -> members.put("prepared", new JsonString(print)));
    pending.rollsBack().ifPresent(id -> members.put("rolls_back", new JsonString(id)));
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

      boolean shared = layout != null && layout.features().contains(WorldFormat.SHARED_CLAIMS);
      Tree root =
          Tree.of(value, Cause.INCONSISTENT, pendingPath)
              .object(
                  shared ? List.of("after", "before", "files") : List.of("after", "files"),
                  shared ? List.of("rolls_back", "prepared", "receipt") : List.of("receipt"));
      if (shared
          && (root.has("receipt") != root.has("prepared")
              || (root.has("rolls_back") && !root.has("prepared")))) {
        throw root.mismatch("expected a prepared receipt or a receipt-free acceptance");
      }
      String after = root.member("after").string(FINGERPRINT, "must be a fingerprint");

      Map<String, Entry> files = files(root);
      if (!(files.get(IndexManifest.NAME) instanceof Entry.Put manifest)
          || !manifest.fingerprint().equals(after)) {
        throw root.mismatch("files must write manifest.json");
      }

      Optional<String> receipt =
          root.optional("receipt").map(tree -> tree.string(RECEIPT, "must be a receipt id"));
      var prepared =
          root.optional("prepared").map(tree -> tree.string(FINGERPRINT, "must be a fingerprint"));
      var rollsBack =
          root.optional("rolls_back").map(tree -> tree.string(RECEIPT, "must be a receipt id"));
      var before = shared ? previousFingerprint(root) : Optional.<String>empty();
      return new Pending(after, before, files, receipt, prepared, rollsBack);
    } catch (Abort abort) {
      throw new EngineFault("index-pending-is-valid", abort.refusal().reason());
    }
  }

  /// Only a receipt can establish the first manifest, which has no predecessor.
  private static Optional<String> previousFingerprint(Tree root) {
    var value = root.member("before");
    if (value.value() != JsonNull.NULL)
      return Optional.of(value.string(FINGERPRINT, "must be a fingerprint"));
    if (!root.has("receipt")) throw root.mismatch("an acceptance needs a preceding manifest");
    return Optional.empty();
  }

  /// Reads the paths and changes in the files of a pending index change.
  private Map<String, Entry> files(Tree root) {
    var world = layout;
    Map<String, Entry> files =
        root.member("files").entries().entrySet().stream()
            .collect(
                Collectors.toMap(
                    Map.Entry::getKey,
                    file -> {
                      String path = file.getKey();
                      Tree value = file.getValue();
                      if (world != null
                          && world.legacy()
                          && path.equals("scope.json")
                          && value.value() == JsonNull.NULL) {
                        return new Entry.Remove();
                      }
                      if (!(path.equals(IndexManifest.NAME)
                          || Chunk.parse(path).isPresent()
                          || (world != null
                              && world.features().contains(WorldFormat.SHARED_CLAIMS)
                              && (Chunk.parseClaims(path).isPresent() || IndexReader.isHead(path)))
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

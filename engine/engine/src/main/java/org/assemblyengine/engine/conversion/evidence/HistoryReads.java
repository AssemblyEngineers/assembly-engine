package org.assemblyengine.engine.conversion.evidence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.jspecify.annotations.Nullable;

/// A locked comparison can ask several independent questions of one file. Share only its bytes,
/// leaving the path, fingerprint, scope and content checks with each reader.
public final class HistoryReads {
  static final ScopedValue<Consumer<Path>> READ = ScopedValue.newInstance();
  private static final ScopedValue<HistoryReads> LOCKED = ScopedValue.newInstance();
  private final Path store;
  private final Mode mode;
  private final Map<Path, byte[]> files = new LinkedHashMap<>();
  private final Map<Path, Fingerprint> released = new LinkedHashMap<>();
  private @Nullable Archive archive;

  /// An imported prefix checks the declaration while replaying the earlier history. Once the format
  /// move has completed, use its verified projection for this comparison alone.
  public static <T> T sharingActivation(
      OpenedWorld earlier, byte[] declaration, ScopedValue.CallableOp<T, IOException> operation)
      throws IOException {
    var reads = new HistoryReads(earlier, Mode.SHARING);
    var path = ".ae-world/format.json";
    if (!Fingerprint.of(declaration).equals(earlier.headerInputs().get(path))) {
      throw new IOException("Changed activation declaration.");
    }
    reads.files.put(earlier.root().resolve(path), declaration.clone());
    return ScopedValue.where(LOCKED, reads).call(operation);
  }

  /// Planning can release a payload once all of its consumers have used it.
  private enum Mode {
    SHARING,
    PLANNING
  }

  /// The verified inventory of the archive named by the original declaration.
  private record Archive(Path file, Fingerprint expected, UndoArchive.Checked checked) {}

  private HistoryReads(WorldView world, Mode mode) {
    store = world.store();
    this.mode = mode;
  }

  /// Bind only for the duration of a comparison, after acquiring both locks.
  public static <T> T sharing(WorldView world, ScopedValue.CallableOp<T, IOException> operation)
      throws IOException {
    return ScopedValue.where(LOCKED, new HistoryReads(world, Mode.SHARING)).call(operation);
  }

  /// Only the shared planner knows when a file has served its last reader. Other locked operations
  /// can still need the original bytes, for instance to finish a pending publication.
  public static <T> T planning(WorldView world, ScopedValue.CallableOp<T, IOException> operation)
      throws IOException {
    return ScopedValue.where(LOCKED, new HistoryReads(world, Mode.PLANNING)).call(operation);
  }

  /// Bind the exact files the readers used, without reopening them or reserializing old records.
  /// The caller finishes every check in the same locked scope before taking this snapshot.
  public static Map<String, Fingerprint> inputs(WorldView world) {
    return LOCKED.get().snapshot(world);
  }

  /// A simultaneous reader must see each path either as bytes or as its digest.
  private synchronized Map<String, Fingerprint> snapshot(WorldView world) {
    if (!world.store().equals(store)) throw new IllegalArgumentException("Wrong world.");
    var inputs = new LinkedHashMap<String, Fingerprint>();
    released.forEach(
        (file, digest) -> inputs.put(SiteDirectory.relative(world.root(), file), digest));
    files.forEach((file, bytes) ->
        inputs.put(SiteDirectory.relative(world.root(), file), Fingerprint.of(bytes)));
    var held = archive;
    if (held != null) {
      inputs.put(SiteDirectory.relative(world.root(), held.file()), held.expected());
    }
    return Map.copyOf(inputs);
  }

  /// Readers treat the returned bytes as immutable. Unlocked callers always read from disk.
  public static byte[] read(Path file) throws IOException {
    if (LOCKED.isBound() && file.startsWith(LOCKED.get().store)) {
      return LOCKED.get().capture(file);
    }
    return disk(file);
  }

  /// Make even simultaneous readers of the same named file agree on its bytes.
  private synchronized byte[] capture(Path file) throws IOException {
    var bytes = files.get(file);
    if (bytes == null) {
      bytes = disk(file);
      var digest = released.get(file);
      if (digest == null) {
        files.put(file, bytes);
      } else if (!digest.equals(Fingerprint.of(bytes))) {
        throw new IOException("History changed during planning at " + file);
      }
    }
    return bytes;
  }

  /// The final reader of a companion or chunk also checks its fingerprint. Keep that digest instead
  /// of hashing a second time. A later read must match the first reader's bytes.
  public static Fingerprint fingerprintAndRelease(Path file, byte[] bytes) {
    var digest = Fingerprint.of(bytes);
    if (LOCKED.isBound() && LOCKED.get().mode == Mode.PLANNING)
      LOCKED.get().releaseFile(file, bytes, digest);
    return digest;
  }

  private synchronized void releaseFile(Path file, byte[] bytes, Fingerprint digest) {
    if (files.remove(file, bytes)) released.put(file, digest);
  }

  /// Candidate solves and placement can still need receipts and requests. Keep them through the
  /// checks for floating cells and standing blocks of released elements.
  public static void finishPlanning() {
    var history = LOCKED.get();
    if (history.mode != Mode.PLANNING) throw new IllegalStateException("Expected shared planning.");
    history.releaseRemaining();
  }

  private synchronized void releaseRemaining() {
    files.forEach((file, bytes) -> released.put(file, Fingerprint.of(bytes)));
    files.clear();
  }

  /// Keep only the verified inventory of a streamed archive. The payload may be much larger than
  /// the history and the caller still checks the archive's path and declared identity.
  public static UndoArchive.Checked archive(
      Path file,
      Fingerprint expected,
      ScopedValue.CallableOp<UndoArchive.Checked, IOException> read)
      throws IOException {
    if (!LOCKED.isBound() || !file.startsWith(LOCKED.get().store)) return read.call();
    return LOCKED.get().captureArchive(file, expected, read);
  }

  /// A changed declaration needs its own archive check, even at the same path.
  private synchronized UndoArchive.Checked captureArchive(
      Path file,
      Fingerprint expected,
      ScopedValue.CallableOp<UndoArchive.Checked, IOException> read)
      throws IOException {
    var held = archive;
    if (held != null && held.file().equals(file) && held.expected().equals(expected)) {
      return held.checked();
    }
    var checked = read.call();
    archive = new Archive(file, expected, checked);
    return checked;
  }

  private static byte[] disk(Path file) throws IOException {
    if (READ.isBound()) READ.get().accept(file);
    return Files.readAllBytes(file);
  }
}

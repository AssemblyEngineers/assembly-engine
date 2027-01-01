package org.assemblyengine.engine.conversion.evidence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.jspecify.annotations.Nullable;

/// A locked comparison can ask several independent questions of one file. Share only its bytes,
/// leaving the path, fingerprint, scope and content checks with each reader.
public final class HistoryReads {
  static final ScopedValue<Consumer<Path>> READ = ScopedValue.newInstance();
  private static final ScopedValue<HistoryReads> LOCKED = ScopedValue.newInstance();
  private final Path store;
  private final Map<Path, byte[]> files = new LinkedHashMap<>();
  private @Nullable Archive archive;

  /// The verified inventory of the archive named by the original declaration.
  private record Archive(Path file, Fingerprint expected, UndoArchive.Checked checked) {}

  private HistoryReads(WorldView world) {
    store = world.store();
  }

  /// Bind only for the duration of a shared plan, after acquiring both planning locks.
  public static <T> T sharing(WorldView world, ScopedValue.CallableOp<T, IOException> operation)
      throws IOException {
    return ScopedValue.where(LOCKED, new HistoryReads(world)).call(operation);
  }

  /// Bind the exact files the readers used, without reopening them or reserializing old records.
  public record Checked<T>(T value, Map<String, Fingerprint> inputs) {}

  /// Only expose the fingerprints after the complete comparison succeeds.
  public static <T> Checked<T> checked(WorldView world, ScopedValue.CallableOp<T, IOException> read)
      throws IOException {
    var history = new HistoryReads(world);
    var value = ScopedValue.where(LOCKED, history).call(read);
    var inputs = new LinkedHashMap<String, Fingerprint>();
    history.files.forEach((file, bytes) ->
        inputs.put(SiteDirectory.relative(world.root(), file), Fingerprint.of(bytes)));
    var archive = history.archive;
    if (archive != null) {
      inputs.put(SiteDirectory.relative(world.root(), archive.file()), archive.expected());
    }
    return new Checked<>(value, Map.copyOf(inputs));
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
      files.put(file, bytes);
    }
    return bytes;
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

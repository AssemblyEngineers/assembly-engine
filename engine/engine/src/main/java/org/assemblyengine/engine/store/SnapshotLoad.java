package org.assemblyengine.engine.store;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.world.snapshot.SnapshotTiles;

/// The file a snapshot selector selected, a stored snapshot or a manifest, accepted by its reader
/// together with every tile a manifest lists.
public final class SnapshotLoad {
  private final String path;
  private final String digest;
  private final SnapshotTiles snapshot;
  private final List<String> files;
  private final Map<String, byte[]> captured;

  /// Takes ownership of the captured files in read order for cache validation.
  private SnapshotLoad(
      String path, String digest, SnapshotTiles snapshot, Map<String, byte[]> captured) {
    this.path = path;
    this.digest = digest;
    this.snapshot = snapshot;
    this.files = List.copyOf(captured.keySet());
    this.captured = captured;
  }

  /// Retains a private copy of each checked file. The selected path is the first entry, so the
  /// selected bytes are already included.
  static <E extends Exception> SnapshotLoad capture(
      String path,
      String digest,
      SnapshotTiles snapshot,
      Map<String, byte[]> captured,
      LoadCheckpoint<E> checkpoint)
      throws E {
    return new SnapshotLoad(path, digest, snapshot, copy(captured, checkpoint));
  }

  /// The selected file's path relative to the site, in `.ae/snapshots/` or `.ae/manifests/`, where
  /// a finding about the snapshot as a whole is placed.
  public String path() {
    return path;
  }

  /// The 64 hexadecimal digits of the selected file's content hash, which a plan records as its
  /// `info.snapshot`.
  public String digest() {
    return digest;
  }

  /// What the file holds: a stored snapshot, or a manifest with its tiles.
  public SnapshotTiles snapshot() {
    return snapshot;
  }

  /// The exact checked bytes of the selected file: of a manifest, its own and not its tiles'.
  public byte[] bytes() {
    return Objects.requireNonNull(captured.get(path)).clone();
  }

  /// The path of every file the load read, relative to the site: the selected file, then for a
  /// manifest each tile it lists in its order.
  List<String> files() {
    return files;
  }

  /// The checked selected file and tile bytes, by path, in the order they were read.
  public Map<String, byte[]> capturedFiles() {
    return copy(captured, LoadCheckpoint.NONE);
  }

  /// Revalidates a selected snapshot and all its retained tiles without reading the site.
  public static Optional<SnapshotLoad> restore(String path, Map<String, byte[]> captured)
      throws EngineIoException {
    byte[] selected = captured.get(path);
    if (selected == null) return Optional.empty();
    if (!path.matches("\\.ae(?:-world)?/(snapshots|manifests)/[0-9a-f]{64}\\.json")) {
      return Optional.empty();
    }
    var paths = new StorePaths(path.substring(0, path.indexOf('/')));
    String fileName = path.substring(path.lastIndexOf('/') + 1);
    if (path.startsWith(paths.snapshots() + "/")) {
      if (captured.size() != 1) return Optional.empty();
      return StoreReader.readSnapshot(paths, fileName, selected, LoadCheckpoint.NONE)
              instanceof Reading.Accepted<SnapshotLoad>(var load)
          ? Optional.of(load)
          : Optional.empty();
    }
    return ManifestFile.restore(paths, fileName, captured)
            instanceof Outcome.Done<SnapshotLoad>(var load)
        ? Optional.of(load)
        : Optional.empty();
  }

  /// Copies one file at a time so cancellation can stop before duplicating the remaining bytes.
  private static <E extends Exception> Map<String, byte[]> copy(
      Map<String, byte[]> source, LoadCheckpoint<E> checkpoint) throws E {
    var result = new LinkedHashMap<String, byte[]>();
    for (var file : source.entrySet()) {
      checkpoint.check();
      result.put(file.getKey(), file.getValue().clone());
    }
    checkpoint.check();
    return Collections.unmodifiableMap(result);
  }
}

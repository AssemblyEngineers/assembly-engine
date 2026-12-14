package org.assemblyengine.engine.store;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
  private final byte[] bytes;
  private final List<String> files;
  private final Map<String, byte[]> captured;

  /// Retains the selected file's path and digest, what it holds, its exact checked bytes and the
  /// paths of every file the load read.
  SnapshotLoad(
      String path,
      String digest,
      SnapshotTiles snapshot,
      byte[] bytes,
      Map<String, byte[]> captured) {
    this.path = path;
    this.digest = digest;
    this.snapshot = snapshot;
    this.bytes = bytes.clone();
    this.files = List.copyOf(captured.keySet());
    this.captured = copy(captured);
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
    return bytes.clone();
  }

  /// The path of every file the load read, relative to the site: the selected file, then for a
  /// manifest each tile it lists in its order.
  List<String> files() {
    return files;
  }

  /// The checked selected file and tile bytes, by path, in the order they were read.
  public Map<String, byte[]> capturedFiles() {
    return copy(captured);
  }

  /// Revalidates a selected snapshot and all its retained tiles without reading the site.
  public static Optional<SnapshotLoad> restore(String path, Map<String, byte[]> captured)
      throws EngineIoException {
    byte[] selected = captured.get(path);
    if (selected == null) return Optional.empty();
    if (path.matches("\\.ae/snapshots/[0-9a-f]{64}\\.json") && captured.size() == 1) {
      String fileName = path.substring(".ae/snapshots/".length());
      return StoreReader.readSnapshot(fileName, selected)
              instanceof Reading.Accepted<SnapshotLoad>(var load)
          ? Optional.of(load)
          : Optional.empty();
    }
    if (!path.matches("\\.ae/manifests/[0-9a-f]{64}\\.json")) return Optional.empty();
    String fileName = path.substring(".ae/manifests/".length());
    return ManifestFile.restore(fileName, captured) instanceof Outcome.Done<SnapshotLoad>(var load)
        ? Optional.of(load)
        : Optional.empty();
  }

  private static Map<String, byte[]> copy(Map<String, byte[]> source) {
    var result = new LinkedHashMap<String, byte[]>();
    source.forEach((path, bytes) -> result.put(path, bytes.clone()));
    return Collections.unmodifiableMap(result);
  }
}

package org.assemblyengine.engine.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// What an editor session keeps of the last snapshot load its reader accepted, so that a compile of
/// an unchanged snapshot does not read it again. The entry is the load and the size and
/// modification time of each file the load read, taken when the load was accepted, and it is reused
/// only while every one of those files is there with the same size and modification time. A session
/// holds one entry: a load of another file replaces it, and a selector or a load that is refused
/// leaves it alone. A snapshot store given the cache consults it for every load.
public final class SnapshotCache {
  /// The size and modification time of a file.
  private record Stamp(long size, FileTime modified) {}

  /// A load and the stamp of each file it read, by path.
  private record Entry(SnapshotLoad load, Map<String, Stamp> stamps) {}

  /// The one entry, null before the first accepted load and after one that could not be stamped.
  private @Nullable Entry entry;

  /// An empty cache.
  public SnapshotCache() {}

  /// The kept load when it was made from the file at `path` and every file it read still has its
  /// stamp, and nothing otherwise. A file that is gone, or that cannot be examined, is a stamp that
  /// changed, so the caller reads again and meets whatever refusal that read gives.
  synchronized Optional<SnapshotLoad> reuse(Path site, String path) {
    Entry kept = entry;
    if (kept == null || !kept.load().path().equals(path)) {
      return Optional.empty();
    }

    for (Map.Entry<String, Stamp> read : kept.stamps().entrySet()) {
      Optional<Stamp> now = stamp(site.resolve(read.getKey()));
      if (now.isEmpty() || !now.orElseThrow().equals(read.getValue())) {
        return Optional.empty();
      }
    }
    return Optional.of(kept.load());
  }

  /// Replaces the entry with an accepted load. A file that cannot be stamped leaves no entry, since
  /// a load that cannot be checked is never reused. The files are stamped once the load is whole.
  /// The engine writes a stored file whole under its digest name and rewrites it only with the same
  /// bytes, so only damage or a restore could change a file in the moment between its read and its
  /// stamp, and that is not noticed.
  synchronized void keep(Path site, SnapshotLoad load) {
    var stamps = new LinkedHashMap<String, Stamp>();
    for (String file : load.files()) {
      Optional<Stamp> stamp = stamp(site.resolve(file));
      if (stamp.isEmpty()) {
        entry = null;
        return;
      }
      stamps.put(file, stamp.orElseThrow());
    }
    entry = new Entry(load, stamps);
  }

  /// The size and modification time of the file, or nothing when it cannot be examined.
  private static Optional<Stamp> stamp(Path file) {
    try {
      BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
      return Optional.of(new Stamp(attributes.size(), attributes.lastModifiedTime()));
    } catch (IOException e) {
      return Optional.empty();
    }
  }
}

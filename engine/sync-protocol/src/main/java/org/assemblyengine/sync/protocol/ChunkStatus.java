package org.assemblyengine.sync.protocol;

/// Why a chunk of a snapshot holds no cells. A chunk that is `ok` is a [SnapshotChunk.Ok], so it
/// has no status here. A status's name on the wire is its name in lowercase.
public enum ChunkStatus {
  /// The chunk has no saved record.
  UNGENERATED,
  /// The chunk's saved record does not decode.
  UNREADABLE,
  /// A neighbor of the chunk is not at full status.
  UNSAFE
}

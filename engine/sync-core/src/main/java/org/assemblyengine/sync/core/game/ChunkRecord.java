package org.assemblyengine.sync.core.game;

/// What a chunk's saved record is, which is all the snapshot rules need to know about a neighbor
/// and the first thing they need to know about a chunk itself.
public enum ChunkRecord {
  /// The chunk has no saved record.
  ABSENT,
  /// A record exists but cannot be read at all.
  UNREADABLE,
  /// The record is readable and its status is below full: terrain is still to be generated.
  BELOW_FULL,
  /// The record is readable and its status is full, or the game holds the chunk at full status.
  FULL
}

package org.assemblyengine.engine.command;

/// The chunks of a stored snapshot that hold no blocks, counted by why. Their cells are unknown,
/// never air.
///
/// @param chunks the chunks of the snapshot, or of all the tiles of a tiled one
/// @param ungenerated those with no saved record
/// @param unreadable those whose saved record does not decode
/// @param unsafe those that are not fully generated, or have a neighbor that is not
public record ChunkGaps(long chunks, long ungenerated, long unreadable, long unsafe) {
  /// The chunks that hold no blocks.
  public long missing() {
    return ungenerated + unreadable + unsafe;
  }
}

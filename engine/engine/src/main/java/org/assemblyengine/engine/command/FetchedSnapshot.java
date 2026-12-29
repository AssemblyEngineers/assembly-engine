package org.assemblyengine.engine.command;

/// What a fetch of a snapshot stored.
///
/// @param path the stored snapshot or manifest, relative to the site
/// @param gaps its chunks that hold no blocks, counted from the tiles the fetch holds: reading the
///   store again to count them could fail a fetch that has already stored
public record FetchedSnapshot(String path, ChunkGaps gaps) {}

package org.assemblyengine.engine.command;

/// A tile of a tiled fetch that is now in the store, either stored from the stream or found there
/// from an earlier fetch. The tiles come in key order within each of the two groups, the reused
/// ones first.
///
/// @param tile the box of the tile
/// @param path the tile's stored file, relative to the site
/// @param done how many tiles are in the store now, this one included
/// @param total how many tiles the fetch is of
/// @param reused whether the tile was already there and the fetch did not ask for it
public record TileProgress(Region tile, String path, int done, int total, boolean reused) {}

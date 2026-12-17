package org.assemblyengine.engine.command;

import java.util.List;

/// What a tiled fetch asks for: the regions of one dimension, cut into tiles, and whether to ask
/// only for the tiles an earlier fetch of the same tiles did not store.
///
/// @param dimension the dimension's resource location
/// @param regions the regions to fetch, in the order the command line gave them
/// @param resume whether to leave out the tiles the journal of this fetch lists as stored
public record TileFetch(String dimension, List<Region> regions, boolean resume) {
  /// Copies the regions.
  public TileFetch {
    regions = List.copyOf(regions);
  }
}

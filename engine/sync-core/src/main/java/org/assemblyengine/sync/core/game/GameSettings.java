package org.assemblyengine.sync.core.game;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.protocol.ChunkPos;

/// The settings that the game owns: the other two settings the mod reports come from
/// [org.assemblyengine.sync.core.SyncConfig].
///
/// @param randomTickSpeed the `randomTickSpeed` game rule
/// @param tileDrops the `doTileDrops` game rule
/// @param forceloaded the forceloaded chunks of each dimension that has any, in any order
/// @param saving whether the server writes chunks to disk, false after `save-off`
public record GameSettings(
    long randomTickSpeed,
    boolean tileDrops,
    Map<String, List<ChunkPos>> forceloaded,
    boolean saving) {
  /// Takes a copy of the forceloaded chunks, keeping the order the game gave the dimensions in.
  public GameSettings {
    var copy = new LinkedHashMap<String, List<ChunkPos>>();
    for (var entry : forceloaded.entrySet()) {
      copy.put(entry.getKey(), List.copyOf(entry.getValue()));
    }
    forceloaded = Collections.unmodifiableMap(new LinkedHashMap<>(copy));
  }
}

package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Optional;

/// What an asset archive build is asked to merge, each path as the command line gave it. A relative
/// path is relative to the working directory.
///
/// @param game the game version the client jar is of
/// @param client the path of the client jar
/// @param mods the path of the folder whose jars are read as mods, when the line gave one
/// @param packs the paths of the resource packs, in the order of the command line
/// @param out the path of the archive to write
public record AssetsRequest(
    String game, String client, Optional<String> mods, List<String> packs, String out) {
  /// Copies the packs.
  public AssetsRequest {
    packs = List.copyOf(packs);
  }
}

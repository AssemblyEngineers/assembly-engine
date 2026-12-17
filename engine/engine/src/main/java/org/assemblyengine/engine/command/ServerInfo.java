package org.assemblyengine.engine.command;

import java.util.List;

/// What `ae info` prints of a server's info: the game, the mod and the protocol it reports and its
/// dimensions, in the order of the info, which the protocol makes ascending by id. The rest of the
/// info is left out.
///
/// @param game the game version
/// @param mod the sync mod's version
/// @param protocol the protocol version the mod serves
/// @param dimensions every dimension of the server, at least one
public record ServerInfo(String game, String mod, String protocol, List<Dimension> dimensions) {
  /// Copies the dimensions.
  public ServerInfo {
    dimensions = List.copyOf(dimensions);
  }

  /// A dimension of the server.
  ///
  /// @param id the dimension's resource location
  /// @param minY the lowest y a cell can have
  /// @param height the count of y layers
  public record Dimension(String id, long minY, long height) {}
}

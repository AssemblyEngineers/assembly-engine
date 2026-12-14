package org.assemblyengine.sync.protocol;

/// Where a refusal or failure arose: a cell, a chunk, a member of the request body or a request
/// parameter.
public sealed interface Place permits Place.AtCell, Place.InChunk, Place.Member, Place.Parameter {
  /// A cell of the request.
  ///
  /// @param cell the cell's position
  record AtCell(Position cell) implements Place {}

  /// A chunk.
  ///
  /// @param chunk the chunk's position
  record InChunk(ChunkPos chunk) implements Place {}

  /// A member of the request body.
  ///
  /// @param member a JSON Pointer (RFC 6901) into the request body
  record Member(String member) implements Place {}

  /// A request parameter.
  ///
  /// @param parameter the parameter's name, which is not empty
  record Parameter(String parameter) implements Place {
    /// Refuses an empty name.
    public Parameter {
      Rules.nonEmpty(parameter, "/parameter");
    }
  }
}

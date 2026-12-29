package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;

/// The captured design available to a tool at the opening of a session.
///
/// @param peers a non-null optional, empty when the capture cannot supply a complete peer view
/// @since 0.2.18
public record ToolView(Optional<ToolPeers> peers) {
  /// The view always distinguishes an unavailable capture from an empty answer.
  public ToolView {
    Objects.requireNonNull(peers, "peers");
  }
}

package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;

/// The edits a session would commit, at most one of each member, so no edit depends on the order of
/// the list.
///
/// @param edits the edits, each of another member
public record Proposal(List<Edit> edits) {
  /// Copies the edits.
  ///
  /// @throws NullPointerException when the list is null or holds null
  /// @throws IllegalArgumentException when two edits are of one member
  public Proposal {
    edits = List.copyOf(Objects.requireNonNull(edits, "a proposal needs its edits"));
    Checks.edits(edits, "a proposal");
  }
}

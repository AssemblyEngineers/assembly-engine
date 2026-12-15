package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;

/// The member values a session proposes for its element. For an existing element, omitted members
/// keep their current values. The engine checks each proposed value against the kind's declaration
/// before returning a document edit to the client.
///
/// @param edits the proposed values, at most one per member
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

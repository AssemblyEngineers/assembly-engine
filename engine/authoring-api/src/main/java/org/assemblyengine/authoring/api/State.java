package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;

/// What a session holds at one moment: each point of each handle, and the edits it would commit.
///
/// @param handles the points, at most one of each handle and index
/// @param proposal the edits the session would commit now
public record State(List<HandlePoint> handles, Proposal proposal, List<OverlayMark> overlay) {
  /// Creates a state without drawing marks.
  public State(List<HandlePoint> handles, Proposal proposal) {
    this(handles, proposal, List.of());
  }

  /// Copies the points and checks the parts.
  ///
  /// @throws NullPointerException when a part is null or the list holds null
  /// @throws IllegalArgumentException when two points have one handle and index
  public State {
    handles = List.copyOf(Objects.requireNonNull(handles, "a state needs its points"));
    Objects.requireNonNull(proposal, "a state needs its proposal");
    overlay = List.copyOf(overlay);
    Checks.distinct(
        handles,
        point -> point.handle().text() + " " + point.index(),
        "a state has the point of handle and index ");
  }
}

package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;

/// An immutable view of the session after it opens or accepts input.
///
/// The engine checks that every point belongs to a declared handle and each handle's indexes run
/// from zero without gaps. It reports points in handle declaration order, then index order.
///
/// @param handles the complete set of current points, each handle and index pair once
/// @param proposal the full edit the session would commit now
/// @param overlay the preview marks in drawing order, or an empty list to clear the overlay
public record State(List<HandlePoint> handles, Proposal proposal, List<OverlayMark> overlay) {
  /// Creates a state with an empty overlay.
  ///
  /// @param handles the complete set of current points, each handle and index pair once
  /// @param proposal the full edit the session would commit now
  /// @throws NullPointerException when an argument or a point is null
  /// @throws IllegalArgumentException when two points share a handle and index
  public State(List<HandlePoint> handles, Proposal proposal) {
    this(handles, proposal, List.of());
  }

  /// Copies the points and marks in input order.
  ///
  /// @throws NullPointerException when a component or a list entry is null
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

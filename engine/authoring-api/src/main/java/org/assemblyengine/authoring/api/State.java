package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;

/// An immutable view of the session after it opens or accepts input.
///
/// The engine checks that every point belongs to a declared handle and each handle's indexes run
/// from zero without gaps. It reports points in handle declaration order, then index order. It
/// checks that every line belongs to a declared range, and reports lines in range declaration
/// order.
///
/// @param handles the complete set of current points, each handle and index pair once
/// @param proposal the full edit the session would commit now
/// @param overlay the preview marks in drawing order, or an empty list to clear the overlay
/// @param lines every line that the ranges have now, at most one for each range, or an empty list
///   when there is none
public record State(
    List<HandlePoint> handles,
    Proposal proposal,
    List<OverlayMark> overlay,
    List<RangeLine> lines) {
  /// Creates a state with an empty overlay and no range lines.
  ///
  /// @param handles the complete set of current points, each handle and index pair once
  /// @param proposal the full edit the session would commit now
  /// @throws NullPointerException when an argument or a point is null
  /// @throws IllegalArgumentException when two points share a handle and index
  public State(List<HandlePoint> handles, Proposal proposal) {
    this(handles, proposal, List.of());
  }

  /// Creates a state with no range lines.
  ///
  /// @param handles the complete set of current points, each handle and index pair once
  /// @param proposal the full edit the session would commit now
  /// @param overlay the preview marks in drawing order, or an empty list to clear the overlay
  /// @throws NullPointerException when an argument or a list entry is null
  /// @throws IllegalArgumentException when two points share a handle and index
  public State(List<HandlePoint> handles, Proposal proposal, List<OverlayMark> overlay) {
    this(handles, proposal, overlay, List.of());
  }

  /// Copies the points, marks and lines in input order.
  ///
  /// @throws NullPointerException when a component or a list entry is null
  /// @throws IllegalArgumentException when two points have one handle and index, two lines have one
  ///   range, or the lines have more than [RangeLine#MAX_CELLS] cells together
  /// @since 0.2.5
  public State {
    handles = List.copyOf(Objects.requireNonNull(handles, "a state needs its points"));
    Objects.requireNonNull(proposal, "a state needs its proposal");
    overlay = List.copyOf(overlay);
    lines = List.copyOf(Objects.requireNonNull(lines, "a state needs its range lines"));
    Checks.distinct(
        handles,
        point -> point.handle().text() + " " + point.index(),
        "a state has the point of handle and index ");

    long cells = lines.stream().mapToLong(line -> line.cells().size()).sum();
    if (cells > RangeLine.MAX_CELLS) {
      throw new IllegalArgumentException(
          "the lines of a state have at most " + RangeLine.MAX_CELLS + " cells, not " + cells);
    }
    Checks.distinct(lines, line -> line.range().text(), "a state has the line of range ");
  }
}

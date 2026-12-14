package org.assemblyengine.authoring.api;

import java.util.List;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;

/// A tool's hold on one element while the user edits it. The worker calls one method at a time, and
/// nothing of a session after its `commit`, its `cancel` or a call that throws.
public interface Session {
  /// Each point of each handle with its position and range, and the edits the session would commit
  /// now.
  State state();

  /// Moves one point and gives the state after it.
  ///
  /// @param index the point's index within its handle, from 0
  /// @param to where the point goes, snapped and held within its range already
  State move(Name handle, int index, Point to);

  /// Adds a point to a handle at an index and gives the state after it.
  ///
  /// @param index where the point goes among the handle's points, from 0
  /// @param at where the new point is
  State insert(Name handle, int index, Point at);

  /// Takes a point away from a handle and gives the state after it.
  ///
  /// @param index the point's index within its handle, from 0
  State remove(Name handle, int index);

  /// Replaces an ordered selection, or refuses it without changing the session.
  default State pick(Name pick, List<Name> elements) {
    throw new ToolInputRefused();
  }

  /// Replaces an exact numeric interval, or refuses it without changing the session.
  default State range(Name range, Rational from, Rational to) {
    throw new ToolInputRefused();
  }

  /// Accepts one completed gesture in cell coordinates, or refuses it without changing the session.
  default State gesture(GestureInput input) {
    throw new ToolInputRefused();
  }

  /// Ends the session and gives the edits it commits.
  Proposal commit();

  /// Ends the session and drops what it would commit.
  void cancel();
}

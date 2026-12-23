package org.assemblyengine.authoring.api;

import java.util.List;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;

/// The in-progress edit of one existing or new element.
///
/// The engine uses the captured declarations and element values from the start of the session.
/// Changing the target file's contents can prevent further edits and cause a commit request to
/// close the session before it calls [#commit()].
///
/// The engine calls [#state()] after the tool opens the session, then calls one method at a time.
/// Each successful input returns the full new state. [ToolInputRefused] from a pick, range or
/// gesture leaves the previous state in effect. Other callback failures and invalid states or
/// proposals end the session. A session receives no further calls after it ends, and failure does
/// not trigger [#cancel()].
///
/// When the numbers of a range are stations along something, such as a road, a state can give the
/// cell of each station as a [RangeLine]. The client turns a place into a station from it and sends
/// that to [#range]. The engine does not compare the numbers with the line, so the session accepts
/// or refuses a station past an end or between two stations.
public interface Session {
  /// Reports the session's current edit without changing it.
  ///
  /// @return the complete state, including the current proposal, any drawing marks and any range
  ///   lines
  State state();

  /// Moves an existing point. The engine keeps fixed axes at their current coordinates and snaps
  /// each movable axis before clamping it to the point's range, if present. Pending moves of the
  /// same point can be coalesced, so the input is an absolute position.
  ///
  /// @param handle the declared handle that owns the point
  /// @param index the zero-based index in the current state
  /// @param to the resulting absolute position in thousandths of a block
  /// @return the updated state, with the proposal reflecting the move
  State move(Name handle, int index, Point to);

  /// Inserts a point. The engine snaps its movable axes and passes its fixed coordinates as
  /// supplied. The session can impose additional constraints on the new point.
  ///
  /// @param handle the declared handle that receives the point
  /// @param index the zero-based insertion index, equal to the current count for an append
  /// @param at the new absolute position in thousandths of a block
  /// @return the updated state, with contiguous indexes on the handle
  State insert(Name handle, int index, Point at);

  /// Removes an existing point.
  ///
  /// @param handle the declared handle that owns the point
  /// @param index the zero-based index in the current state
  /// @return the updated state, with contiguous indexes on the handle
  State remove(Name handle, int index);

  /// Replaces the entire selection for a declared pick. The engine validates the count, unique
  /// names and accepted kinds against the captured site. The default always refuses.
  ///
  /// @param pick the declared selection to replace
  /// @param elements the unmodifiable list of element names in selection order, empty to clear a
  ///   pick that allows zero elements
  /// @return the updated state if the input is accepted
  /// @throws ToolInputRefused to refuse the input before changing session state
  default State pick(Name pick, List<Name> elements) {
    throw new ToolInputRefused();
  }

  /// Replaces the interval for a declared numeric input. The engine supplies reduced exact
  /// endpoints in ascending order, with equality allowed. The default always refuses.
  ///
  /// @param range the declared numeric input to replace
  /// @param from the lower endpoint
  /// @param to the upper endpoint
  /// @return the updated state if the input is accepted
  /// @throws ToolInputRefused to refuse the input before changing session state
  default State range(Name range, Rational from, Rational to) {
    throw new ToolInputRefused();
  }

  /// Accepts one completed gesture. The engine checks its shape and point count against the tool's
  /// declaration before calling. The default always refuses.
  ///
  /// @param input the collected corners or vertices in absolute whole-cell coordinates
  /// @return the updated state and proposal for preview
  /// @throws ToolInputRefused to refuse the input before changing session state
  default State gesture(GestureInput input) {
    throw new ToolInputRefused();
  }

  /// Ends the session and submits its edit for the engine to validate and return to the client.
  ///
  /// @return the final proposal for the session's element
  Proposal commit();

  /// Ends the session and discards its pending edit.
  void cancel();
}

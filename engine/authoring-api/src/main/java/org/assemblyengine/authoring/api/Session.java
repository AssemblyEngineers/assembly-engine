package org.assemblyengine.authoring.api;

import java.util.List;
import org.assemblyengine.extension.api.Element;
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
/// gesture or preview leaves the previous state in effect. Other callback failures and invalid
/// states or proposals end the session. A session receives no further calls after it ends, and
/// failure does not trigger [#cancel()].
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

  /// Replaces the entire selection for a declared pick by the names of the elements. The engine
  /// validates the count, unique names and accepted kinds against the captured assembly. The
  /// default always refuses.
  ///
  /// The engine calls [#pickElements], whose default calls this method. It calls this method itself
  /// instead when it cannot hand over one of the picked elements, for the reasons given there. A
  /// session that needs the elements overrides [#pickElements], and may override this method too to
  /// refuse such a selection with a text of its own.
  ///
  /// @param pick the declared selection to replace
  /// @param elements the unmodifiable list of element names in selection order, empty to clear a
  ///   pick that allows zero elements
  /// @return the updated state if the input is accepted
  /// @throws ToolInputRefused to refuse the input before changing session state
  default State pick(Name pick, List<Name> elements) {
    throw new ToolInputRefused();
  }

  /// Replaces the entire selection for a declared pick by the elements themselves, after the same
  /// checks as [#pick]. Each element is what [Tool#begin] gives for an edited element: its members,
  /// its defaults and its data files. An element that one of them names is only a name, and reads
  /// of its features and facets throw [IllegalStateException]. The default calls [#pick] with the
  /// names.
  ///
  /// The elements are from the last compile that bound when the session began, which the session
  /// keeps. That compile can be older than the text of an element's file: a change that is not
  /// compiled yet, or that does not bind, is not seen, and neither is a change made while the
  /// session is open. Only the session's own file is compared with that compile, when the session
  /// opens, at each change and at commit, so a commit does not check the files of the picked
  /// elements.
  ///
  /// The engine does not call this method when it cannot hand over one of the picked elements:
  ///
  /// - the captured assembly holds no authoring data, as after a finding that keeps the whole
  ///   assembly from lowering such as a box outside the bounds
  /// - an element is of a kind of the kernel, such as `cells`
  /// - a finding on an element leaves it incomplete, as when its kind reads the digest of the
  ///   element that a member names and the member names one that has no digest, such as a `cells`
  ///   element
  ///
  /// It calls [#pick] with the names then, so a session that overrides only this method refuses
  /// that selection through the default [#pick] and keeps its state. It may override [#pick] to
  /// refuse with a text of its own.
  ///
  /// @param pick the declared selection to replace
  /// @param elements the unmodifiable list of elements in selection order, empty to clear a pick
  ///   that allows zero elements
  /// @return the updated state if the input is accepted
  /// @throws ToolInputRefused to refuse the input before changing session state
  /// @since 0.2.7
  default State pickElements(Name pick, List<Element> elements) {
    return pick(pick, elements.stream().map(Element::name).toList());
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

  /// Draws a draft for a [SequencePreviewTool] using this session's opening capture. Leave the
  /// session unchanged, including the proposal, selections, handles and earlier height choices. The
  /// default refuses. A preview can include a tentative point and can fall below the declaration's
  /// minimum.
  ///
  /// @param input one through the declared maximum of absolute whole-cell vertices in order
  /// @param explicitHeights immutable, strictly increasing zero-based indexes of vertices whose Y
  ///   was chosen explicitly, including choices equal to the automatic height
  /// @return the marks and optional explanation for this draft
  /// @throws ToolInputRefused to refuse the draft without changing the session
  /// @since 0.2.19
  default SequencePreview preview(SequenceInput input, List<Integer> explicitHeights) {
    throw new ToolInputRefused();
  }

  /// Accepts a completed sequence for a [SequencePreviewTool]. Keep the explicit choices with their
  /// vertices until those vertices move or are removed. The default delegates to
  /// [#gesture(GestureInput)].
  ///
  /// @param input the placed vertices in order, within the declared count bounds
  /// @param explicitHeights immutable, strictly increasing zero-based indexes of vertices whose Y
  ///   was chosen explicitly, empty when all heights are automatic
  /// @return the updated state and proposal
  /// @throws ToolInputRefused to refuse before changing the session
  /// @since 0.2.19
  default State gesture(SequenceInput input, List<Integer> explicitHeights) {
    return gesture(input);
  }

  /// Ends the session and submits its edit for the engine to validate and return to the client.
  ///
  /// @return the final proposal for the session's element
  Proposal commit();

  /// Ends the session and discards its pending edit.
  void cancel();
}

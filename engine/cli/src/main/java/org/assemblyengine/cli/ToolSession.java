package org.assemblyengine.cli;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.Catalog;
import org.assemblyengine.authoring.OfferedTool;
import org.assemblyengine.authoring.Sessions;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.RangeLine;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.SequencePreviewTool;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolView;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// Dispatches validated calls to one loaded tool and retains its latest successful state.
final class ToolSession {
  private final OfferedTool tool;
  private final Sessions sessions;
  private final ToolView view;
  private List<HandlePoint> points = List.of();
  // The lines of the last state whose message was sent, which are the ones the client has.
  private List<RangeLine> given = List.of();

  ToolSession(Catalog catalog, OfferedTool tool) {
    this(catalog, tool, new ToolView(Optional.empty()));
  }

  ToolSession(Catalog catalog, OfferedTool tool, ToolView view) {
    this.tool = tool;
    this.view = view;
    sessions = new Sessions(catalog);
  }

  /// Opens the selected captured element and records its initial state.
  Sessions.Answer begin(Element element) {
    return remember(sessions.begin(tool, element, view));
  }

  /// Opens a new element and records its initial state.
  Sessions.Answer scratch(Name kind, Name name) {
    return remember(sessions.scratch(tool, kind, name, view));
  }

  /// The lines that the message of this state has to have: all of them, in the order of the
  /// declared ranges, when they differ from the ones given last, and empty when they do not.
  Optional<List<RangeLine>> changedLines(State state) {
    List<RangeLine> lines = ToolState.ordered(tool.declaration().ranges(), state);
    return lines.equals(given) ? Optional.empty() : Optional.of(lines);
  }

  /// Records a state's lines as the client's. It is called once the state's message is sent, so
  /// that a state that reaches no client does not count.
  void gave(State state) {
    given = ToolState.ordered(tool.declaration().ranges(), state);
  }

  /// Whether a declared handle admits this index in its current state.
  boolean valid(String name, long index, PointOperation operation) {
    boolean declared =
        tool.declaration().handles().stream().anyMatch(handle -> handle.name().text().equals(name));
    long count = points.stream().filter(point -> point.handle().text().equals(name)).count();
    return declared
        && index >= 0
        && (operation == PointOperation.INSERT ? index <= count : index < count);
  }

  /// Insertion may name the position immediately after the last existing point.
  enum PointOperation {
    INSERT,
    EXISTING
  }

  /// Calls a move after applying the current point's constraints.
  Optional<Sessions.Answer> move(Name name, int index, Point requested) {
    Handle handle =
        tool.declaration().handles().stream()
            .filter(candidate -> candidate.name().equals(name))
            .findFirst()
            .orElseThrow();
    HandlePoint point =
        points.stream()
            .filter(candidate -> candidate.handle().equals(name) && candidate.index() == index)
            .findFirst()
            .orElseThrow();
    return ToolMotion.move(handle, point, requested)
        .map(position -> remember(sessions.move(name, index, position)));
  }

  /// Calls insert with snapped movable coordinates and retains the returned state.
  Sessions.Answer insert(Name name, int index, Point position) {
    Handle handle =
        tool.declaration().handles().stream()
            .filter(candidate -> candidate.name().equals(name))
            .findFirst()
            .orElseThrow();
    return remember(sessions.insert(name, index, ToolMotion.insert(handle, position)));
  }

  /// Calls remove and retains the returned state.
  Sessions.Answer remove(Name name, int index) {
    return remember(sessions.remove(name, index));
  }

  /// Calls commit once and forgets the state.
  Sessions.Answer commit() {
    points = List.of();
    return sessions.commit();
  }

  /// Calls cancel once and forgets the state.
  Sessions.Answer cancel() {
    points = List.of();
    return sessions.cancel();
  }

  /// Calls one validated input without publishing its selection or numeric value yet.
  Sessions.Answer input(ToolInputs.Checked input) {
    return remember(
        switch (input) {
          case ToolInputs.Checked.Selection selection -> pick(selection);
          case ToolInputs.Checked.Range range ->
              sessions.range(
                  new Name(range.name()),
                  ToolInputs.rational(range.value().from()),
                  ToolInputs.rational(range.value().to()));
          case ToolInputs.Checked.Placement placement -> gesture(placement.request());
          case ToolInputs.Checked.Refused _ ->
              throw new IllegalArgumentException("a refused input has no callback");
        });
  }

  /// Only opted-in sequences use the height-aware overload, even when the list is empty.
  private Sessions.Answer gesture(ToolRequest.Gesture request) {
    if (tool.declaration().tool() instanceof SequencePreviewTool
        && request.input() instanceof SequenceInput sequence) {
      return sessions.gesture(sequence, request.explicitHeights());
    }
    return sessions.gesture(request.input());
  }

  /// A draft never updates the session's remembered handles or the lines last given to a client.
  Sessions.Answer preview(ToolRequest.Gesture request) {
    return sessions.preview((SequenceInput) request.input(), request.explicitHeights());
  }

  /// Gives the elements to the session, or their names alone when not all of them can be given, so
  /// that a session which reads no element takes every selection.
  private Sessions.Answer pick(ToolInputs.Checked.Selection selection) {
    Name name = new Name(selection.name());
    return selection
        .elements()
        .map(elements -> sessions.pickElements(name, elements))
        .orElseGet(() -> sessions.pick(name, selection.names()));
  }

  /// Retains a valid state and forgets it when the callback ends the session.
  private Sessions.Answer remember(Sessions.Answer answer) {
    if (answer instanceof Sessions.Answer.Stated stated) {
      points = stated.state().handles();
    } else if (!(answer instanceof Sessions.Answer.Refused)
        && !(answer instanceof Sessions.Answer.InputRefused)) {
      points = List.of();
    }
    return answer;
  }
}

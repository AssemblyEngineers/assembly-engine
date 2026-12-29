package org.assemblyengine.authoring;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import org.assemblyengine.authoring.api.GestureInput;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.SequencePreview;
import org.assemblyengine.authoring.api.SequencePreviewSession;
import org.assemblyengine.authoring.api.SequencePreviewTool;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.authoring.api.ToolRange;
import org.assemblyengine.authoring.api.ToolView;
import org.assemblyengine.authoring.kernel.KernelInputRefused;
import org.assemblyengine.authoring.kernel.KernelTool;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.jspecify.annotations.Nullable;

/// The worker's one tool session at a time, and the order in which it calls a session's methods.
///
/// A session's calls are one `begin` or `scratch` with its `state`, any number of point, pick,
/// range and gesture calls in the order the requests arrive, and at most one `commit` or `cancel`.
/// A request the session's state cannot take is refused and calls no code of the part: a begin or a
/// scratch while a session is open, and any other request while none is. A call that throws ends
/// its session, and so does a state with a point of a handle the tool does not declare, whose
/// points of a handle do not have the indexes from 0 up without a gap, or with a line of a range
/// the tool does not declare. Nothing of a session is called after it ends.
public final class Sessions {
  private final Catalog catalog;
  // The open session, read and written only by the worker's one thread that serves requests.
  private @Nullable Open open;

  /// The open session and the tool and part it belongs to.
  private record Open(OfferedTool tool, Session session) {}

  /// What a request gave.
  public sealed interface Answer {
    /// The request was refused in the session's state, and no code of the part was called.
    record Refused() implements Answer {}

    /// An input callback refused without ending the session.
    ///
    /// @param text the reason the part gave, if it gave one
    record InputRefused(Optional<String> text) implements Answer {
      /// Checks the text.
      public InputRefused {
        Objects.requireNonNull(text, "a refusal's text is optional, not null");
      }
    }

    /// A draft drawing that leaves the session's state in effect.
    record Previewed(SequencePreview preview) implements Answer {}

    /// The session is open and in this state.
    ///
    /// @param state its points and the edits it would commit now
    record Stated(State state) implements Answer {
      /// Checks the state.
      public Stated {
        Objects.requireNonNull(state, "a stated session needs its state");
      }
    }

    /// The session committed and ended.
    ///
    /// @param proposal the edits it commits
    record Committed(Proposal proposal) implements Answer {
      /// Checks the proposal.
      public Committed {
        Objects.requireNonNull(proposal, "a committed session needs its proposal");
      }
    }

    /// The session was cancelled and ended.
    record Cancelled() implements Answer {}

    /// A call of the session threw, or gave nothing where a session, a state or a proposal was due,
    /// and the session ended.
    ///
    /// @param thrown what it threw, or a [NullPointerException] naming what it did not give
    record Threw(Throwable thrown) implements Answer {
      /// Checks the throwable.
      public Threw {
        Objects.requireNonNull(thrown, "a call that threw needs what it threw");
      }
    }

    /// A call gave a state the tool's declaration cannot have, and the session ended.
    ///
    /// @param fault what is wrong with the state
    record Faulted(Fault fault) implements Answer {
      /// Checks the fault.
      public Faulted {
        Objects.requireNonNull(fault, "a faulted session needs its fault");
      }
    }
  }

  /// What is wrong with a state a tool gave.
  public enum Fault {
    /// A point of a handle the tool does not declare.
    UNKNOWN_HANDLE,
    /// A handle whose points do not have the indexes from 0 up without a gap.
    INDEX_GAP,
    /// A line of a range the tool does not declare.
    UNDECLARED_RANGE
  }

  /// The sessions of a worker's loaded parts, with none open.
  public Sessions(Catalog catalog) {
    this.catalog = catalog;
  }

  /// Whether a session is open.
  public boolean open() {
    return open != null;
  }

  /// Opens a session on an element a design file holds, and gives its state.
  public Answer begin(OfferedTool tool, Element element) {
    return begin(tool, element, new ToolView(Optional.empty()));
  }

  /// Opens the edit with the peer view of its retained binding, when available.
  public Answer begin(OfferedTool tool, Element element, ToolView view) {
    return opened(tool, () -> tool.declaration().tool().begin(element, view));
  }

  /// Opens a session on a new element of a kind and a name that no file holds, and gives its state.
  public Answer scratch(OfferedTool tool, Name kind, Name element) {
    return scratch(tool, kind, element, new ToolView(Optional.empty()));
  }

  /// Opens the new edit with the peer view of its retained binding, when available.
  public Answer scratch(OfferedTool tool, Name kind, Name element, ToolView view) {
    return opened(tool, () -> tool.declaration().tool().scratch(kind, element, view));
  }

  /// Moves one point of the open session and gives its state after it.
  public Answer move(Name handle, int index, Point to) {
    return stated(session -> session.move(handle, index, to));
  }

  /// Adds a point to a handle of the open session and gives its state after it.
  public Answer insert(Name handle, int index, Point at) {
    return stated(session -> session.insert(handle, index, at));
  }

  /// Takes a point away from a handle of the open session and gives its state after it.
  public Answer remove(Name handle, int index) {
    return stated(session -> session.remove(handle, index));
  }

  /// Supplies an immutable ordered selection to the open session by name, for a selection with an
  /// element that cannot be handed over.
  public Answer pick(Name pick, List<Name> elements) {
    List<Name> selection = List.copyOf(elements);
    return input(session -> session.pick(pick, selection));
  }

  /// Supplies an immutable ordered selection to the open session with its elements.
  public Answer pickElements(Name pick, List<Element> elements) {
    List<Element> selection = List.copyOf(elements);
    return input(session -> session.pickElements(pick, selection));
  }

  /// Supplies reduced exact endpoints to the open session.
  public Answer range(Name range, Rational from, Rational to) {
    return input(session -> session.range(range, from, to));
  }

  /// Supplies the complete, validated gesture to the open session.
  public Answer gesture(GestureInput gesture) {
    return input(session -> session.gesture(gesture));
  }

  /// Submits the complete sequence with its validated explicit height choices.
  public Answer gesture(SequenceInput sequence, List<Integer> explicitHeights) {
    return input(session -> session.gesture(sequence, explicitHeights));
  }

  /// Uses the same open session without requesting or publishing a new state.
  public Answer preview(SequenceInput sequence, List<Integer> explicitHeights) {
    Open current = open;
    if (current == null) {
      return new Answer.Refused();
    }
    var answer = call(current.tool(), () -> current.session().preview(sequence, explicitHeights));
    return switch (answer) {
      case Calls.Called.Gave<SequencePreview>(SequencePreview preview) ->
          new Answer.Previewed(preview);
      case Calls.Called.Threw<SequencePreview>(ToolInputRefused refusal) ->
          new Answer.InputRefused(refusal.text());
      case Calls.Called.GaveNull<SequencePreview> _ -> {
        open = null;
        yield nothing("sequence preview");
      }
      case Calls.Called.Threw<SequencePreview>(Throwable thrown) -> {
        open = null;
        yield new Answer.Threw(thrown);
      }
    };
  }

  /// Keeps the session only for the explicit ordinary input refusal.
  private Answer input(Change change) {
    Open current = open;
    Answer answer = stated(change);
    if (answer instanceof Answer.Threw(ToolInputRefused refusal)) {
      open = current;
      return new Answer.InputRefused(refusal.text());
    }
    return answer;
  }

  /// Ends the open session with its commit, and gives the edits it commits.
  public Answer commit() {
    Open current = open;
    if (current == null) {
      return new Answer.Refused();
    }
    open = null;
    return switch (call(current.tool(), current.session()::commit)) {
      case Calls.Called.Gave<Proposal>(Proposal proposal) -> new Answer.Committed(proposal);
      case Calls.Called.GaveNull<Proposal> _ -> nothing("proposal");
      case Calls.Called.Threw<Proposal>(Throwable thrown) -> new Answer.Threw(thrown);
    };
  }

  /// Ends the open session with its cancel.
  public Answer cancel() {
    Open current = open;
    if (current == null) {
      return new Answer.Refused();
    }
    open = null;
    return switch (call(
        current.tool(),
        () -> {
          current.session().cancel();
          return Boolean.TRUE;
        })) {
      case Calls.Called.Gave<Boolean> _, Calls.Called.GaveNull<Boolean> _ -> new Answer.Cancelled();
      case Calls.Called.Threw<Boolean>(Throwable thrown) -> new Answer.Threw(thrown);
    };
  }

  /// A call that changes the open session's state.
  private interface Change {
    /// Calls the change on the session and gives the state it returns.
    State on(Session session);
  }

  /// Opens a session with the tool's call and then calls its `state`, refusing while one is open.
  private Answer opened(OfferedTool tool, Callable<Session> begin) {
    if (open != null) {
      return new Answer.Refused();
    }
    return switch (call(tool, begin)) {
      case Calls.Called.Gave<Session>(Session session) -> {
        if (tool.declaration().tool() instanceof SequencePreviewTool
            && !(session instanceof SequencePreviewSession)) {
          yield new Answer.Threw(
              new IllegalStateException(
                  "a sequence preview tool must open a sequence preview session"));
        }
        open = new Open(tool, session);
        yield stated(Session::state);
      }
      case Calls.Called.GaveNull<Session> _ -> nothing("session");
      case Calls.Called.Threw<Session>(KernelInputRefused _)
          when tool.declaration().tool() instanceof KernelTool ->
          new Answer.Refused();
      case Calls.Called.Threw<Session>(Throwable thrown) -> new Answer.Threw(thrown);
    };
  }

  /// Calls a change of the open session and judges the state it gives, ending the session when the
  /// call fails or the state is one the tool's handles cannot have.
  private Answer stated(Change change) {
    Open current = open;
    if (current == null) {
      return new Answer.Refused();
    }
    Answer answer =
        switch (call(current.tool(), () -> change.on(current.session()))) {
          case Calls.Called.Gave<State>(State state) ->
              fault(current.tool(), state)
                  .<Answer>map(Answer.Faulted::new)
                  .orElseGet(() -> new Answer.Stated(state));
          case Calls.Called.GaveNull<State> _ -> nothing("state");
          case Calls.Called.Threw<State>(KernelInputRefused _)
              when current.tool().declaration().tool() instanceof KernelTool ->
              new Answer.Refused();
          case Calls.Called.Threw<State>(Throwable thrown) -> new Answer.Threw(thrown);
        };
    if (!(answer instanceof Answer.Stated) && !(answer instanceof Answer.Refused)) {
      open = null;
    }
    return answer;
  }

  /// What is wrong with a state for the tool's declaration, if anything: a point of an undeclared
  /// handle first, then a handle whose indexes are not those from 0 up, then a line of an
  /// undeclared range.
  static Optional<Fault> fault(OfferedTool tool, State state) {
    List<Name> declared = tool.declaration().handles().stream().map(Handle::name).toList();
    if (state.handles().stream().anyMatch(point -> !declared.contains(point.handle()))) {
      return Optional.of(Fault.UNKNOWN_HANDLE);
    }

    SortedMap<String, TreeSet<Integer>> indexes = new TreeMap<>(CodePointOrder.INSTANCE);
    for (HandlePoint point : state.handles()) {
      indexes.computeIfAbsent(point.handle().text(), _ -> new TreeSet<>()).add(point.index());
    }
    // The record refuses one index twice, so a handle's indexes are those from 0 up exactly when
    // the greatest is one less than their count.
    if (indexes.values().stream().anyMatch(held -> held.last() != held.size() - 1)) {
      return Optional.of(Fault.INDEX_GAP);
    }

    List<Name> ranges = tool.declaration().ranges().stream().map(ToolRange::name).toList();
    boolean undeclared = state.lines().stream().anyMatch(line -> !ranges.contains(line.range()));
    return undeclared ? Optional.of(Fault.UNDECLARED_RANGE) : Optional.empty();
  }

  private <T> Calls.Called<T> call(OfferedTool tool, Callable<T> call) {
    return catalog.calls().call(catalog.loader(tool.component()), call);
  }

  /// The answer to a call that gave null where a value was due, which ends its session as a throw
  /// does.
  private static Answer nothing(String what) {
    return new Answer.Threw(new NullPointerException("the tool gave no " + what));
  }
}

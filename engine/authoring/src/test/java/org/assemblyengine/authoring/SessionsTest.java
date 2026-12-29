package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.RangeLine;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequencePreviewTool;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolRange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.PartClasses;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins the worker's sessions where the session cases of the fixtures do not reach: what a tool's
/// calls carry through, a tool that gives null, the order of the two state faults, and a declared
/// handle with no point.
class SessionsTest {
  private static final Name PATH = new Name("path");
  private static final Name PIER = new Name("pier");
  private static final Element ELEMENT =
      new ElementValues(
              "fixture.roads",
              new Name("road1"),
              List.of(),
              Map.of(),
              ByteBuffer.allocate(32),
              Map.of(),
              Map.of(),
              EditorResult.Presentation.EMPTY)
          .element(new SiteSettings(List.of(), Map.of()));

  /// A tool whose session gives the state and proposal the test sets, and records what it is given.
  private static class Given implements Tool, Session {
    private State state = SessionsTest.state(List.of(point(PATH, 0)));
    private Proposal proposal = new Proposal(List.of(new Edit(PATH, "[]")));
    private boolean nullSession;
    private final List<String> seen = new ArrayList<>();

    @Override
    public Session begin(Element element) {
      seen.add("begin " + element.name().text());
      return nullSession ? null : this;
    }

    @Override
    public Session scratch(Name kind, Name element) {
      seen.add("scratch " + kind.text() + " " + element.text());
      return nullSession ? null : this;
    }

    @Override
    public State state() {
      return state;
    }

    @Override
    public State move(Name handle, int index, Point to) {
      seen.add("move " + handle.text() + " " + index + " " + to);
      return state;
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      seen.add("insert " + handle.text() + " " + index + " " + at);
      return state;
    }

    @Override
    public State remove(Name handle, int index) {
      seen.add("remove " + handle.text() + " " + index);
      return state;
    }

    @Override
    public Proposal commit() {
      return proposal;
    }

    @Override
    public void cancel() {
      seen.add("cancel");
    }
  }

  private static HandlePoint point(Name handle, int index) {
    return new HandlePoint(handle, index, new Point(0, 0, 0), Optional.empty());
  }

  private static State state(List<HandlePoint> points) {
    return new State(points, new Proposal(List.of()));
  }

  private static State state(List<HandlePoint> points, List<RangeLine> lines) {
    return new State(points, new Proposal(List.of()), List.of(), lines);
  }

  private static RangeLine line(Name range) {
    return new RangeLine(range, 0, List.of(new Position(0, 0, 0)));
  }

  private static Sessions sessions(Given tool, OfferedTool[] offered) {
    var declaration =
        new ToolDeclaration(
            new Name("draw"),
            List.of(new Name("road")),
            List.of(new Handle(PATH, List.of(Axis.X), 1), new Handle(PIER, List.of(Axis.Y), 1)),
            tool);
    return sessions(declaration, offered);
  }

  private static Sessions sessions(ToolDeclaration declaration, OfferedTool[] offered) {
    offered[0] = new OfferedTool("fixture.roads", declaration);
    var loader =
        new PartClassLoader(
            "fixture.roads",
            new PartClasses.Read(new TreeMap<>()),
            SessionsTest.class.getClassLoader());
    return new Sessions(
        new Catalog(
            List.of("fixture.roads"),
            List.of(offered[0]),
            List.of(),
            List.of(),
            new TreeMap<>(Map.of("fixture.roads", loader)),
            new Calls()));
  }

  @Test
  void optedInToolsCannotOpenAnOrdinarySession() {
    var tool =
        new SequencePreviewTool() {
          @Override
          public Session begin(Element element) {
            return new Given();
          }

          @Override
          public Session scratch(Name kind, Name element) {
            return new Given();
          }
        };
    var declaration =
        new ToolDeclaration(
            new Name("draw"),
            List.of(new Name("road")),
            List.of(),
            tool,
            List.of(),
            List.of(),
            Optional.of(new SequenceGesture(1, 4, false)));
    var offered = new OfferedTool[1];
    var sessions = sessions(declaration, offered);
    assertInstanceOf(Sessions.Answer.Threw.class, sessions.begin(offered[0], ELEMENT));
    assertFalse(sessions.open());
    assertInstanceOf(Sessions.Answer.Threw.class, sessions.scratch(offered[0], PATH, PIER));
    assertFalse(sessions.open());
  }

  @Test
  void eachCallCarriesWhatTheRequestGaveAndGivesWhatTheToolGave() {
    var tool = new Given();
    var offered = new OfferedTool[1];
    Sessions sessions = sessions(tool, offered);

    var opened =
        assertInstanceOf(Sessions.Answer.Stated.class, sessions.begin(offered[0], ELEMENT));
    assertSame(tool.state, opened.state());
    assertTrue(sessions.open());
    sessions.move(PIER, 2, new Point(1, 2, 3));
    sessions.insert(PATH, 1, new Point(4, 5, 6));
    sessions.remove(PATH, 3);
    var committed = assertInstanceOf(Sessions.Answer.Committed.class, sessions.commit());
    assertSame(tool.proposal, committed.proposal());
    assertFalse(sessions.open());
    sessions.scratch(offered[0], new Name("road"), new Name("road9"));

    assertEquals(
        List.of(
            "begin road1",
            "move pier 2 Point[x=1, y=2, z=3]",
            "insert path 1 Point[x=4, y=5, z=6]",
            "remove path 3",
            "scratch road road9"),
        tool.seen);
  }

  @Test
  void aToolThatGivesNoSessionNoStateOrNoProposalEndsTheSession() {
    var tool = new Given();
    var offered = new OfferedTool[1];
    Sessions sessions = sessions(tool, offered);

    tool.nullSession = true;
    var threw = assertInstanceOf(Sessions.Answer.Threw.class, sessions.begin(offered[0], ELEMENT));
    assertInstanceOf(NullPointerException.class, threw.thrown());
    assertFalse(sessions.open());

    tool.nullSession = false;
    tool.state = null;
    assertInstanceOf(Sessions.Answer.Threw.class, sessions.begin(offered[0], ELEMENT));
    assertFalse(sessions.open(), "a begin whose state is null ends");

    tool.state = state(List.of());
    sessions.begin(offered[0], ELEMENT);
    tool.proposal = null;
    assertInstanceOf(Sessions.Answer.Threw.class, sessions.commit());
    assertFalse(sessions.open());
    assertEquals(List.of("begin road1", "begin road1", "begin road1"), tool.seen);
  }

  @Test
  void anUndeclaredHandleIsTheFaultEvenWhenAHandleAlsoHasAGap() {
    var tool = new Given();
    var offered = new OfferedTool[1];
    Sessions sessions = sessions(tool, offered);
    tool.state = state(List.of(point(PATH, 0), point(PATH, 2), point(new Name("other"), 0)));

    assertEquals(
        new Sessions.Answer.Faulted(Sessions.Fault.UNKNOWN_HANDLE),
        sessions.begin(offered[0], ELEMENT));
  }

  @Test
  void aGapInTheSecondHandleOrAtItsStartIsAFaultAndAHandleWithNoPointIsNot() {
    OfferedTool offered =
        new OfferedTool(
            "fixture.roads",
            new ToolDeclaration(
                new Name("draw"),
                List.of(new Name("road")),
                List.of(new Handle(PATH, List.of(Axis.X), 1), new Handle(PIER, List.of(Axis.X), 1)),
                new Given()));

    assertEquals(
        Optional.of(Sessions.Fault.INDEX_GAP),
        Sessions.fault(offered, state(List.of(point(PATH, 0), point(PIER, 0), point(PIER, 2)))));
    assertEquals(
        Optional.of(Sessions.Fault.INDEX_GAP),
        Sessions.fault(offered, state(List.of(point(PATH, 1), point(PATH, 2)))));
    assertEquals(
        Optional.empty(),
        Sessions.fault(offered, state(List.of(point(PATH, 2), point(PATH, 0), point(PATH, 1)))));
    assertEquals(Optional.empty(), Sessions.fault(offered, state(List.of())));
    assertEquals(
        Optional.of(Sessions.Fault.UNKNOWN_HANDLE),
        Sessions.fault(
            offered,
            state(
                List.of(point(PATH, 0), point(PIER, 0), point(PATH, 1), point(new Name("x"), 0)))));
  }

  @Test
  void aLineOfAnUndeclaredRangeIsAFaultAfterTheHandleFaults() {
    var station = new ToolRange(new Name("station"));
    OfferedTool offered =
        new OfferedTool(
            "fixture.roads",
            new ToolDeclaration(
                new Name("draw"),
                List.of(new Name("road")),
                List.of(new Handle(PATH, List.of(Axis.X), 1)),
                new Given(),
                List.of(),
                List.of(station)));
    var declared = line(station.name());
    var undeclared = line(new Name("width"));

    assertEquals(Optional.empty(), Sessions.fault(offered, state(List.of(), List.of(declared))));
    assertEquals(
        Optional.of(Sessions.Fault.UNDECLARED_RANGE),
        Sessions.fault(offered, state(List.of(), List.of(declared, undeclared))));
    assertEquals(
        Optional.of(Sessions.Fault.INDEX_GAP),
        Sessions.fault(offered, state(List.of(point(PATH, 1)), List.of(undeclared))));
  }

  @Test
  void aCancelThatThrowsStillEndsTheSession() {
    var offered = new OfferedTool[1];
    var tool =
        new Given() {
          @Override
          public void cancel() {
            throw new IllegalStateException("cannot cancel");
          }
        };
    Sessions sessions = sessions(tool, offered);
    sessions.begin(offered[0], ELEMENT);

    assertInstanceOf(Sessions.Answer.Threw.class, sessions.cancel());
    assertFalse(sessions.open());
    assertInstanceOf(Sessions.Answer.Refused.class, sessions.cancel());
  }
}

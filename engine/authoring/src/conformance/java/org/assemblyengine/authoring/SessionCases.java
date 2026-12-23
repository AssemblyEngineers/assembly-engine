package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.PartClasses;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// A session case: one line for each request a worker gets, with what the worker does with it. The
/// tool is scripted by the line, so it throws, gives a state of an undeclared handle or one with a
/// gap in its indexes, or answers as a tool should; the worker's answer and the calls it made of
/// the tool are compared with the line.
final class SessionCases {
  private static final String COMPONENT = "fixture.roads";
  private static final Name PATH = new Name("path");

  private SessionCases() {}

  static void run(List<String> lines) {
    var tool = new ScriptedTool();
    var offered =
        new OfferedTool(
            COMPONENT,
            new ToolDeclaration(
                new Name("draw"),
                List.of(new Name("road")),
                List.of(new Handle(PATH, List.of(Axis.X, Axis.Z), 1000)),
                tool));
    var loader =
        new PartClassLoader(
            COMPONENT, new PartClasses.Read(new TreeMap<>()), SessionCases.class.getClassLoader());
    tool.loader = loader;
    var sessions =
        new Sessions(
            new Catalog(
                List.of(COMPONENT),
                List.of(offered),
                List.of(),
                List.of(),
                new TreeMap<>(Map.of(COMPONENT, loader)),
                new Calls()));
    Element element =
        new ElementValues(
                COMPONENT,
                new Name("road1"),
                List.of(),
                Map.of(),
                ByteBuffer.allocate(32),
                Map.of(),
                Map.of(),
                EditorResult.Presentation.EMPTY)
            .element(new SiteSettings(List.of(), Map.of()));

    for (int i = 0; i < lines.size(); i++) {
      String[] fields = lines.get(i).split(" ", -1);
      String request = fields[0];
      String outcome = fields[1];
      tool.next = outcome;
      tool.calls.clear();
      Sessions.Answer answer =
          switch (request) {
            case "begin" -> sessions.begin(offered, element);
            case "scratch" -> sessions.scratch(offered, new Name("road"), new Name("road9"));
            case "move" -> sessions.move(PATH, 0, new Point(1000, 0, 0));
            case "insert" -> sessions.insert(PATH, 1, new Point(2000, 0, 0));
            case "remove" -> sessions.remove(PATH, 1);
            case "commit" -> sessions.commit();
            case "cancel" -> sessions.cancel();
            default -> throw new AssertionError("no request " + request);
          };

      String where = "line " + (i + 1) + ", " + lines.get(i);
      assertEquals(calls(request, outcome), tool.calls, "the calls of the part at " + where);
      switch (outcome) {
        case "refused" -> assertInstanceOf(Sessions.Answer.Refused.class, answer, where);
        case "threw" -> assertInstanceOf(Sessions.Answer.Threw.class, answer, where);
        case "unknown_handle" ->
            assertEquals(new Sessions.Answer.Faulted(Sessions.Fault.UNKNOWN_HANDLE), answer, where);
        case "index_gap" ->
            assertEquals(new Sessions.Answer.Faulted(Sessions.Fault.INDEX_GAP), answer, where);
        case "called" -> {
          Class<? extends Sessions.Answer> expected =
              switch (request) {
                case "commit" -> Sessions.Answer.Committed.class;
                case "cancel" -> Sessions.Answer.Cancelled.class;
                default -> Sessions.Answer.Stated.class;
              };
          assertEquals(expected, answer.getClass(), where);
        }
        default -> throw new AssertionError("no outcome " + outcome);
      }
      assertTrue(tool.inPart, "each call ran with the part's context class loader, at " + where);
    }
  }

  /// The calls a request makes of the part: none when it is refused, the opening call and the
  /// state's when a begin or a scratch opens, and the call of its name otherwise.
  private static List<String> calls(String request, String outcome) {
    if (outcome.equals("refused")) {
      return List.of();
    }
    boolean opens = request.equals("begin") || request.equals("scratch");
    return opens && !outcome.equals("threw") ? List.of(request, "state") : List.of(request);
  }

  /// A tool that does what the line of the request says.
  private static final class ScriptedTool implements Tool {
    private String next = "";
    private final List<String> calls = new ArrayList<>();
    private ClassLoader loader = ClassLoader.getSystemClassLoader();
    private boolean inPart = true;

    @Override
    public Session begin(Element element) {
      return opened("begin");
    }

    @Override
    public Session scratch(Name kind, Name element) {
      return opened("scratch");
    }

    private Session opened(String call) {
      called(call);
      if (next.equals("threw")) {
        throw new IllegalStateException("scripted to throw");
      }
      return new ScriptedSession(this);
    }

    private void called(String call) {
      calls.add(call);
      inPart &= loader.equals(Thread.currentThread().getContextClassLoader());
    }

    /// The state the line asks for.
    private State state() {
      List<HandlePoint> points =
          switch (next) {
            case "unknown_handle" -> List.of(point(new Name("other"), 0));
            case "index_gap" -> List.of(point(PATH, 0), point(PATH, 2));
            default -> List.of(point(PATH, 0), point(PATH, 1));
          };
      return new State(points, new Proposal(List.of()));
    }

    private static HandlePoint point(Name handle, int index) {
      return new HandlePoint(handle, index, new Point(index * 1000L, 0, 0), Optional.empty());
    }
  }

  /// A session of the scripted tool.
  private static final class ScriptedSession implements Session {
    private final ScriptedTool tool;

    ScriptedSession(ScriptedTool tool) {
      this.tool = tool;
    }

    @Override
    public State state() {
      tool.called("state");
      return tool.state();
    }

    @Override
    public State move(Name handle, int index, Point to) {
      return changed("move");
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      return changed("insert");
    }

    @Override
    public State remove(Name handle, int index) {
      return changed("remove");
    }

    @Override
    public Proposal commit() {
      tool.called("commit");
      throwIfScripted();
      return new Proposal(List.of());
    }

    @Override
    public void cancel() {
      tool.called("cancel");
      throwIfScripted();
    }

    private State changed(String call) {
      tool.called(call);
      throwIfScripted();
      return tool.state();
    }

    private void throwIfScripted() {
      if (tool.next.equals("threw")) {
        throw new IllegalStateException("scripted to throw");
      }
    }
  }
}

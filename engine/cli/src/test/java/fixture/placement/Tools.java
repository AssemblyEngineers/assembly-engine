package fixture.placement;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.BoxGesture;
import org.assemblyengine.authoring.api.BoxInput;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.GestureInput;
import org.assemblyengine.authoring.api.OverlayLine;
import org.assemblyengine.authoring.api.OverlayMark;
import org.assemblyengine.authoring.api.OverlayOutline;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolGesture;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// Installs real authoring tools whose proposals and overlays expose callback order and cell units.
public final class Tools implements Authoring {
  private static final List<Name> KINDS = List.of(new Name("route"));
  private static final Name SHAPE = new Name("shape");
  private static final String OBSERVATION = "assembly.placement.callback";

  @Override
  public void register(AuthoringRegistry registry) {
    var regular = new Placing(Mode.OPEN);
    registry.tool(new ToolDeclaration(new Name("four"), KINDS, List.of(), regular));
    registry.tool(
        new ToolDeclaration(new Name("six"), KINDS, List.of(), regular, List.of(), List.of()));
    registry.tool(ToolDeclaration.handles(new Name("kernel"), KINDS, List.of()));

    registry.tool(declared("box", new BoxGesture(), Mode.OPEN));
    registry.tool(declared("box_default", new BoxGesture(), Mode.DEFAULT));
    registry.tool(declared("box_throws", new BoxGesture(), Mode.THROWS));
    registry.tool(declared("open_one", new SequenceGesture(1, 1, false), Mode.OPEN));
    registry.tool(declared("open_three", new SequenceGesture(1, 3, false), Mode.OPEN));
    registry.tool(declared("open_max", new SequenceGesture(4096, 4096, false), Mode.OPEN));

    registry.tool(declared("closed_three", new SequenceGesture(3, 3, true), Mode.CLOSED));
    registry.tool(declared("closed_four", new SequenceGesture(3, 4, true), Mode.CLOSED));
    registry.tool(declared("bad_proposal", new SequenceGesture(1, 2, false), Mode.BAD_PROPOSAL));
  }

  private static ToolDeclaration declared(String name, ToolGesture gesture, Mode mode) {
    return new ToolDeclaration(
        new Name(name),
        KINDS,
        List.of(),
        new Placing(mode),
        List.of(),
        List.of(),
        Optional.of(gesture));
  }

  /// Selects the fixture callback behavior for the tool that opens the session.
  private enum Mode {
    OPEN,
    CLOSED,
    DEFAULT,
    THROWS,
    BAD_PROPOSAL
  }

  /// Uses identical first input behavior for scratch and existing elements.
  private record Placing(Mode mode) implements Tool {
    @Override
    public Session begin(Element element) {
      return open();
    }

    @Override
    public Session scratch(Name kind, Name element) {
      return open();
    }

    private Session open() {
      return mode == Mode.DEFAULT ? new Pending() : new Placement(mode);
    }
  }

  /// Provides initial empty proposals and inherits the ordinary default gesture refusal.
  private static class Pending implements Session {
    private State latest = new State(List.of(), new Proposal(List.of()));

    @Override
    public State state() {
      return latest;
    }

    State remember(State next) {
      latest = next;
      return next;
    }

    @Override
    public State move(Name handle, int index, Point to) {
      throw new AssertionError("placement fixtures have no handle points");
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      throw new AssertionError("placement fixtures have no handle points");
    }

    @Override
    public State remove(Name handle, int index) {
      throw new AssertionError("placement fixtures have no handle points");
    }

    @Override
    public Proposal commit() {
      return latest.proposal();
    }

    @Override
    public void cancel() {
      latest = new State(List.of(), new Proposal(List.of()));
    }
  }

  /// Records exactly what the authoring callback received, then proposes one ordinary member edit.
  private static final class Placement extends Pending {
    private final Mode mode;
    private int calls;

    Placement(Mode mode) {
      this.mode = mode;
    }

    @Override
    public State gesture(GestureInput input) {
      List<Position> points =
          switch (input) {
            case BoxInput(Position first, Position second) -> List.of(first, second);
            case SequenceInput sequence -> sequence.points();
          };
      String positions =
          points.stream().map(Tools::coordinates).collect(Collectors.joining(",", "[", "]"));
      observe(input, positions);

      if (mode == Mode.THROWS) {
        throw new IllegalStateException("fixture callback failure");
      }
      String value = mode == Mode.BAD_PROPOSAL ? "not_positions" : positions;
      var proposal = new Proposal(List.of(new Edit(SHAPE, value)));
      return remember(new State(List.of(), proposal, overlay(points)));
    }

    /// Publishes per-session observations only to the hosting test JVM.
    private void observe(GestureInput input, String positions) {
      String json =
          switch (input) {
            case BoxInput(Position first, Position second) ->
                "{\"type\":\"box\",\"first\":"
                    + coordinates(first)
                    + ",\"second\":"
                    + coordinates(second)
                    + "}";
            case SequenceInput _ -> "{\"type\":\"sequence\",\"points\":" + positions + "}";
          };
      System.setProperty(OBSERVATION, ++calls + "|" + json);
    }

    private List<OverlayMark> overlay(List<Position> points) {
      if (points.size() < 2) {
        return List.of();
      }
      return mode == Mode.CLOSED
          ? List.of(new OverlayOutline(points, true, OverlayStyle.PROPOSED))
          : List.of(new OverlayLine(points, OverlayStyle.PROPOSED));
    }
  }

  private static String coordinates(Position position) {
    return "[" + position.x() + "," + position.y() + "," + position.z() + "]";
  }
}

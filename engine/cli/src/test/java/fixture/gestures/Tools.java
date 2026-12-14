package fixture.gestures;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.OverlayColumn;
import org.assemblyengine.authoring.api.OverlayLine;
import org.assemblyengine.authoring.api.OverlayMark;
import org.assemblyengine.authoring.api.OverlayOutline;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.Pick;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolRange;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;

/// Supplies real component callbacks whose observations are visible across the isolated loader.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    for (String name : List.of("coded", "empty", "defaults")) {
      int minimum = name.equals("empty") ? 0 : 1;
      registry.tool(
          new ToolDeclaration(
              new Name(name),
              List.of(new Name("route")),
              List.of(),
              new Editing(name),
              List.of(new Pick(new Name("targets"), List.of(new Name("route")), minimum, 2)),
              List.of(new ToolRange(new Name("station")))));
    }
    registry.tool(
        ToolDeclaration.handles(new Name("handles"), List.of(new Name("route")), List.of()));
    registry.tool(
        ToolDeclaration.handles(
            new Name("spatial"),
            List.of(new Name("route")),
            List.of(
                new org.assemblyengine.authoring.api.Handle(
                    new Name("shape"), List.of(org.assemblyengine.authoring.api.Axis.X), 1000))));
    for (String mode :
        List.of("begin", "scratch", "insert", "remove", "pick", "range", "preview")) {
      registry.tool(
          new ToolDeclaration(
              new Name("overlay_" + mode),
              List.of(new Name("route")),
              List.of(new Handle(new Name("shape"), List.of(Axis.X, Axis.Y, Axis.Z), 1000)),
              new Drawing(mode),
              List.of(new Pick(new Name("targets"), List.of(new Name("route")), 1, 2)),
              List.of(new ToolRange(new Name("station")))));
    }
  }

  /// Opens either coded callbacks or the API's default input refusals.
  public record Editing(String mode) implements Tool {
    @Override
    public Session begin(Element element) {
      return mode.equals("defaults") ? new Base() : new Coded();
    }

    @Override
    public Session scratch(Name kind, Name element) {
      return mode.equals("defaults") ? new Base() : new Coded();
    }
  }

  /// A session with empty proposals and the API's default input callbacks.
  public static class Base implements Session {
    @Override
    public State state() {
      return new State(List.of(), new Proposal(List.of()));
    }

    @Override
    public State move(Name handle, int index, Point to) {
      return state();
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      return state();
    }

    @Override
    public State remove(Name handle, int index) {
      return state();
    }

    @Override
    public Proposal commit() {
      return state().proposal();
    }

    @Override
    public void cancel() {}
  }

  /// Records immutable ordered selections and reduced exact numbers before producing its state.
  public static final class Coded extends Base {
    @Override
    public State pick(Name pick, List<Name> elements) {
      String names = String.join(",", elements.stream().map(Name::text).toList());
      System.setProperty("assembly.gesture.callback", "pick:" + pick.text() + ":" + names);
      try {
        elements.add(new Name("mutated"));
        throw new AssertionError("selection is mutable");
      } catch (UnsupportedOperationException expected) {
        return changed();
      }
    }

    @Override
    public State range(Name range, Rational from, Rational to) {
      System.setProperty(
          "assembly.gesture.callback",
          "range:"
              + range.text()
              + ":"
              + from.numerator()
              + "/"
              + from.denominator()
              + ":"
              + to.numerator()
              + "/"
              + to.denominator());
      return changed();
    }

    private State changed() {
      return switch (System.getProperty("assembly.gesture.failure", "")) {
        case "throw" -> throw new IllegalStateException("fixture callback failure");
        case "bad-state" ->
            new State(
                List.of(
                    new HandlePoint(new Name("unknown"), 0, new Point(0, 0, 0), Optional.empty())),
                new Proposal(List.of()));
        case "bad-proposal" ->
            new State(List.of(), new Proposal(List.of(new Edit(new Name("height"), "bad"))));
        case "bad-overlay" ->
            new State(
                List.of(),
                new Proposal(List.of()),
                List.of(new OverlayLine(List.of(), OverlayStyle.GUIDE)));
        default -> state();
      };
    }
  }

  /// Opens operation-specific drawing callbacks in the isolated component.
  public record Drawing(String mode) implements Tool {
    @Override
    public Session begin(Element element) {
      return new Painted(mode, new Proposal(List.of()));
    }

    @Override
    public Session scratch(Name kind, Name element) {
      return new Painted(mode, new Proposal(List.of(new Edit(new Name("height"), "7"))));
    }
  }

  /// Returns drawing marks from real callbacks, with one initial point for point operations.
  public static final class Painted extends Base {
    private final String mode;
    private final Proposal proposal;

    Painted(String mode, Proposal proposal) {
      this.mode = mode;
      this.proposal = proposal;
    }

    @Override
    public State state() {
      if (mode.equals("begin") || mode.equals("scratch")) {
        return painted();
      }
      return new State(
          List.of(new HandlePoint(new Name("shape"), 0, new Point(0, 0, 0), Optional.empty())),
          proposal);
    }

    @Override
    public State move(Name handle, int index, Point to) {
      return painted();
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      return painted();
    }

    @Override
    public State remove(Name handle, int index) {
      return painted();
    }

    @Override
    public State pick(Name pick, List<Name> elements) {
      return painted();
    }

    @Override
    public State range(Name range, Rational from, Rational to) {
      return painted();
    }

    private State painted() {
      List<OverlayMark> marks =
          switch (mode) {
            case "begin" ->
                List.of(
                    new OverlayLine(
                        List.of(new Position(0, 1, 2), new Position(3, 4, 5)), OverlayStyle.GUIDE));
            case "scratch" ->
                List.of(
                    new OverlayOutline(
                        List.of(
                            new Position(0, 0, 0), new Position(1, 0, 0), new Position(1, 0, 1)),
                        true,
                        OverlayStyle.PROPOSED));
            case "insert" -> List.of(new OverlayColumn(-2, 3, -4, 8, OverlayStyle.WARNING));
            case "remove" -> List.of();
            case "pick" ->
                List.of(
                    new OverlayColumn(1, 2, 3, 3, OverlayStyle.GUIDE),
                    new OverlayLine(
                        List.of(new Position(2, 0, 0), new Position(1, 0, 0)),
                        OverlayStyle.WARNING));
            case "range" ->
                List.of(
                    new OverlayOutline(
                        List.of(
                            new Position(0, 0, 0), new Position(2, 0, 0), new Position(2, 0, 2)),
                        false,
                        OverlayStyle.WARNING));
            case "preview" ->
                List.of(
                    new OverlayLine(
                        List.of(new Position(-1, 0, 0), new Position(1, 0, 0)),
                        OverlayStyle.PROPOSED),
                    new OverlayOutline(
                        List.of(
                            new Position(0, 0, 0), new Position(1, 0, 0), new Position(0, 0, 1)),
                        false,
                        OverlayStyle.GUIDE),
                    new OverlayColumn(0, 0, 0, 2, OverlayStyle.PROPOSED));
            default -> throw new AssertionError("unknown drawing operation: " + mode);
          };
      return new State(List.of(), proposal, marks);
    }
  }
}

package fixture.lines;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.BoxGesture;
import org.assemblyengine.authoring.api.BoxInput;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.GestureInput;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Pick;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.RangeLine;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.authoring.api.ToolRange;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;

/// Tools whose state has the lines of their ranges, laid with the extension API's paths.
///
/// A pick of `a` gives a rounded path and a pick of `b` a segmented one. The first point of the
/// handle `shape` gives their height in cells, and each further point lengthens their last leg by a
/// cell, so that a move, an insert and a remove each change a line.
public final class Tools implements Authoring {
  private static final Name SHAPE = new Name("shape");
  private static final Name STATION = new Name("station");
  private static final Name SPAN = new Name("span");
  private static final Name WIDTH = new Name("width");

  @Override
  public void register(AuthoringRegistry registry) {
    for (String mode :
        List.of(
            "plain",
            "open",
            "still",
            "two",
            "undeclared",
            "undeclared_open",
            "broken",
            "over",
            "full")) {
      registry.tool(
          new ToolDeclaration(
              new Name(mode),
              List.of(new Name("route")),
              List.of(new Handle(SHAPE, List.of(Axis.X, Axis.Y, Axis.Z), 1000)),
              new Drawing(mode),
              List.of(new Pick(new Name("targets"), List.of(new Name("route")), 0, 1)),
              List.of(new ToolRange(STATION), new ToolRange(SPAN)),
              Optional.of(new BoxGesture())));
    }
  }

  /// Opens a session that starts with a pick in the modes whose first state has a line.
  public record Drawing(String mode) implements Tool {
    @Override
    public Session begin(Element element) {
      return new Lined(mode, new Proposal(List.of()));
    }

    @Override
    public Session scratch(Name kind, Name element) {
      return new Lined(mode, new Proposal(List.of(new Edit(new Name("height"), "7"))));
    }
  }

  /// Keeps what was picked and drawn, and lays its lines again for each state.
  public static final class Lined implements Session {
    private final String mode;
    private final Proposal proposal;
    private final List<Point> points = new ArrayList<>(List.of(new Point(0, 64_000, 0)));
    private String picked;
    private List<RangeLine> drawn = List.of();

    Lined(String mode, Proposal proposal) {
      this.mode = mode;
      this.proposal = proposal;
      this.picked = List.of("open", "still", "undeclared_open").contains(mode) ? "a" : "";
    }

    @Override
    public State state() {
      var handles =
          IntStream.range(0, points.size())
              .mapToObj(index -> new HandlePoint(SHAPE, index, points.get(index), Optional.empty()))
              .toList();
      return new State(handles, proposal, List.of(), lines());
    }

    private List<RangeLine> lines() {
      if (picked.equals("box")) {
        return drawn;
      }
      if (picked.isEmpty()) {
        return List.of();
      }

      return switch (mode) {
        case "two" -> List.of(line(SPAN, 0, new Position(0, y(), 0)), chosen());
        case "undeclared", "undeclared_open" -> List.of(line(WIDTH, 0, new Position(0, y(), 0)));
        case "broken" ->
            List.of(line(STATION, 0, new Position(0, y(), 0), new Position(0, y(), 0)));
        case "over" -> List.of(row(STATION, 40_000), row(SPAN, 30_000));
        case "full" -> List.of(row(STATION, RangeLine.MAX_CELLS));
        case "still" -> List.of(still());
        default -> List.of(chosen());
      };
    }

    private RangeLine chosen() {
      long y = y();
      int extra = points.size() - 1;
      if (picked.equals("a")) {
        return laid(
            100,
            new Path(
                List.of(
                    new Position(0, y, 0), new Position(10, y, 0), new Position(10, y, 10 + extra)),
                List.of(0L, 4L, 0L),
                Path.Laying.WALKED));
      }
      return laid(
          -3,
          new Path(
              List.of(new Position(0, y, 0), new Position(4, y, 4), new Position(4, y, 7 + extra)),
              List.of(0L, 0L, 0L),
              Path.Laying.SEGMENTED));
    }

    /// Three cells whose ends stay where they are: the first point's x numbers them, and its z
    /// moves the middle one.
    private RangeLine still() {
      Point first = points.getFirst();
      return line(
          STATION,
          first.x() / 1000,
          new Position(0, y(), 0),
          new Position(1, y(), first.z() / 1000),
          new Position(2, y(), 0));
    }

    private static RangeLine laid(long start, Path path) {
      return new RangeLine(STATION, start, path.cells(0).stream().map(Path.Cell::at).toList());
    }

    private static RangeLine line(Name range, long start, Position... cells) {
      return new RangeLine(range, start, List.of(cells));
    }

    private static RangeLine row(Name range, int length) {
      return new RangeLine(
          range, 0, IntStream.range(0, length).mapToObj(x -> new Position(x, 64, 0)).toList());
    }

    private long y() {
      return points.getFirst().y() / 1000;
    }

    @Override
    public State move(Name handle, int index, Point to) {
      points.set(index, to);
      return state();
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      points.add(index, at);
      return state();
    }

    @Override
    public State remove(Name handle, int index) {
      points.remove(index);
      return state();
    }

    @Override
    public State pick(Name pick, List<Name> elements) {
      String first = elements.isEmpty() ? "" : elements.getFirst().text();
      if (first.equals("c")) {
        throw new ToolInputRefused();
      }
      picked = first;
      return state();
    }

    @Override
    public State range(Name range, Rational from, Rational to) {
      return state();
    }

    @Override
    public State gesture(GestureInput input) {
      var box = (BoxInput) input;
      drawn =
          List.of(
              laid(
                  0,
                  new Path(
                      List.of(box.first(), box.second()), List.of(0L, 0L), Path.Laying.SEGMENTED)));
      picked = "box";
      return state();
    }

    @Override
    public Proposal commit() {
      return proposal;
    }

    @Override
    public void cancel() {}
  }
}

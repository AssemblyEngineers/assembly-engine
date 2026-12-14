package fixture.earthworks.authoring;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// An authoring part whose declarations exercise ordering and handle fields.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.tool(
        new ToolDeclaration(
            new Name("zeta"),
            List.of(new Name("slope"), new Name("bank")),
            List.of(new Handle(new Name("height"), List.of(Axis.Z, Axis.X), 250)),
            new Drag()));
    registry.tool(
        new ToolDeclaration(new Name("alpha"), List.of(new Name("slope")), List.of(), new Drag()));
    registry.solver(
        new SolverDeclaration(new Name("grade"), List.of(new Name("slope")), (_, _) -> null));
  }

  /// Loaded only when the old session removes a point.
  public static final class Lazy {
    private Lazy() {}

    /// Gives a distinct value that proves the old part still resolves its classes.
    public static long next(long value) {
      return value + 1;
    }
  }

  /// A session that exposes the supplied element value and subsequent positions.
  public static final class Drag implements Tool, Session {
    private Point position = new Point(0, 0, 0);
    private long commits;

    @Override
    public Session begin(Element element) {
      long width = element.integer(new Name("width"));
      if (width == 666) {
        throw new IllegalStateException("fixture begin failed");
      }
      position = new Point(width + commits, 17, 39);
      return this;
    }

    @Override
    public Session scratch(Name kind, Name element) {
      position = new Point(100, 17, 39);
      return this;
    }

    @Override
    public State state() {
      String handle = position.x() == 667 ? "unknown" : "height";
      String width = position.x() == 668 ? "not_an_integer" : Long.toString(position.x());
      return new State(
          List.of(new HandlePoint(new Name(handle), 0, position, Optional.empty())),
          new Proposal(List.of(new Edit(new Name("width"), width))));
    }

    @Override
    public State move(Name handle, int index, Point to) {
      if (to.x() == 750) {
        throw new IllegalStateException("fixture move failed");
      }
      position = to;
      return state();
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      position = at;
      return state();
    }

    @Override
    public State remove(Name handle, int index) {
      position = new Point(Lazy.next(position.x()), position.y(), position.z());
      return state();
    }

    @Override
    public Proposal commit() {
      if (position.x() == 1250) throw new IllegalStateException("fixture commit failed");
      commits++;
      return state().proposal();
    }

    @Override
    public void cancel() {
      if (position.x() == 1500) throw new IllegalStateException("fixture cancel failed");
      position = new Point(0, 0, 0);
    }
  }
}

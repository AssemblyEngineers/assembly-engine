package fixture.earthworks.authoring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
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
import org.assemblyengine.authoring.api.Range;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// An independently loaded, configurable authoring part for protocol replay.
public final class ReplayTools implements Authoring {
  private static final Name HEIGHT = new Name("height");

  @Override
  public void register(AuthoringRegistry registry) {
    String[] config = read("replay-config").split("\\|", -1);
    List<Axis> axes =
        config[0]
            .chars()
            .mapToObj(c ->
                switch (c) {
                  case 'x' -> Axis.X;
                  case 'y' -> Axis.Y;
                  case 'z' -> Axis.Z;
                  default -> throw new IllegalArgumentException("unknown axis");
                })
            .toList();
    registry.tool(
        new ToolDeclaration(
            new Name("zeta"),
            List.of(new Name("bank")),
            List.of(new Handle(HEIGHT, axes, Long.parseLong(config[1]))),
            new Drag(config[2])));
  }

  private static String read(String path) {
    try {
      return Files.readString(Path.of(path)).trim();
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static void event(String name) {
    try {
      Files.writeString(
          Path.of("replay-events"),
          name + "\n",
          StandardOpenOption.CREATE,
          StandardOpenOption.APPEND);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static Point point(String text) {
    long[] parts = Arrays.stream(text.split(",", -1)).mapToLong(Long::parseLong).toArray();
    return new Point(parts[0], parts[1], parts[2]);
  }

  /// A session which records calls and returns configured handles and outcomes.
  public static final class Drag implements Tool, Session {
    private final List<HandlePoint> initial = new ArrayList<>();
    private final List<HandlePoint> points = new ArrayList<>();

    Drag(String config) {
      if (!config.equals("-")) {
        for (String item : config.split(";", -1)) {
          String[] fields = item.split(":", -1);
          Optional<Range> range =
              fields.length == 1
                  ? Optional.empty()
                  : Optional.of(new Range(point(fields[1]), point(fields[2])));
          initial.add(new HandlePoint(HEIGHT, initial.size(), point(fields[0]), range));
        }
      }
    }

    private String outcome() {
      return read("replay-outcome");
    }

    private void call(String method) {
      event(method);
      if (outcome().equals("throw_wait")) {
        try {
          Files.writeString(Path.of("replay-waiting"), "waiting");
          while (Files.exists(Path.of("replay-hold"))) Thread.sleep(10);
        } catch (IOException failure) {
          throw new UncheckedIOException(failure);
        } catch (InterruptedException failure) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException(failure);
        }
        throw new IllegalStateException("fixture failure");
      }
      if (outcome().equals("throw")) throw new IllegalStateException("fixture failure");
    }

    private State value() {
      String outcome = outcome();
      List<HandlePoint> handles =
          outcome.equals("bad_state")
              ? List.of(
                  new HandlePoint(new Name("unknown"), 0, new Point(0, 0, 0), Optional.empty()))
              : List.copyOf(points);
      String member = outcome.equals("bad_member") ? "unknown" : "width";
      String value =
          switch (outcome) {
            case "bad_syntax", "bad_proposal" -> "(";
            case "bad_type" -> "\"wrong\"";
            default -> "41";
          };
      return new State(handles, new Proposal(List.of(new Edit(new Name(member), value))));
    }

    @Override
    public Session begin(Element element) {
      call("begin");
      points.clear();
      points.addAll(initial);
      return this;
    }

    @Override
    public Session scratch(Name kind, Name element) {
      call("scratch");
      points.clear();
      points.addAll(initial);
      return this;
    }

    @Override
    public State state() {
      event("state");
      if (outcome().equals("state_throw")) throw new IllegalStateException("fixture failure");
      return value();
    }

    @Override
    public State move(Name handle, int index, Point to) {
      call("move:" + to.x() + "," + to.y() + "," + to.z());
      points.set(index, new HandlePoint(handle, index, to, points.get(index).range()));
      return value();
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      call("insert:" + at.x() + "," + at.y() + "," + at.z());
      points.add(index, new HandlePoint(handle, index, at, Optional.empty()));
      reindex();
      return value();
    }

    @Override
    public State remove(Name handle, int index) {
      call("remove");
      points.remove(index);
      reindex();
      return value();
    }

    private void reindex() {
      for (int i = 0; i < points.size(); i++) {
        HandlePoint point = points.get(i);
        points.set(i, new HandlePoint(point.handle(), i, point.position(), point.range()));
      }
    }

    @Override
    public Proposal commit() {
      call("commit");
      return value().proposal();
    }

    @Override
    public void cancel() {
      call("cancel");
    }
  }
}

package org.assemblyengine.authoring.kernel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.Range;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Maintains whole-cell member values while the worker applies handle snapping and axis
/// constraints.
final class KernelSession implements Session {
  private static final long SCALE = 1000;
  private static final Point LOWEST = new Point(Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE);
  private static final Point HIGHEST = new Point(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);
  private final Map<Name, Shape> shapes = new LinkedHashMap<>();

  /// A member's current points; an absent empty positions member stays absent until changed.
  private record Shape(Member.Type type, boolean present, List<Point> points) {}

  /// Captures the declared spatial members, refusing absent boxes and unrepresentable coordinates.
  KernelSession(List<Handle> handles, KernelElement element) {
    for (Handle handle : handles) {
      Member member =
          element.members().stream()
              .filter(value -> value.name().equals(handle.name()))
              .findFirst()
              .orElseThrow();
      boolean present = member.presence() == Member.Presence.REQUIRED || element.has(member.name());
      List<Point> points;
      if (member.type() == Member.Type.BOX) {
        if (!present) {
          throw new KernelInputRefused();
        }
        Box box = element.box(member.name());
        points = List.of(point(box.min()), point(box.max()));
      } else {
        points =
            present
                ? element.positions(member.name()).stream().map(KernelSession::point).toList()
                : List.of();
      }
      shapes.put(handle.name(), new Shape(member.type(), present, new ArrayList<>(points)));
    }
  }

  @Override
  public State state() {
    var handles = new ArrayList<HandlePoint>();
    for (var entry : shapes.entrySet()) {
      Shape shape = entry.getValue();
      for (int index = 0; index < shape.points().size(); index++) {
        Optional<Range> range = Optional.empty();
        if (shape.type() == Member.Type.BOX) {
          range =
              Optional.of(
                  index == 0
                      ? new Range(LOWEST, shape.points().get(1))
                      : new Range(shape.points().get(0), HIGHEST));
        }
        handles.add(new HandlePoint(entry.getKey(), index, shape.points().get(index), range));
      }
    }
    return new State(handles, proposal());
  }

  @Override
  public State move(Name handle, int index, Point to) {
    whole(to);
    Shape shape = shape(handle, index, Operation.EXISTING);
    if (shape.type() == Member.Type.BOX) {
      Point other = shape.points().get(1 - index);
      Point min = index == 0 ? to : other;
      Point max = index == 0 ? other : to;
      if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) {
        throw new KernelInputRefused();
      }
    }
    shape.points().set(index, to);
    return state();
  }

  @Override
  public State insert(Name handle, int index, Point at) {
    whole(at);
    Shape shape = shape(handle, index, Operation.INSERT);
    positions(shape);
    shape.points().add(index, at);
    return state();
  }

  @Override
  public State remove(Name handle, int index) {
    Shape shape = shape(handle, index, Operation.EXISTING);
    positions(shape);
    shape.points().remove(index);
    return state();
  }

  @Override
  public Proposal commit() {
    return proposal();
  }

  @Override
  public void cancel() {
    shapes.clear();
  }

  /// Whether the insertion position after the last point is admitted.
  private enum Operation {
    EXISTING,
    INSERT
  }

  /// Checks indexes before touching mutable member points.
  private Shape shape(Name handle, int index, Operation operation) {
    Shape shape = shapes.get(handle);
    if (shape == null
        || index < 0
        || index > shape.points().size()
        || (operation == Operation.EXISTING && index == shape.points().size())) {
      throw new KernelInputRefused();
    }
    return shape;
  }

  private static void positions(Shape shape) {
    if (shape.type() != Member.Type.POSITIONS) {
      throw new KernelInputRefused();
    }
  }

  private static void whole(Point point) {
    if (point.x() % SCALE != 0 || point.y() % SCALE != 0 || point.z() % SCALE != 0) {
      throw new KernelInputRefused();
    }
  }

  /// Converts cells only when all three thousandths fit a signed long.
  private static Point point(Position position) {
    if (!fits(position.x()) || !fits(position.y()) || !fits(position.z())) {
      throw new KernelInputRefused();
    }
    return new Point(position.x() * SCALE, position.y() * SCALE, position.z() * SCALE);
  }

  private static boolean fits(long coordinate) {
    return coordinate >= Long.MIN_VALUE / SCALE && coordinate <= Long.MAX_VALUE / SCALE;
  }

  /// Proposes only handled members, retaining absence for an unchanged optional empty list.
  private Proposal proposal() {
    var edits = new ArrayList<Edit>();
    for (var entry : shapes.entrySet()) {
      Shape shape = entry.getValue();
      if (!shape.present() && shape.points().isEmpty()) {
        continue;
      }
      String text =
          shape.type() == Member.Type.BOX
              ? "{ min = "
                  + text(shape.points().get(0))
                  + " max = "
                  + text(shape.points().get(1))
                  + " }"
              : shape.points().stream()
                  .map(KernelSession::text)
                  .collect(Collectors.joining(", ", "[", "]"));
      edits.add(new Edit(entry.getKey(), text));
    }
    return new Proposal(edits);
  }

  private static String text(Point point) {
    return "[" + point.x() / SCALE + ", " + point.y() / SCALE + ", " + point.z() / SCALE + "]";
  }
}

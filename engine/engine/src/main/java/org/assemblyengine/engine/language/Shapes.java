package org.assemblyengine.engine.language;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Reads the values the binding and form stages need out of a tree: a position as three integers
/// and a box as two inclusive corners. Each is present only when the tree has that shape, which is
/// what the stages test before they look inside a value. The integers lie in the signed 64-bit
/// range because the syntax stage has already refused any that do not, so parsing one cannot
/// overflow.
final class Shapes {
  private static final int AXES = 3;

  private Shapes() {}

  /// The members of a record, without its comments.
  static List<Member> members(RecordValue record) {
    return record.entries().stream()
        .filter(Member.class::isInstance)
        .map(Member.class::cast)
        .toList();
  }

  /// The records of a list that holds records alone, which may be none, and nothing for any other
  /// value.
  static Optional<List<RecordValue>> records(Value value) {
    if (!(value instanceof ListValue list)
        || !list.items().stream().allMatch(RecordValue.class::isInstance)) {
      return Optional.empty();
    }

    return Optional.of(list.items().stream().map(RecordValue.class::cast).toList());
  }

  /// The one member of a record with a name, if the record has exactly one.
  static Optional<Member> only(RecordValue record, String name) {
    List<Member> named =
        members(record).stream().filter(member -> member.name().text().equals(name)).toList();
    return named.size() == 1 ? Optional.of(named.getFirst()) : Optional.empty();
  }

  /// A list of exactly three integers as a position.
  static Optional<Position> position(Value value) {
    if (!(value instanceof ListValue list) || list.items().size() != AXES) {
      return Optional.empty();
    }

    long[] axes = new long[AXES];
    for (int i = 0; i < AXES; i++) {
      if (!(list.items().get(i) instanceof IntegerValue integer)) {
        return Optional.empty();
      }
      axes[i] = Long.parseLong(integer.text());
    }

    return Optional.of(new Position(axes[0], axes[1], axes[2]));
  }

  /// Read either spelling as the same inclusive box.
  static Optional<Box> box(RecordValue record) {
    if (SizedBox.used(record)) return SizedBox.read(record);
    return corners(record)
        .filter(corners -> !corners.inverted())
        .map(corners -> new Box(corners.min(), corners.max()));
  }

  /// Write the coordinates in the language's x, y, z order.
  static ListValue position(Position point) {
    return new ListValue(
        0,
        List.of(
            new IntegerValue(0, Long.toString(point.x())),
            new IntegerValue(0, Long.toString(point.y())),
            new IntegerValue(0, Long.toString(point.z()))));
  }

  /// Whether a record with exactly one `min` and one `max`, each a position, has its `min` above
  /// its `max` on an axis. Only the binding stage asks, to refuse such a box.
  static boolean inverted(RecordValue record) {
    return corners(record).filter(Corners::inverted).isPresent();
  }

  private static Optional<Corners> corners(RecordValue record) {
    Optional<Position> min = only(record, "min").flatMap(member -> position(member.value()));
    Optional<Position> max = only(record, "max").flatMap(member -> position(member.value()));
    return min.flatMap(low -> max.map(high -> new Corners(low, high)));
  }

  /// The two corners of a box as written, which may be the wrong way round.
  private record Corners(Position min, Position max) {
    boolean inverted() {
      return min.x() > max.x() || min.y() > max.y() || min.z() > max.z();
    }
  }
}

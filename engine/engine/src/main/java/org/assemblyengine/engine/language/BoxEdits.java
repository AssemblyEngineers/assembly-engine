package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListEntry;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.extension.api.space.Position;

/// Protocol boxes always give corners. Reuse the written field names and order in a replacement.
final class BoxEdits {
  private BoxEdits() {}

  /// Only a declared box or a row with box fields needs its spelling restored.
  static Optional<Value> retain(
      RecordValue body, String name, Kinds.Declared declaration, Value proposed) {
    if (declaration.type() != Kinds.Type.BOX && declaration.type() != Kinds.Type.RECORDS) {
      return Optional.of(proposed);
    }
    var existing = Shapes.only(body, name);
    if (existing.isEmpty()) return Optional.of(proposed);
    Value held = existing.orElseThrow().value();
    if (declaration.type() == Kinds.Type.BOX) return box(held, proposed);
    return rows(held, proposed, declaration.fields());
  }

  /// A list edit retains the spelling at each existing row index. New rows use the supplied form.
  private static Optional<Value> rows(Value held, Value proposed, List<Kinds.Field> fields) {
    var boxes =
        fields.stream()
            .filter(field -> field.type() == Kinds.Type.BOX)
            .map(Kinds.Field::name)
            .toList();
    if (boxes.isEmpty()) return Optional.of(proposed);
    var before = Shapes.records(held).orElse(List.of());
    var after = Shapes.records(proposed).orElseThrow();
    var result = new ArrayList<ListEntry>();
    for (int i = 0; i < after.size(); i++) {
      var row = after.get(i);
      if (i >= before.size()) {
        result.add(row);
        continue;
      }
      var entries = new ArrayList<Entry>();
      for (var entry : row.entries()) {
        if (entry instanceof Member member && boxes.contains(member.name().text())) {
          var old = Shapes.only(before.get(i), member.name().text());
          if (old.isPresent()) {
            var value = box(old.orElseThrow().value(), member.value());
            if (value.isEmpty()) return Optional.empty();
            entry = new Member(member.name(), value.orElseThrow());
          }
        }
        entries.add(entry);
      }
      result.add(new RecordValue(row.offset(), entries));
    }
    return Optional.of(new ListValue(proposed.offset(), result));
  }

  /// Convert each corner once and reject an extent outside the signed integer range.
  static Optional<Value> box(Value held, Value proposed) {
    if (!(held instanceof RecordValue original) || !(proposed instanceof RecordValue replacement)) {
      return Optional.empty();
    }
    if (Shapes.members(original).size() != 2 || Shapes.box(original).isEmpty()) {
      return Optional.empty();
    }
    var box = Shapes.box(replacement);
    if (box.isEmpty()) return Optional.empty();
    var bounds = box.orElseThrow();
    var low = bounds.min();
    var high = bounds.max();
    var entries = new ArrayList<Entry>();
    for (var member : Shapes.members(original)) {
      Position point;
      try {
        point =
            switch (member.name().text()) {
              case "min", "at" -> low;
              case "max" -> high;
              case "size" ->
                  new Position(
                      length(low.x(), high.x()),
                      length(low.y(), high.y()),
                      length(low.z(), high.z()));
              default -> throw new IllegalArgumentException("Unknown box field");
            };
      } catch (ArithmeticException overflow) {
        return Optional.empty();
      }
      entries.add(new Member(member.name(), position(point)));
    }
    return Optional.of(new RecordValue(replacement.offset(), entries));
  }

  private static long length(long low, long high) {
    return Math.incrementExact(Math.subtractExact(high, low));
  }

  /// Write the coordinates in the language's x, y, z order.
  private static ListValue position(Position point) {
    return new ListValue(
        0,
        List.of(
            new IntegerValue(0, Long.toString(point.x())),
            new IntegerValue(0, Long.toString(point.y())),
            new IntegerValue(0, Long.toString(point.z()))));
  }
}

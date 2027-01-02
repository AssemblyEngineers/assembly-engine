package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Validate literal axes while checking definitions and finish the calculation after substitution.
final class SizedBox {
  /// A position input constrains all three sizes, a scalar input just one.
  enum Extent {
    NONE,
    ALL,
    X,
    Y,
    Z
  }

  static final List<Extent> AXES = List.of(Extent.X, Extent.Y, Extent.Z);
  private static final String FORM =
      "Supply exactly two corners (`min` and `max`) or a corner (`at`) and positive sizes"
          + " (`size`).";

  private SizedBox() {}

  static boolean used(RecordValue record) {
    return Shapes.members(record).stream().anyMatch(member -> sized(member.name().text()));
  }

  private static boolean sized(String name) {
    return name.equals("at") || name.equals("size");
  }

  /// Use the original supplying value for a substituted axis.
  static Optional<Box> check(RecordValue record, SourceText source, TemplateSources sources) {
    return read(record, error -> report(error, source, sources, null));
  }

  /// A definition supplies the entire box. Only the coordinates of an input can remain open.
  static void checkCorners(
      Name box, RecordValue record, SourceText source, TemplateSources sources) {
    var pair = fields(record, box, error -> report(error, source, sources, null));
    if (pair == null) return;
    for (int i = 0; i < AXES.size(); i++) {
      if (pair.low().get(i) instanceof IntegerValue min
          && pair.high().get(i) instanceof IntegerValue max
          && inverted(min, max)) {
        sources.named(
            Code.VALUE, Cause.INVERTED_BOX, box.text(), List.of(sources.mark(source, box, "Box")));
        return;
      }
    }
  }

  /// Compare inclusive corners directly, including opposite ends of the integer range.
  static boolean inverted(IntegerValue min, IntegerValue max) {
    return Long.parseLong(min.text()) > Long.parseLong(max.text());
  }

  /// Ordinary fields have a local range. Expanded fields carry the range from their supplier.
  private static void report(
      Problem error, SourceText source, TemplateSources sources, @Nullable Origin call) {
    var chain = sources.chain(error.node());
    var start = error.low();
    var low = start == null ? null : sources.chain(start);
    boolean at = supplied(low) && !supplied(chain);
    if (at) chain = low;
    String field = at ? "at" : error.field();
    var range = chain == null ? sources.range(source, error.offset()) : chain.token();
    var marks = new ArrayList<Origin>();
    marks.add(new Origin("Box " + field, range));
    if (call != null) marks.add(call);
    if (chain != null && start != null) {
      marks.addAll(chain.origins());
      var other = at ? sources.chain(error.node()) : low;
      if (other != null) marks.add(new Origin(at ? "Box size" : "Box at", other.token()));
    }
    sources.findings.add(
        new Finding.Named(
            Code.VALUE,
            Cause.WRONG_TYPE,
            range.start(),
            field,
            FindingCells.NONE,
            error.guidance(),
            Finding.Propagation.NONE,
            "",
            marks));
  }

  private static boolean supplied(@Nullable SourceChain chain) {
    return chain != null && chain.origins().stream().anyMatch(site -> site.label().equals("Input"));
  }

  /// Check supplied sizes even when their definition has no instance.
  static boolean positive(Value value, Extent extent, SourceText source, TemplateSources sources) {
    if (extent == Extent.NONE) return true;
    if (extent == Extent.ALL) {
      var items = ((ListValue) value).items();
      for (int i = 0; i < AXES.size(); i++) {
        if (!positive(items.get(i), AXES.get(i), source, sources)) return false;
      }
      return true;
    }
    if (!(value instanceof IntegerValue integer) || Long.parseLong(integer.text()) > 0) return true;
    report(nonPositive(integer, extent), source, sources, null);
    return false;
  }

  private static Problem nonPositive(IntegerValue length, Extent extent) {
    return Problem.value("size", length, "The size on the " + axis(extent) + " must be positive.");
  }

  private static String axis(Extent extent) {
    return extent.name().toLowerCase(java.util.Locale.ROOT) + " axis";
  }

  /// The written field or value that first violates the box shape.
  private record Problem(
      String field, Object node, int offset, String guidance, @Nullable IntegerValue low) {
    static Problem field(Name name, String message) {
      return new Problem(name.text(), name, name.offset(), message + " " + FORM, null);
    }

    static Problem value(String field, Value value, String message) {
      return new Problem(field, value, value.offset(), message + " " + FORM, null);
    }
  }

  /// Read a box already checked by the binder or a retained editor value.
  static Optional<Box> read(RecordValue record) {
    return read(record, ignored -> {});
  }

  private static Optional<Box> read(RecordValue record, Consumer<Problem> report) {
    var pair = fields(record, null, report);
    return pair == null ? Optional.empty() : corners(pair.low(), pair.high(), report);
  }

  /// The written coordinates before normalizing a size to an inclusive maximum.
  private record Pair(List<Value> low, List<Value> high) {}

  /// Match the form selected by the first field and identify the first conflicting assignment.
  private static @Nullable Pair fields(
      RecordValue record, @Nullable Name box, Consumer<Problem> report) {
    Value low = null;
    Value high = null;
    Name first = null;
    String lowField = "min";
    String highField = "max";
    for (var entry : record.entries()) {
      if (entry instanceof Block child) {
        report.accept(Problem.field(child.type(), "A box takes fields only."));
        return null;
      }
      if (!(entry instanceof Member member)) continue;
      Name name = member.name();
      String field = name.text();
      if (first == null) {
        first = name;
        if (sized(field)) {
          lowField = "at";
          highField = "size";
        }
      }
      if (!field.equals(lowField) && !field.equals(highField)) {
        report.accept(Problem.field(name, "Unexpected box field `" + field + "`."));
        return null;
      }
      if (field.equals(lowField) ? low != null : high != null) {
        report.accept(Problem.field(name, "The box gives `" + field + "` twice."));
        return null;
      }
      if (field.equals(lowField)) low = member.value();
      else high = member.value();
    }
    return coordinates(first == null ? box : first, low, high, lowField, highField, report);
  }

  /// Check completeness before reading either coordinate list.
  private static @Nullable Pair coordinates(
      @Nullable Name present,
      @Nullable Value low,
      @Nullable Value high,
      String lowField,
      String highField,
      Consumer<Problem> report) {
    if (low == null || high == null) {
      missing(present, low == null ? lowField : highField, report);
      return null;
    }
    var start = axes(lowField, low, report);
    if (start.isEmpty()) return null;
    var end = axes(highField, high, report);
    return end.isEmpty() ? null : new Pair(start, end);
  }

  /// A missing field has no token of its own. Point to the field that requires it or the box.
  private static void missing(@Nullable Name present, String field, Consumer<Problem> report) {
    if (present != null) {
      report.accept(Problem.field(present, "The box is missing `" + field + "`."));
    }
  }

  /// A placeholder leaves just its own axis unknown. Other literal axes still need checking.
  private static List<Value> axes(String field, Value value, Consumer<Problem> report) {
    if (value instanceof Placeholder) return List.of(value, value, value);
    if (value instanceof ListValue list) {
      var items = list.items();
      if (items.size() == 3
          && items.stream()
              .allMatch(item -> item instanceof IntegerValue || item instanceof Placeholder))
        return items;
    }
    report.accept(Problem.value(field, value, "`" + field + "` needs three integers in brackets."));
    return List.of();
  }

  /// Subtract one before adding so the last representable coordinate can hold a single cell.
  private static Optional<Box> corners(
      List<Value> low, List<Value> lengths, Consumer<Problem> report) {
    long[] min = new long[3];
    long[] max = new long[3];
    boolean complete = true;
    for (int i = 0; i < AXES.size(); i++) {
      if (!(lengths.get(i) instanceof IntegerValue length)) {
        complete = false;
        continue;
      }
      long count = Long.parseLong(length.text());
      var extent = AXES.get(i);
      if (count <= 0) {
        report.accept(nonPositive(length, extent));
        return Optional.empty();
      }
      if (!(low.get(i) instanceof IntegerValue start)) {
        complete = false;
        continue;
      }
      min[i] = Long.parseLong(start.text());
      try {
        max[i] = Math.addExact(min[i], count - 1);
      } catch (ArithmeticException overflow) {
        report.accept(overflow(start, length, extent));
        return Optional.empty();
      }
    }
    return complete
        ? Optional.of(
            new Box(new Position(min[0], min[1], min[2]), new Position(max[0], max[1], max[2])))
        : Optional.empty();
  }

  /// The operand to highlight when a definition's known values overflow.
  enum Supplier {
    AT,
    SIZE
  }

  /// Check the same inclusive arithmetic for a definition with known input values.
  static void checkSum(
      IntegerValue start,
      IntegerValue length,
      Extent extent,
      Supplier supplier,
      SourceText source,
      @Nullable Origin call,
      TemplateSources sources) {
    long count = Long.parseLong(length.text());
    if (count <= 0) return;
    try {
      Math.addExact(Long.parseLong(start.text()), count - 1);
    } catch (ArithmeticException overflow) {
      var error = overflow(start, length, extent);
      report(
          supplier == Supplier.AT
              ? new Problem("at", start, start.offset(), error.guidance(), null)
              : error,
          source,
          sources,
          call);
    }
  }

  /// Retain both operands so the diagnostic can select the one supplied at the call.
  private static Problem overflow(IntegerValue start, IntegerValue length, Extent extent) {
    String guidance =
        "The high corner overflows on the "
            + axis(extent)
            + ". Use a smaller size or a different corner. "
            + FORM;
    return new Problem("size", length, length.offset(), guidance, start);
  }
}

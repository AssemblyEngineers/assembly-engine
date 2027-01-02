package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.jspecify.annotations.Nullable;

/// Carry only unresolved axes through calls. Defaults are checked separately so an explicit
/// argument can still replace one when the definition is used.
final class BoxConstraints {
  /// An instance checks sized boxes during expansion, where the full origin chain is available.
  enum Use {
    DEFINITION,
    INSTANCE
  }

  /// Each spelling has a different operation on its two operands.
  private enum Form {
    CORNERS,
    SIZE
  }

  /// A whole position input selects one coordinate when its value becomes available.
  private record Operand(
      SourceText source, Value value, int axis, boolean defaulted, @Nullable Origin call) {
    static Operand of(SourceText source, Value value, int axis) {
      return value instanceof ListValue list
          ? new Operand(source, list.items().get(axis), -1, false, null)
          : new Operand(source, value, axis, false, null);
    }

    /// A forwarded list can supply a scalar placeholder or a literal for the selected axis.
    Operand resolve(SourceText caller, Map<String, Value> arguments, @Nullable Origin site) {
      if (!(value instanceof Placeholder input)) return this;
      var supplied = arguments.get(input.text());
      if (supplied == null) return this;
      if (axis < 0) return new Operand(caller, supplied, axis, site == null, site);
      if (supplied instanceof ListValue list && list.items().size() != 3) return this;
      var resolved = of(caller, supplied, axis);
      return new Operand(caller, resolved.value(), resolved.axis(), site == null, site);
    }

    /// Only an omitted argument uses the callee's defaults. Caller names have their own scope.
    Operand bind(Arguments call) {
      if (value instanceof Placeholder input && call.values().containsKey(input.text())) {
        return resolve(call.caller(), call.values(), call.site());
      }
      return resolve(call.definition(), call.defaults(), null);
    }

    Origin mark(TemplateSources sources, String label) {
      return new Origin(label, sources.range(source, value.offset()));
    }
  }

  /// Keep written suppliers separate across a call, even when both scopes use the same name.
  record Arguments(
      SourceText caller,
      Origin site,
      Map<String, Value> values,
      SourceText definition,
      Map<String, Value> defaults) {}

  /// Each operand keeps its own file as a position or scalar passes through calls.
  private record Axis(Operand low, Operand high, int axis) {
    Axis resolve(SourceText caller, Map<String, Value> arguments) {
      return new Axis(
          low.resolve(caller, arguments, null), high.resolve(caller, arguments, null), axis);
    }

    Axis bind(Arguments call) {
      return new Axis(low.bind(call), high.bind(call), axis);
    }

    boolean pending() {
      return low.value() instanceof Placeholder || high.value() instanceof Placeholder;
    }

    /// A supplied argument takes precedence over a default, and a default over a literal.
    boolean suppliedLow() {
      return high.call() == null && (low.call() != null || (low.defaulted() && !high.defaulted()));
    }

    /// Type and positivity errors have already been diagnosed by the input checks.
    void checkSize(TemplateSources sources) {
      if (low.value() instanceof IntegerValue start && high.value() instanceof IntegerValue count) {
        boolean at = suppliedLow();
        var supplier = at ? low : high;
        SizedBox.checkSum(
            start,
            count,
            SizedBox.AXES.get(axis),
            at ? SizedBox.Supplier.AT : SizedBox.Supplier.SIZE,
            supplier.source(),
            supplier.call(),
            sources);
      }
    }

    /// Link the coordinate that makes the box inverted to its call and the other corner.
    boolean inverted(Axis before, String member, TemplateSources sources) {
      if (!(low.value() instanceof IntegerValue min)
          || !(high.value() instanceof IntegerValue max)
          || !SizedBox.inverted(min, max)) return false;
      // If one operand was already known, the other is the one that closed the comparison.
      boolean minSupplied =
          !(before.high().value() instanceof Placeholder)
              || (before.low().value() instanceof Placeholder && suppliedLow());
      var supplier = minSupplied ? low : high;
      var marks = new ArrayList<Origin>();
      marks.add(supplier.mark(sources, minSupplied ? "Box min" : "Box max"));
      if (supplier.call() != null) marks.add(supplier.call());
      marks.add(minSupplied ? high.mark(sources, "Box max") : low.mark(sources, "Box min"));
      sources.named(Code.VALUE, Cause.INVERTED_BOX, member, marks);
      return true;
    }
  }

  /// Keep axes together so an inverted box has one finding even when several axes are reversed.
  private record Constraint(String member, Form form, List<Axis> axes) {
    /// Stop after the first inversion, even if later substitutions could resolve more axes.
    boolean check(List<Axis> resolved, TemplateSources sources) {
      for (int i = 0; i < resolved.size(); i++) {
        var axis = resolved.get(i);
        if (form == Form.SIZE) axis.checkSize(sources);
        else if (axis.inverted(axes.get(i), member, sources)) return false;
      }
      return true;
    }
  }

  private final List<Constraint> constraints = new ArrayList<>();

  boolean isEmpty() {
    return constraints.isEmpty();
  }

  /// Literal axes were already checked while reading the record.
  void add(SourceText source, String member, RecordValue record) {
    boolean sized = SizedBox.used(record);
    var low = Shapes.only(record, sized ? "at" : "min").orElseThrow().value();
    var high = Shapes.only(record, sized ? "size" : "max").orElseThrow().value();
    var pending = new ArrayList<Axis>();
    for (int axis = 0; axis < SizedBox.AXES.size(); axis++) {
      var pair = new Axis(Operand.of(source, low, axis), Operand.of(source, high, axis), axis);
      if (pair.pending()) pending.add(pair);
    }
    if (!pending.isEmpty()) {
      constraints.add(new Constraint(member, sized ? Form.SIZE : Form.CORNERS, pending));
    }
  }

  /// Check the callee's supplied arguments and carry remaining constraints into the caller.
  void inherit(BoxConstraints target, Arguments call, TemplateSources sources, Use use) {
    for (var box : target.constraints) {
      if (use == Use.INSTANCE && box.form() == Form.SIZE) continue;
      var resolved = box.axes().stream().map(axis -> axis.bind(call)).toList();
      if (!box.check(resolved, sources)) continue;
      var pending = resolved.stream().filter(Axis::pending).toList();
      if (!pending.isEmpty()) constraints.add(new Constraint(box.member(), box.form(), pending));
    }
  }

  /// Check a definition's own defaults without replacing its reusable input references.
  void checkDefaults(SourceText source, Map<String, Value> defaults, TemplateSources sources) {
    for (var box : constraints) {
      box.check(box.axes().stream().map(axis -> axis.resolve(source, defaults)).toList(), sources);
    }
  }
}

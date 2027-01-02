package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.jspecify.annotations.Nullable;

/// Carry only the unresolved sums through calls. Defaults are checked separately so an explicit
/// argument can still replace one when the definition is used.
final class BoxConstraints {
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
  }

  /// Keep written suppliers separate across a call, even when both scopes use the same name.
  record Arguments(
      SourceText caller,
      Origin site,
      Map<String, Value> values,
      SourceText definition,
      Map<String, Value> defaults) {}

  /// A low corner and a length on one axis, with each operand's supplying file.
  private record Sum(Operand low, Operand length, int axis) {
    Sum resolve(SourceText caller, Map<String, Value> arguments) {
      return new Sum(
          low.resolve(caller, arguments, null), length.resolve(caller, arguments, null), axis);
    }

    boolean pending() {
      return low.value() instanceof Placeholder || length.value() instanceof Placeholder;
    }

    /// Type and positivity errors have already been diagnosed by the input checks.
    void check(TemplateSources sources) {
      if (low.value() instanceof IntegerValue start
          && length.value() instanceof IntegerValue count) {
        boolean at =
            length.call() == null
                && (low.call() != null || (low.defaulted() && !length.defaulted()));
        var supplier = at ? low : length;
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
  }

  private final List<Sum> sums = new ArrayList<>();

  /// Literal axes were already checked while reading the record.
  void add(SourceText source, RecordValue record) {
    var at = Shapes.only(record, "at").orElseThrow().value();
    var size = Shapes.only(record, "size").orElseThrow().value();
    for (int axis = 0; axis < SizedBox.AXES.size(); axis++) {
      var sum = new Sum(Operand.of(source, at, axis), Operand.of(source, size, axis), axis);
      if (sum.pending()) sums.add(sum);
    }
  }

  /// Check the callee's supplied arguments and carry remaining constraints into the caller.
  void inherit(BoxConstraints target, Arguments call, TemplateSources sources) {
    for (var sum : target.sums) {
      var resolved = new Sum(sum.low().bind(call), sum.length().bind(call), sum.axis());
      if (resolved.pending()) sums.add(resolved);
      else resolved.check(sources);
    }
  }

  /// Check a definition's own defaults without replacing its reusable input references.
  void checkDefaults(SourceText source, Map<String, Value> defaults, TemplateSources sources) {
    for (var sum : sums) sum.resolve(source, defaults).check(sources);
  }
}

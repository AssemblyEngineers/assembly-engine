package org.assemblyengine.engine.language;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.language.TemplateGraph.Edge;
import org.assemblyengine.engine.language.TemplateGraph.Written;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.jspecify.annotations.Nullable;

/// Walk the written graph in binding order. Each visit consumes a unit before descent, so even an
/// unused exponential graph costs at most the compile limit plus the first excess.
final class TemplateBudget {
  private static final int COMPILE_LIMIT = 1_000_000;
  private static final int ELEMENT_LIMIT = 10_000;
  private final TemplateGraph graph;
  private int total;
  private int work;
  private int rows;
  private @Nullable Written current;
  private @Nullable Edge first;
  private boolean failed;

  /// Pending work on the explicit traversal stack.
  private sealed interface Step permits Visit, Entries {}

  /// Resume at the next named row without allocating a copy of the common body.
  private record Visit(Block block, int depth, @Nullable Edge inherited, boolean emitted, int row)
      implements Step {}

  /// Visit one contribution at a time, so a long chain never uses the Java stack.
  private record Entries(List<Entry> entries, int depth, @Nullable Edge call, int next)
      implements Step {}

  /// Rows and expansion units have independent limits within an element.
  private record Charge(boolean row, boolean expanded) {}

  TemplateBudget(TemplateGraph graph) {
    this.graph = graph;
  }

  /// Count the complete graph or stop at its first excess.
  int check() {
    for (Written root : graph.roots) {
      if (!graph.usesTemplates(root) || graph.rejectedRows.contains(root)) continue;
      work = 0;
      rows = 0;
      current = root;
      first = firstCall(root.block());
      var stack = new ArrayDeque<Step>();
      stack.push(new Visit(root.block(), 1, null, !root.definition(), 0));
      while (!stack.isEmpty() && !failed) {
        switch (stack.pop()) {
          case Visit visit -> visit(visit, stack);
          case Entries entries -> entries(entries, stack);
        }
      }
      if (failed) break;
    }
    return total;
  }

  /// Locate the first call for a limit crossed by a later literal contribution.
  private @Nullable Edge firstCall(Block block) {
    var call = graph.call(block);
    if (call != null) return call;
    for (var entry : block.body().entries()) {
      if (entry instanceof Block child) {
        var found = firstCall(child);
        if (found != null) return found;
      }
    }
    return null;
  }

  /// Each named row is a separate visit to the same call. Only a top-level row starts a new
  /// element. The work limit still covers the whole written instance.
  private void visit(Visit step, ArrayDeque<Step> stack) {
    var call = graph.call(step.block());
    var edge = step.inherited() == null ? call : step.inherited();
    int depth = step.depth();
    if (depth == 1 && step.emitted()) rows = 0;
    var cost = new Charge(step.emitted() && depth > 1, !step.emitted() || edge != null);
    if (!charge(edge, depth, cost)) return;

    var body = graph.rows(step.block());
    if (!body.rows().isEmpty()) {
      int next = step.row() + 1;
      if (next < body.rows().size()) {
        stack.push(new Visit(step.block(), depth, step.inherited(), step.emitted(), next));
      }
      stack.push(new Entries(body.rows().get(step.row()).body().entries(), depth, edge, 0));
    }
    stack.push(new Entries(body.common(), depth, edge, 0));
    // Invalid callers still need a bound for independent checks. Never follow a failed
    // dependency, which may be part of a cycle or have no usable body.
    if (call != null && !graph.invalid.contains(call.target())) {
      stack.push(new Visit(call.target().block(), depth, edge, false, 0));
    }
  }

  /// The stack visits the definition, the common entries and finally this row's additions.
  private void entries(Entries step, ArrayDeque<Step> stack) {
    int next = step.next();
    if (next >= step.entries().size()) return;
    stack.push(new Entries(step.entries(), step.depth(), step.call(), next + 1));
    if (step.entries().get(next) instanceof Block child) {
      var call = graph.call(child);
      stack.push(new Visit(child, step.depth() + 1, call == null ? step.call() : call, true, 0));
    } else if (step.entries().get(next) instanceof Member member) {
      value(member.value(), step.depth(), step.call());
    }
  }

  /// Literal records consume rows and lists contribute to nesting depth.
  private void value(Value value, int depth, @Nullable Edge call) {
    if (value instanceof ListValue list) {
      if (depth >= Parser.NESTING_LIMIT) {
        excess(call, "64 levels of nesting");
        return;
      }
      for (Value item : list.items()) {
        value(item, depth + 1, call);
        if (failed) return;
      }
    } else if (value instanceof RecordValue record) {
      if (!charge(call, depth + 1, new Charge(true, call != null))) return;
      for (Member member : Shapes.members(record)) {
        value(member.value(), depth + 1, call);
        if (failed) return;
      }
    }
  }

  /// Check every applicable bound before allowing a visit to proceed.
  private boolean charge(@Nullable Edge call, int depth, Charge charge) {
    if (depth > Parser.NESTING_LIMIT) excess(call, "64 levels of nesting");
    else if (charge.row() && ++rows > ELEMENT_LIMIT) excess(call, "10,000 rows for this element");
    else if (charge.expanded() && ++work > ELEMENT_LIMIT)
      excess(call, "10,000 units for this instance");
    else if (++total > COMPILE_LIMIT) excess(call, "1,000,000 units for this compile");
    return !failed;
  }

  /// Prefer the call that crossed the limit and include the definition it selected.
  private void excess(@Nullable Edge call, String limitText) {
    failed = true;
    if (call == null) call = first;
    if (call == null) {
      var root = Objects.requireNonNull(current);
      graph.sources.finding(
          Code.TEMPLATE_LIMIT,
          Cause.LIMIT,
          "Expanding `" + root.name() + "` exceeds the limit of " + limitText + ".",
          root.mark(graph.sources));
      return;
    }
    graph.sources.finding(
        Code.TEMPLATE_LIMIT,
        Cause.LIMIT,
        "Expanding `" + call.target().name() + "` exceeds the limit of " + limitText + ".",
        call.mark(graph.sources),
        call.target().mark(graph.sources));
  }
}

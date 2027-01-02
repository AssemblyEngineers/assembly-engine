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
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.jspecify.annotations.Nullable;

/// Walk the written graph in binding order. Each visit consumes a unit before descent, so even an
/// unused exponential graph costs at most the compile limit plus the first excess.
final class TemplateBudget {
  static final int COMPILE_LIMIT = 100_000;
  private static final int ELEMENT_LIMIT = 10_000;
  private final TemplateGraph graph;
  private final int limit;
  private int total;
  private int work;
  private int rows;
  private @Nullable Written current;
  private @Nullable Edge first;
  private boolean failed;

  /// A negative entry index means the block itself has yet to be charged.
  private record Step(Block block, int depth, @Nullable Edge call, boolean emitted, int next) {}

  /// Rows and expansion units have independent limits within an element.
  private record Charge(boolean row, boolean expanded) {}

  TemplateBudget(TemplateGraph graph, int limit) {
    if (limit < 1 || limit > 1_000_000) throw new IllegalArgumentException("Invalid trial limit");
    this.graph = graph;
    this.limit = limit;
  }

  /// Count the complete graph or stop at its first excess.
  int check() {
    for (Written root : graph.roots) {
      if (!graph.usesTemplates(root) || graph.invalid.contains(root)) continue;
      work = 0;
      rows = 0;
      current = root;
      first = firstCall(root.block());
      var stack = new ArrayDeque<Step>();
      stack.push(new Step(root.block(), 1, graph.call(root.block()), !root.definition(), -1));
      while (!stack.isEmpty() && !failed) visit(stack.pop(), stack);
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

  /// Charge the block before descending through its call and then its own body.
  private void visit(Step step, ArrayDeque<Step> stack) {
    Block block = step.block();
    var edge = step.call() == null ? graph.call(block) : step.call();
    int next = step.next();
    if (next < 0) {
      if (!charge(
          edge,
          step.depth(),
          new Charge(step.emitted() && step.depth() > 1, !step.emitted() || edge != null))) return;
      stack.push(new Step(block, step.depth(), edge, step.emitted(), 0));
      if (block.call().isPresent() && edge != null) {
        stack.push(
            new Step(
                Objects.requireNonNull(graph.call(block)).target().block(),
                step.depth(),
                edge,
                false,
                -1));
      }
      return;
    }
    List<?> entries = block.body().entries();
    if (next >= entries.size()) return;
    stack.push(new Step(block, step.depth(), edge, step.emitted(), next + 1));
    if (entries.get(next) instanceof Block child) {
      var childCall = graph.call(child);
      stack.push(new Step(child, step.depth() + 1, childCall == null ? edge : childCall, true, -1));
    } else if (entries.get(next) instanceof Member member) {
      value(member.value(), step.depth(), edge);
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
    else if (++total > limit)
      excess(call, (limit == COMPILE_LIMIT ? "100,000" : "1,000,000") + " units for this compile");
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

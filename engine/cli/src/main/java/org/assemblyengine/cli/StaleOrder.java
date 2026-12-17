package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;

/// The digest graph of a bound design: an edge from each extension element to each extension
/// element that a member it reads a digest through names. It orders the solves of a run that solves
/// every pending element and finds the loops that make an order impossible.
final class StaleOrder {
  private final Map<String, Set<String>> edges;

  private StaleOrder(Map<String, Set<String>> edges) {
    this.edges = edges;
  }

  /// The graph of the extension elements of a bound design. A name that is no extension element
  /// adds no edge, and neither does a member the block leaves out.
  static StaleOrder of(EditorResult.Bound bound, EditorResult.Metadata metadata) {
    var elements = new TreeMap<String, EditorResult.Element>(CodePointOrder.INSTANCE);
    for (var element : bound.elements()) {
      if (!element.component().equals("kernel")) elements.put(element.name(), element);
    }

    var edges = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    for (var element : elements.values()) {
      var targets = new TreeSet<String>(CodePointOrder.INSTANCE);
      metadata.kinds().stream()
          .filter(kind -> kind.component().equals(element.component()))
          .filter(kind -> kind.name().equals(element.kind()))
          .flatMap(kind -> kind.reads().stream())
          .filter(read -> read.read() == EditorResult.ReadKind.DIGEST)
          .forEach(read -> names(element, read.member(), elements.keySet(), targets));
      edges.put(element.name(), targets);
    }
    return new StaleOrder(edges);
  }

  /// Adds the extension elements a member names to the targets.
  private static void names(
      EditorResult.Element element, String member, Set<String> known, Set<String> targets) {
    var value = element.members().get(member);
    if (value == null) return;
    List<JsonValue> items =
        value.value() instanceof JsonArray array ? array.elements() : List.of(value.value());
    for (JsonValue item : items) {
      if (item instanceof JsonString(String name) && known.contains(name)) targets.add(name);
    }
  }

  /// Each set of elements that reach one another, or one element that reaches itself, with its
  /// names in code point order, the sets in order of their first names.
  List<List<String>> loops() {
    var loops = new ArrayList<List<String>>();
    var seen = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (String element : edges.keySet()) {
      if (seen.contains(element)) continue;
      var loop = new TreeSet<String>(CodePointOrder.INSTANCE);
      for (String other : reach(element)) {
        if (reach(other).contains(element)) loop.add(other);
      }
      if (!loop.isEmpty()) {
        seen.addAll(loop);
        loops.add(List.copyOf(loop));
      }
    }
    loops.sort((a, b) -> CodePointOrder.INSTANCE.compare(a.getFirst(), b.getFirst()));
    return loops;
  }

  /// The elements to solve, each after every element to solve that it reaches, the least name first
  /// among those whose predecessors are placed. The graph must have no loop.
  List<String> order(Set<String> toSolve) {
    var remaining = new TreeSet<String>(CodePointOrder.INSTANCE);
    remaining.addAll(toSolve);

    var order = new ArrayList<String>();
    while (!remaining.isEmpty()) {
      String next =
          remaining.stream()
              .filter(element -> reach(element).stream().noneMatch(remaining::contains))
              .findFirst()
              .orElseThrow();
      order.add(next);
      remaining.remove(next);
    }
    return order;
  }

  /// Every element that one or more edges lead to from an element.
  private Set<String> reach(String element) {
    var reached = new TreeSet<String>(CodePointOrder.INSTANCE);
    var pending = new ArrayList<>(edges.getOrDefault(element, Set.of()));
    while (!pending.isEmpty()) {
      String next = pending.removeLast();
      if (reached.add(next)) pending.addAll(edges.getOrDefault(next, Set.of()));
    }
    return reached;
  }
}

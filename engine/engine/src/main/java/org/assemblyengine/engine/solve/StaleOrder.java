package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.ElementScope;

/// The digest graph of a bound design: an edge from each extension element to each extension
/// element that a member it reads a digest through names. It orders the solves of a run that solves
/// every pending element and finds the loops that make an order impossible.
public final class StaleOrder {
  private final Map<String, Set<String>> edges;

  private StaleOrder(Map<String, Set<String>> edges) {
    this.edges = edges;
  }

  /// The graph of the extension elements of a bound design. A name that is no extension element
  /// adds no edge, and neither does a member the block leaves out that has no default.
  public static StaleOrder of(List<EditorResult.Element> bound, EditorResult.Metadata metadata) {
    var elements = new TreeMap<String, EditorResult.Element>(CodePointOrder.INSTANCE);
    for (var element : bound) {
      if (!element.component().equals("kernel")) elements.put(element.name(), element);
    }

    var edges = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    for (var element : elements.values()) {
      var targets = new TreeSet<String>(CodePointOrder.INSTANCE);
      metadata.kinds().stream()
          .filter(kind -> kind.component().equals(element.component()))
          .filter(kind -> kind.name().equals(element.kind()))
          .forEach(kind ->
              kind.reads().stream()
                  .filter(read -> read.read() == EditorResult.ReadKind.DIGEST)
                  .forEach(read ->
                      kind.named(element, read.member())
                          .ifPresent(
                              named -> names(element.name(), named, elements.keySet(), targets))));
      edges.put(element.name(), targets);
    }
    return new StaleOrder(edges);
  }

  /// Extend the digest graph with verified reads and waits without mutating the original graph.
  public StaleOrder withDependencies(Map<String, Set<String>> dependencies) {
    var updated = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    edges.forEach((name, targets) -> {
      var all = new TreeSet<String>(CodePointOrder.INSTANCE);
      all.addAll(targets);
      all.addAll(dependencies.getOrDefault(name, Set.of()));
      updated.put(name, all);
    });
    return new StaleOrder(updated);
  }

  /// Adds the extension elements a member names to the targets.
  private static void names(String owner, JsonValue named, Set<String> known, Set<String> targets) {
    List<JsonValue> items = named instanceof JsonArray array ? array.elements() : List.of(named);
    for (JsonValue item : items) {
      if (item instanceof JsonString(String name)) {
        String identity = ElementScope.reference(owner, name);
        if (known.contains(identity)) targets.add(identity);
      }
    }
  }

  /// Each set of elements that reach one another, or one element that reaches itself, with its
  /// names in code point order, the sets in order of their first names.
  public List<List<String>> loops() {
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

  /// Use the same loop comparison at proposal time and when replaying a guarded edit.
  public static Optional<String> loopReason(
      EditorResult.SolvedBinding before, EditorResult.SolvedBinding after) {
    var original = of(before.elements(), before.metadata());
    var edited = of(after.elements(), after.metadata());
    var loops = edited.newLoops(original);
    if (loops.isEmpty()) return Optional.empty();
    var reasons =
        loops.stream().map(loop -> "digest loop among " + String.join(", ", loop)).toList();
    return Optional.of(String.join(" and ", reasons));
  }

  /// An edit is responsible only for loops containing an edge it added. Check the complete edited
  /// graph, since several additions can close a loop together.
  public List<List<String>> newLoops(StaleOrder before) {
    var starts = new TreeSet<String>(CodePointOrder.INSTANCE);
    edges.forEach((source, targets) -> {
      var old = before.edges.getOrDefault(source, Set.of());
      for (String target : targets) {
        if (!old.contains(target) && reaches(target, source)) starts.add(source);
      }
    });
    if (starts.isEmpty()) return List.of();
    return loops().stream().filter(loop -> loop.stream().anyMatch(starts::contains)).toList();
  }

  /// The elements to solve, each after every element to solve that it reaches, the least name first
  /// among those whose predecessors are placed. The graph must have no loop.
  public List<String> order(Set<String> toSolve) {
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

  /// Whether the references of one element lead to another, directly or through others, so that a
  /// run solves the first after the second.
  public boolean reaches(String from, String to) {
    return reach(from).contains(to);
  }

  /// Includes the marked publishers themselves and all digest reads they depend on.
  public List<String> prerequisites(Set<String> publishers) {
    var needed = new TreeSet<String>(CodePointOrder.INSTANCE);
    needed.addAll(publishers);
    publishers.forEach(name -> needed.addAll(reach(name)));
    for (var loop : loops()) {
      if (needed.contains(loop.getFirst())) {
        throw new IllegalArgumentException("digest loop " + String.join(", ", loop));
      }
    }
    return order(needed);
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

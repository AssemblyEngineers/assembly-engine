package org.assemblyengine.engine.registry;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CodePointOrder;

/// The closure of a component: the components that a chain of one or more `requires` members leads
/// to from it, never the component itself. A component already reached is not walked again, so a
/// cycle ends and a component that two chains lead to is in the closure once.
final class Closure {
  private Closure() {}

  /// The closure of `id`.
  ///
  /// @param requires the ids a component requires, which is called only for ids the lock names
  static Set<String> of(String id, Function<String, List<String>> requires) {
    var reached = new TreeSet<String>(CodePointOrder.INSTANCE);
    var pending = new ArrayDeque<>(requires.apply(id));
    while (!pending.isEmpty()) {
      String next = pending.remove();
      if (!next.equals(id) && reached.add(next)) {
        pending.addAll(requires.apply(next));
      }
    }

    return reached;
  }
}

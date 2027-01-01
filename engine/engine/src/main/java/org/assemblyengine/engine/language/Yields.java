package org.assemblyengine.engine.language;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;

/// Direct rules in world.ae. Cycle checking never adds an inferred rule.
public final class Yields {
  private static final String INVALID_RULE = "AE4400";

  private Yields() {}

  /// A single direction between two assemblies.
  public record Pair(String loser, String winner) {
    private static final Comparator<Pair> ORDER =
        Comparator.comparing(Pair::loser, CodePointOrder.INSTANCE)
            .thenComparing(Pair::winner, CodePointOrder.INSTANCE);
  }

  /// Read the declarations independently of the assembly headers, which a retained local capture
  /// does not include.
  static List<Pair> parse(List<Block> blocks) {
    var declared = new LinkedHashSet<String>();
    var pairs = new ArrayList<Pair>();
    for (var block : blocks) {
      String loser = block.name().text();
      if (!block.type().text().equals("yields")) {
        throw new IllegalArgumentException("Expected only yields after the world block.");
      }
      if (!declared.add(loser)) throw invalid(loser, "repeated declaration");
      var targets = targets(block);
      for (String winner : targets) {
        if (winner.equals(loser)) throw invalid(loser, "an assembly cannot give way to itself");
        pairs.add(new Pair(loser, winner));
      }
    }
    pairs.sort(Pair.ORDER);
    checkCycles(pairs);
    return List.copyOf(pairs);
  }

  /// Accept one nonempty list of bare names, retaining duplicates long enough to refuse them.
  private static List<String> targets(Block block) {
    String loser = block.name().text();
    var members = Shapes.members(block.body());
    if (members.size() != 1
        || !members.getFirst().name().text().equals("to")
        || !(members.getFirst().value() instanceof ListValue list)
        || list.items().isEmpty()) {
      throw invalid(loser, "expected to = [assembly, ...]");
    }
    var targets = new ArrayList<String>();
    var seen = new LinkedHashSet<String>();
    for (var item : list.items()) {
      if (!(item instanceof WordValue word)) throw invalid(loser, "expected an assembly name");
      if (!seen.add(word.text())) throw invalid(loser, "repeated target " + word.text());
      targets.add(word.text());
    }
    return targets;
  }

  /// Validate against current headers rather than historical ownership.
  static void checkNames(List<Pair> pairs, Set<String> assemblies) {
    for (var pair : pairs) {
      if (!assemblies.contains(pair.loser())) throw invalid(pair.loser(), "unknown assembly");
      if (!assemblies.contains(pair.winner())) {
        throw invalid(pair.loser(), "unknown target " + pair.winner());
      }
    }
  }

  /// Remove sources iteratively so a long chain cannot exhaust the call stack.
  private static void checkCycles(List<Pair> pairs) {
    var outgoing = new LinkedHashMap<String, List<String>>();
    var incoming = new LinkedHashMap<String, Integer>();
    for (var pair : pairs) {
      outgoing.computeIfAbsent(pair.loser(), _ -> new ArrayList<>()).add(pair.winner());
      incoming.merge(pair.winner(), 1, Integer::sum);
    }
    var ready = new ArrayDeque<String>();
    for (String name : outgoing.keySet()) {
      if (!incoming.containsKey(name)) ready.add(name);
    }
    while (!ready.isEmpty()) {
      for (String winner : outgoing.getOrDefault(ready.remove(), List.of())) {
        if (incoming.merge(winner, -1, Integer::sum) == 0) ready.add(winner);
      }
    }
    // A target downstream of a cycle may survive too. Follow remaining predecessors to locate
    // a declaration actually in the cycle.
    var predecessor = new LinkedHashMap<String, String>();
    for (var pair : pairs) {
      if (incoming.getOrDefault(pair.loser(), 0) > 0) {
        predecessor.put(pair.winner(), pair.loser());
      }
    }
    if (predecessor.isEmpty()) return;
    var seen = new LinkedHashSet<String>();
    String name = predecessor.keySet().iterator().next();
    while (seen.add(name)) name = Objects.requireNonNull(predecessor.get(name));
    throw invalid(Objects.requireNonNull(predecessor.get(name)), "cycle involving " + name);
  }

  private static IllegalArgumentException invalid(String loser, String reason) {
    return new IllegalArgumentException(invalidRule(loser, reason));
  }

  /// The world header can reject a rule before there is an assembly to plan.
  static String invalidRule(String loser, String reason) {
    return INVALID_RULE
        + " yields "
        + loser
        + ": "
        + reason
        + ". Fix world.ae and run "
        + AssemblyCommands.plan("<assembly>")
        + ".";
  }
}

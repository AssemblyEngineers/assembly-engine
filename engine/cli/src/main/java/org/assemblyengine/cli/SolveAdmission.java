package org.assemblyengine.cli;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.Kind;

/// Admits a standalone solve without treating its stale result as a healthy plan.
final class SolveAdmission {
  private SolveAdmission() {}

  /// Decides from the compile alone, retaining all original findings for a refusal.
  static boolean admits(String target, EditorResult compile) {
    boolean blocked = false;
    List<Finding.Named> staleRoots = List.of();
    for (var diagnostic : compile.findings()) {
      if (diagnostic.standing() == Finding.Standing.WARNING) continue;
      blocked = true;
      if (!(diagnostic.finding() instanceof Finding.Named named)) return false;
      if (staleCandidate(named)) {
        if (staleRoots.isEmpty()) staleRoots = new ArrayList<>();
        staleRoots.add(named);
      } else if (named.code() != Code.LOWERING
          || named.cause() != Cause.DEPENDENCY
          || named.propagation() == Finding.Propagation.NONE) return false;
    }
    if (!blocked) return true;

    // Every propagated dependency ends at another blocking finding from this compile. Checking
    // all roots rejects the command if any branch ends at an unrelated or non-stale failure.
    return !staleRoots.isEmpty() && relatedRoots(target, compile, staleRoots);
  }

  /// Matches a stale or absent solve the element waits for, or the exact legacy lowerer reason.
  private static boolean staleCandidate(Finding.Named finding) {
    if (finding.code() == Code.SOLVED_DATA) return finding.pendingSolve();
    return finding.code() == Code.LOWERING
        && finding.cause() == Cause.REFUSED
        && finding.reason().equals("re-solve " + finding.name());
  }

  /// Checks the named-input relation and limits legacy reasons to actual solved-data members.
  private static boolean relatedRoots(
      String target, EditorResult compile, List<Finding.Named> roots) {
    if (compile.bound().isEmpty() || compile.metadata().isEmpty()) return false;
    if (roots.stream()
        .allMatch(root -> root.name().equals(target) && root.code() == Code.SOLVED_DATA)) {
      return true;
    }

    var binding = index(compile.bound().orElseThrow(), compile.metadata().orElseThrow());
    Set<String> eligible =
        roots.stream().anyMatch(root -> !root.name().equals(target))
            ? binding.dependentsOf(target)
            : Set.of(target);
    for (Finding.Named root : roots) {
      if (!eligible.contains(root.name())) return false;
      if (root.code() == Code.LOWERING
          && !binding.hasSolvedData(root.name(), compile.bound().orElseThrow())) return false;
    }
    return true;
  }

  /// An index of the extension elements and declarations of the same retained binding.
  private record Binding(Map<String, Element> elements, Map<String, Map<String, Kind>> kinds) {
    Kind kind(Element element) {
      var componentKinds = Objects.requireNonNull(kinds.get(element.component()));
      return Objects.requireNonNull(componentKinds.get(element.kind()));
    }

    /// Checks the declaration as well as the presence of a bound solved-data value.
    boolean hasSolvedData(String name, EditorResult.Bound bound) {
      Element element = elements.get(name);
      if (element == null || bound.authoring().isEmpty()) return false;
      var files = bound.authoring().orElseThrow().files().getOrDefault(name, Map.of());
      return kind(element).solved().orElse(Set.of()).stream().anyMatch(files::containsKey);
    }

    /// Finds the target and its transitive dependents without traversing unrelated paths twice.
    Set<String> dependentsOf(String target) {
      Map<String, List<String>> readers = new LinkedHashMap<>();
      for (Element element : elements.values()) {
        Kind kind = kind(element);
        for (var entry : kind.members().entrySet()) {
          var value = kind.named(element, entry.getKey()).orElse(null);
          String type = entry.getValue();
          if ("ELEMENT".equals(type) && value instanceof JsonString name) {
            addReader(readers, name.value(), element.name());
          } else if ("ELEMENTS".equals(type) && value instanceof JsonArray names) {
            for (var item : names.elements()) {
              if (item instanceof JsonString name) addReader(readers, name.value(), element.name());
            }
          }
        }
      }

      var seen = new LinkedHashSet<String>();
      var pending = new ArrayDeque<String>();
      if (elements.containsKey(target)) {
        seen.add(target);
        pending.add(target);
      }
      while (!pending.isEmpty()) {
        String name = pending.removeFirst();
        for (String reader : readers.getOrDefault(name, List.of())) {
          if (seen.add(reader)) pending.addLast(reader);
        }
      }
      return seen;
    }

    private void addReader(Map<String, List<String>> readers, String input, String reader) {
      if (elements.containsKey(input))
        readers.computeIfAbsent(input, _ -> new ArrayList<>()).add(reader);
    }
  }

  /// Indexes registered kinds so kernel blocks cannot be mistaken for extension inputs.
  private static Binding index(EditorResult.Bound bound, EditorResult.Metadata metadata) {
    var kinds = new LinkedHashMap<String, Map<String, Kind>>();
    for (Kind kind : metadata.kinds()) {
      kinds.computeIfAbsent(kind.component(), _ -> new LinkedHashMap<>()).put(kind.name(), kind);
    }

    var elements = new LinkedHashMap<String, Element>();
    for (Element element : bound.elements()) {
      Map<String, Kind> component = kinds.get(element.component());
      if (component != null && component.containsKey(element.kind()))
        elements.put(element.name(), element);
    }
    return new Binding(elements, kinds);
  }
}

package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.core.SourceRange;

/// Expanded names are local to the selected assembly. Paths use solver row order.
public final class ExpansionIndex {
  static final ExpansionIndex EMPTY = new ExpansionIndex(Map.of(), Map.of(), Map.of(), Map.of());
  private final Map<String, Map<String, SourceChain>> elements;
  private final Map<SourceRange, List<String>> instances;
  private final Map<SourceRange, Map<String, SourceChain>> blocks;
  private final Map<String, SourceChain> generated;

  /// The builder freezes the individual paths and names before publishing the index.
  ExpansionIndex(
      Map<String, Map<String, SourceChain>> elements,
      Map<SourceRange, List<String>> instances,
      Map<SourceRange, Map<String, SourceChain>> blocks,
      Map<String, SourceChain> generated) {
    this.elements = Map.copyOf(elements);
    this.instances = Map.copyOf(instances);
    this.blocks = Map.copyOf(blocks);
    this.generated = Map.copyOf(generated);
  }

  /// Names of instances and paths of generated rows, each with its own written call chain.
  public Map<String, SourceChain> generated() {
    return generated;
  }

  static boolean generated(SourceChain chain) {
    return chain.origins().stream().map(Origin::label).anyMatch("Definition"::equals);
  }

  /// The empty path identifies the block, and a path such as beats[1].pitch its value.
  public Map<String, SourceChain> origins(String element) {
    return elements.getOrDefault(element, Map.of());
  }

  /// Ancillary blocks can share an element's name and have their own written origins.
  public Map<String, SourceChain> origins(SourceRange written) {
    return blocks.getOrDefault(written, Map.of());
  }

  /// The names produced by a written instance or nested block, in binding order. The key can be the
  /// complete block or its name token.
  public List<String> names(SourceRange written) {
    return instances.getOrDefault(written, List.of());
  }

  /// Collect both directions in binding order before publishing immutable lookups.
  static final class Builder {
    /// Only generated rows can turn an otherwise local path into a conflict.
    private record Reservation(List<Origin> marks, String parent, String row, PathKind kind) {}

    private final Map<String, Reservation> reservations = new LinkedHashMap<>();
    private final Map<String, Map<String, SourceChain>> elements = new LinkedHashMap<>();
    private final Map<SourceRange, List<String>> instances = new LinkedHashMap<>();
    private final Map<SourceRange, Map<String, SourceChain>> blocks = new LinkedHashMap<>();
    private final Map<String, SourceChain> generated = new LinkedHashMap<>();

    /// Only elements own a unique name. Every block has a written range.
    void add(String element, Map<String, SourceChain> paths, Namespace namespace) {
      var immutable = Collections.unmodifiableMap(new LinkedHashMap<>(paths));
      var root = Objects.requireNonNull(paths.get(""));
      var key = root.token();
      if (!root.origins().isEmpty() && root.origins().getFirst().label().equals("Row")) {
        key = root.origins().getFirst().range();
      }
      blocks.put(key, immutable);
      if (namespace == Namespace.ELEMENT) elements.put(element, immutable);
    }

    void reserve(String name, Origin origin) {
      reservations.putIfAbsent(name, new Reservation(List.of(origin), "", "", PathKind.WRITTEN));
    }

    boolean hasDeclarations() {
      return !reservations.isEmpty();
    }

    /// Keep the first origin for each path. Ordinary paths can repeat across different elements.
    boolean row(
        String path,
        String parent,
        String row,
        List<Origin> marks,
        PathKind kind,
        TemplateSources sources) {
      var current = new Reservation(marks, parent, row, kind);
      var prior = reservations.putIfAbsent(path, current);
      if (prior == null) return true;
      if (current.kind() == PathKind.GENERATED) collision(path, current, prior, sources);
      else if (prior.kind() == PathKind.GENERATED) collision(path, prior, current, sources);
      return false;
    }

    /// Point to the row that generated the conflicting name, regardless of declaration order.
    private static void collision(
        String path, Reservation generated, Reservation other, TemplateSources sources) {
      var related = new ArrayList<>(generated.marks().subList(1, generated.marks().size()));
      related.addAll(other.marks());
      sources.finding(
          Code.TEMPLATE_ROW,
          Cause.DUPLICATE_ELEMENT,
          "Row `"
              + generated.row()
              + "` of `"
              + generated.parent()
              + "` would make another `"
              + path
              + "`.",
          generated.marks().getFirst(),
          related.toArray(Origin[]::new));
    }

    /// Keep both namespaces searchable by written range, but reserve only generated element names.
    void name(SourceChain written, String name, Namespace namespace) {
      instances.computeIfAbsent(written.token(), _ -> new ArrayList<>()).add(name);
      if (namespace == Namespace.ELEMENT && ExpansionIndex.generated(written)) {
        generated.putIfAbsent(name, written);
      }
    }

    ExpansionIndex build() {
      if (blocks.isEmpty()) return EMPTY;
      instances.replaceAll((_, names) -> List.copyOf(names));
      return new ExpansionIndex(elements, instances, blocks, generated);
    }
  }

  /// A generated path must be unique even among otherwise local names.
  enum PathKind {
    WRITTEN,
    GENERATED
  }

  /// Ancillary blocks may share a name with an element.
  enum Namespace {
    ELEMENT,
    ANCILLARY
  }
}

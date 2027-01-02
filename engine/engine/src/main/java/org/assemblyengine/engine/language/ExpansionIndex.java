package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.core.SourceRange;

/// Expanded names are local to the selected assembly. Paths use solver row order.
public final class ExpansionIndex {
  static final ExpansionIndex EMPTY = new ExpansionIndex(Map.of(), Map.of(), Map.of());
  private final Map<String, Map<String, SourceChain>> elements;
  private final Map<SourceRange, List<String>> instances;
  private final Map<SourceRange, Map<String, SourceChain>> blocks;

  /// The builder freezes the individual paths and names before publishing the index.
  ExpansionIndex(
      Map<String, Map<String, SourceChain>> elements,
      Map<SourceRange, List<String>> instances,
      Map<SourceRange, Map<String, SourceChain>> blocks) {
    this.elements = Map.copyOf(elements);
    this.instances = Map.copyOf(instances);
    this.blocks = Map.copyOf(blocks);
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
    private final Map<String, Map<String, SourceChain>> elements = new LinkedHashMap<>();
    private final Map<SourceRange, List<String>> instances = new LinkedHashMap<>();
    private final Map<SourceRange, Map<String, SourceChain>> blocks = new LinkedHashMap<>();

    /// Only elements own a unique name. Every block has a written range.
    void add(String element, Map<String, SourceChain> paths, Namespace namespace) {
      var immutable = Collections.unmodifiableMap(new LinkedHashMap<>(paths));
      blocks.put(Objects.requireNonNull(paths.get("")).token(), immutable);
      if (namespace == Namespace.ELEMENT) elements.put(element, immutable);
    }

    void name(SourceRange written, String name) {
      instances.computeIfAbsent(written, _ -> new ArrayList<>()).add(name);
    }

    ExpansionIndex build() {
      if (blocks.isEmpty()) return EMPTY;
      instances.replaceAll((_, names) -> List.copyOf(names));
      return new ExpansionIndex(elements, instances, blocks);
    }
  }

  /// Ancillary blocks may share a name with an element.
  enum Namespace {
    ELEMENT,
    ANCILLARY
  }
}

package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.core.SourceRange;

/// Expanded names are local to the selected assembly. Paths use solver row order.
public final class ExpansionIndex {
  private final Map<String, Map<String, SourceChain>> elements;
  private final Map<SourceRange, List<String>> instances;
  private final Map<SourceRange, Map<String, SourceChain>> blocks;

  ExpansionIndex(Map<String, Map<String, SourceChain>> elements, Map<SourceRange, List<String>> instances,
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

  /// The names produced by a written instance or nested block, in binding order.
  /// The key can be the complete block or its name token.
  public List<String> names(SourceRange written) {
    return instances.getOrDefault(written, List.of());
  }

  static final class Builder {
    private final Map<String, Map<String, SourceChain>> elements = new LinkedHashMap<>();
    private final Map<SourceRange, List<String>> instances = new LinkedHashMap<>();
    private final Map<SourceRange, Map<String, SourceChain>> blocks = new LinkedHashMap<>();

    void add(String element, Map<String, SourceChain> paths, boolean unique) {
      var immutable = Collections.unmodifiableMap(new LinkedHashMap<>(paths));
      blocks.put(paths.get("").token(), immutable);
      if (unique) elements.put(element, immutable);
    }

    void name(SourceRange written, String name) {
      instances.computeIfAbsent(written, _ -> new ArrayList<>()).add(name);
    }

    ExpansionIndex build() {
      instances.replaceAll((_, names) -> List.copyOf(names));
      return new ExpansionIndex(elements, instances, blocks);
    }
  }
}

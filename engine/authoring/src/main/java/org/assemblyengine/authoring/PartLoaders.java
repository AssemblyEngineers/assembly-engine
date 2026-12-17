package org.assemblyengine.authoring;

import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.solve.LockedComponent;

/// The class loaders of the parts of a load that keeps every part rule. Each part gets its own,
/// over its component's engine part, and sees the exports of the parts of the components in its
/// closure. A component that two chains lead to is reached through one loader by both.
final class PartLoaders {
  private PartLoaders() {}

  /// A loader for each part, by component id, with every export wired before any class loads.
  static SortedMap<String, PartClassLoader> of(List<LockedComponent> components) {
    var loaders = new TreeMap<String, PartClassLoader>(CodePointOrder.INSTANCE);
    for (LockedComponent component : components) {
      component
          .authoring()
          .ifPresent(part ->
              loaders.put(
                  component.id(),
                  new PartClassLoader(
                      component.id(), PartRules.classes(part), component.engine())));
    }

    for (LockedComponent component : components) {
      PartClassLoader loader = loaders.get(component.id());
      if (loader == null) {
        continue;
      }
      for (LockedComponent reached : components) {
        PartClassLoader exporter = loaders.get(reached.id());
        if (exporter != null && component.closure().contains(reached.id())) {
          reached
              .authoring()
              .ifPresent(part -> part.exports().forEach(pkg -> loader.exportedBy(pkg, exporter)));
        }
      }
    }
    return loaders;
  }
}

package org.assemblyengine.authoring.api;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// What a solve reads: the element, the elements it names, the site's settings, the world of the
/// site's stored snapshot, the site's bounds and protections, and the physical check.
public interface Problem extends ProblemWorld {
  /// The element being solved, of one of the solver's kinds.
  Element element();

  /// An element that a member of the solved element names, with its members and data files.
  ///
  /// @throws IllegalArgumentException when no member of the solved element names it
  Element named(Name element);

  /// A setting of any group, which a component the site uses registered.
  ///
  /// @throws IllegalArgumentException when no locked component registers the group, two used
  ///   components register it, or the group declares no such setting
  Setting setting(Name group, Name setting);

  /// The world of the site's stored snapshot, read only.
  @Override
  SnapshotWorld world();

  /// Present marked peer boxes, ordered by element then full member path.
  List<ElementArea> otherAreas();

  /// The same peer boxes with their paths, including the record index and field for nested boxes.
  ///
  /// Implementations with only top-level areas can use the default.
  default List<ElementAreaPath> otherAreaPaths() {
    return otherAreas().stream()
        .map(area -> new ElementAreaPath(area, area.member().text()))
        .toList();
  }

  /// The site's bounds.
  Box bounds();

  /// The boxes of the site's protections, in the order of their names.
  List<Box> protections();

  /// The cells that would be left unsupported if the given cells were cleared, by the kernel's
  /// physical rules over [#world()], in the order of [Position].
  List<Position> stranded(List<Position> removed);

  /// Captured component-wide and element-owned files, in code point order of their relative paths.
  List<StoreName> storeNames();

  /// The captured file, or empty if it was absent, as an independent read-only view at position
  /// zero.
  ///
  /// @throws NullPointerException when the name is null
  Optional<ByteBuffer> storeFile(StoreName name);
}

/// Keeps the rule-world descriptor available to authoring parts compiled against it.
interface ProblemWorld {
  /// The world of the site's stored snapshot, read only.
  WorldView world();
}

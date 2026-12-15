package org.assemblyengine.authoring.api;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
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

  /// The peer areas visible to [#otherAreaPaths()] that share a cell with any subject box.
  ///
  /// Intersections are inclusive on all three axes and use the given coordinates without clipping
  /// to site bounds. Each matching peer path appears once, with its full declared box, in the same
  /// element and member path order as [#otherAreaPaths()]. An empty subject list gives an empty
  /// result.
  ///
  /// The Engine records the query and its result, even when there were no matches. A saved solve
  /// becomes stale if replay gives a different result. Other implementations can use the default,
  /// which filters their [#otherAreaPaths()] view.
  ///
  /// @param subjectAreas the boxes to test, in any order and with duplicates allowed
  /// @return an unmodifiable list of the matching peer areas and their paths
  /// @throws NullPointerException when the list or any box is null
  /// @since 0.2.3
  default List<ElementAreaPath> intersectingAreaPaths(List<Box> subjectAreas) {
    var subjects = List.copyOf(subjectAreas);
    if (subjects.isEmpty()) return List.of();
    return otherAreaPaths().stream()
        .filter(
            peer -> subjects.stream().anyMatch(subject -> sharesCell(subject, peer.area().box())))
        .toList();
  }

  /// Comparing the corners directly includes shared faces without overflowing at a coordinate
  /// limit.
  private static boolean sharesCell(Box first, Box second) {
    return first.min().x() <= second.max().x()
        && second.min().x() <= first.max().x()
        && first.min().y() <= second.max().y()
        && second.min().y() <= first.max().y()
        && first.min().z() <= second.max().z()
        && second.min().z() <= first.max().z();
  }

  /// The site's bounds.
  Box bounds();

  /// The boxes of the site's protections, in the order of their names.
  List<Box> protections();

  /// The cells that would be left unsupported if the given cells were cleared, by the kernel's
  /// physical rules over [#world()], in the order of [Position].
  ///
  /// The Engine records this check as an edit with no replacements, as in [#stranded(List, Map)].
  List<Position> stranded(List<Position> removed);

  /// The cells left unsupported by one simultaneous edit of [#world()], using the same floating,
  /// falling and decay rules as [#stranded(List)]. Every removed or replaced position belongs to
  /// the edit, even if the final state equals the captured state. A replacement at a removed
  /// position takes precedence over clearing it. A replaced cell can itself be reported if its
  /// final state is unsupported.
  ///
  /// The Engine evaluates the edit against the immutable stored snapshot and records the outcome,
  /// including an empty result or a refusal. A saved solve becomes stale if replay changes the
  /// outcome or the check cannot be replayed. The check does not authorize an edit or validate a
  /// plan. With no replacements this is the removal-only check.
  ///
  /// @param removed the positions to clear, in any order and with duplicates allowed
  /// @param replacements the final state at each replacement position, in any order. Each block
  ///   must be registered in the capture, with every property supplied at a legal value. The check
  ///   never fills in default properties.
  /// @return the distinct unsupported cells in [Position] order, in an unmodifiable list
  /// @throws NullPointerException if either input or any position or state is null
  /// @throws IllegalArgumentException if a replacement is not an exact state in the captured
  ///   registry
  /// @throws IllegalStateException if there is no stored snapshot or any edited position is unknown
  /// @throws UnsupportedOperationException if replacements are supplied to an implementation that
  ///   only supports removals
  /// @since 0.2.3
  default List<Position> stranded(List<Position> removed, Map<Position, BlockState> replacements) {
    var clears = List.copyOf(removed);
    if (!Map.copyOf(replacements).isEmpty()) {
      throw new UnsupportedOperationException("Replacement queries are not supported");
    }
    return List.copyOf(stranded(clears));
  }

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

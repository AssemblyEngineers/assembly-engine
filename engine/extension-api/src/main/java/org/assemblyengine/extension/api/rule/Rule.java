package org.assemblyengine.extension.api.rule;

import java.util.List;
import org.assemblyengine.extension.api.Element;

/// Checks one element of its kind against the world the plan leaves. The plan calls it after every
/// element is composed, one call at a time, for each element of the kind it was registered for that
/// sets at least one cell, whether or not those cells are already in place. An element that sets no
/// cell has nothing for the rule's view to start from, so it is not checked. It keeps nothing
/// between calls and sees no other rule's findings.
@FunctionalInterface
public interface Rule {
  /// Checks an element.
  ///
  /// @param element the element, which gives its members as a lowerer reads them
  /// @param view the world the plan leaves, within the declared margin or, for a finished rule,
  ///   within the declared height straight above the cells the element sets, including those cells
  /// @return one text for each problem it finds, each at most 200 code points with no line break,
  ///   or an empty list when the element passes
  List<String> check(Element element, WorldView view);
}

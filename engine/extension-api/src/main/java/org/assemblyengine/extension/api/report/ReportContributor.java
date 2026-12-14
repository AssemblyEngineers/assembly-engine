package org.assemblyengine.extension.api.report;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.read.Facet;

/// Writes what its component worked out about one element of its kind into the plan. The plan calls
/// it after composition, one call at a time, for each element of the kind that has a cell in the
/// plan. An element whose `planned` cells are empty is not reported on: one that sets no cell, one
/// every cell of which is already in place, and one that lost every cell it sets to another
/// element. It keeps nothing between calls and raises no finding.
@FunctionalInterface
public interface ReportContributor {
  /// Reports on an element.
  ///
  /// @param element the element, which gives its members as a lowerer reads them
  /// @param planned the cells of the plan that the element owns or co-owns, each with the block and
  ///   properties the plan writes there
  /// @return the element's report, never null
  Report contribute(Element element, Facet planned);
}

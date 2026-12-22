package org.assemblyengine.extension.api.report;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.read.Facet;

/// Writes what its component worked out about one element of its kind into the plan. The plan calls
/// it after composition, one call at a time, for each element of the kind that has a cell in the
/// plan. An element whose `planned` cells are empty is not reported on: one that sets no cell, one
/// every cell of which is already in place, one that lost every cell it sets to another element,
/// and one whose only writes are the air of a clear or of an `EARTH` part, which no element owns.
/// It keeps nothing between calls and raises no finding.
///
/// The plan calls [#contribute(Element, Facet, Facet)]. A contributor that needs only the element
/// and the cells it has in the plan implements [#contribute(Element, Facet)] alone, which the other
/// method calls unless it is overridden.
@FunctionalInterface
public interface ReportContributor {
  /// Reports on an element.
  ///
  /// @param element the element, which gives its members as a lowerer reads them
  /// @param planned the cells of the plan that the element owns or co-owns, each with the block and
  ///   properties the plan writes there
  /// @return the element's report, never null
  Report contribute(Element element, Facet planned);

  /// Reports on an element and on what the plan replaces for it. By default this gives the report
  /// of [#contribute(Element, Facet)]. A contributor that counts what the plan removes, such as the
  /// water a structure displaces, overrides it. It still implements [#contribute(Element, Facet)],
  /// which the plan then does not call. A component whose contributor reads `replaced` declares
  /// extension API 0.5.24 or later.
  ///
  /// `replaced` holds each cell the plan writes for the element: every cell of `planned`, and each
  /// cell of air that a clear or an `EARTH` part of the element writes, which no element owns and
  /// `planned` leaves out. An `EARTH` part of any other block owns its cells, so they are in both.
  /// A cell two elements co-own is in the `replaced` of both. A cell that is already in place, one
  /// the element lost to another element and one only another element writes are in neither. Each
  /// cell of `replaced` has the block and properties the plan's snapshot gives it, before anything
  /// is written. Air is a block like any other, and a block entity's payload is left out. The world
  /// as it is while the plan is made is not read.
  ///
  /// @param element the element, which gives its members as a lowerer reads them
  /// @param planned the cells of the plan that the element owns or co-owns, each with the block and
  ///   properties the plan writes there
  /// @param replaced the cells the plan writes for the element, each with the content it replaces
  /// @return the element's report, never null
  default Report contribute(Element element, Facet planned, Facet replaced) {
    return contribute(element, planned);
  }
}

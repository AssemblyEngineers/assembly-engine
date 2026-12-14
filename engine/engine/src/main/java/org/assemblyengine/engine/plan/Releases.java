package org.assemblyengine.engine.plan;

import java.util.List;

/// The elements a plan releases: the ones the ownership index records and the site does not have.
///
/// @param names the names of the elements, in code point order
/// @param through the number of the index manifest's `receipt`, the point in the index's history
///   the releases are from; zero when the index has no receipt
record Releases(List<String> names, long through) {
  /// A plan that releases nothing.
  static final Releases NONE = new Releases(List.of(), 0);
}

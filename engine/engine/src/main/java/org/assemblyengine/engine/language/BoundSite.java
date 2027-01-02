package org.assemblyengine.engine.language;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.space.Box;

/// The files of a site that bound without a finding, and what its `site` block says.
///
/// @param name the name of the site's `site` block
/// @param dimension the dimension every cell of the site is in
/// @param bounds the cells the site may write
/// @param files the site's files, in the order they were read
/// @param uses the components the site's own design files use
/// @param defaults the element or file of each member an extension element leaves out whose kind
///   declares one, by element name and then by member
record BoundSite(
    String name,
    String dimension,
    Box bounds,
    List<BoundFile> files,
    List<String> uses,
    Map<String, Map<String, Site.Default>> defaults,
    List<FieldNames.Open> open,
    ExpansionIndex expansion) {
  BoundSite {
    uses = List.copyOf(uses);
    defaults = Map.copyOf(defaults);
    open = List.copyOf(open);
  }
}

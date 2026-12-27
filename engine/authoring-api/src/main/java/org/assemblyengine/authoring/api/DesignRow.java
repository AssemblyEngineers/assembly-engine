package org.assemblyengine.authoring.api;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Name;

/// A related element. For incoming questions the reference is on this element. For outgoing
/// questions it is on the subject and each row carries the subject's complete reference.
///
/// @param component the component that declares the kind
/// @param kind the kind of the element
/// @param name the name of the element
/// @param reference the member connecting the two elements
/// @param referenced all the names it holds in member order, including repetitions
/// @param defaulted whether the reference comes from the kind's default
/// @param written the requested members that the design wrote, in name order
/// @since 0.2.13
public record DesignRow(
    String component,
    Name kind,
    Name name,
    Name reference,
    List<Name> referenced,
    boolean defaulted,
    Map<Name, DesignValue> written) {
  /// Copies both collections. An omitted member stays out of the map.
  public DesignRow {
    Objects.requireNonNull(component);
    Objects.requireNonNull(kind);
    Objects.requireNonNull(name);
    Objects.requireNonNull(reference);
    referenced = List.copyOf(referenced);
    var sorted = new TreeMap<Name, DesignValue>(Comparator.comparing(Name::text));
    sorted.putAll(Map.copyOf(written));
    written = Collections.unmodifiableMap(new TreeMap<>(sorted));
  }
}

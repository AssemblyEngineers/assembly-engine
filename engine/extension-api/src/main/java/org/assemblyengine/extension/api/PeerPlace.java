package org.assemblyengine.extension.api;

import java.util.LinkedHashSet;
import java.util.List;

/// A conservative bound on where an element can matter to a neighbor. The component must cover
/// every cell where it can have an effect, for every legal value, setting and covered reference,
/// including curves and rounding. If it cannot establish a bound, leave the kind unbounded.
///
/// The engine expands each box separately. A missing or unreadable value, a negative distance, an
/// overflow or a reference outside the declared coverage makes the whole place unknown.
///
/// @param geometry top-level BOX or POSITIONS members, or INTEGERS members holding XYZ triples
/// @param horizontal blocks added at each end of X and Z
/// @param up blocks added above the highest Y
/// @param down blocks added below the lowest Y
/// @param distances INTEGER or INTEGERS members whose full values add to the horizontal reach
/// @param omittedAsZero optional distance lists that add zero when absent
/// @param coveredReferences top-level ELEMENT or ELEMENTS members whose possible effects fit within
///   the declared bound, including effects through further references
public record PeerPlace(
    List<Name> geometry,
    long horizontal,
    long up,
    long down,
    List<Name> distances,
    List<Name> omittedAsZero,
    List<Name> coveredReferences) {
  /// Copies the names and checks the bound. Registration checks the kind's member declarations.
  ///
  /// @throws NullPointerException for a null list or entry
  /// @throws IllegalArgumentException for empty geometry, repeated names, overlapping roles,
  ///   negative distances or an omission rule outside the distance members
  public PeerPlace {
    geometry = List.copyOf(geometry);
    distances = List.copyOf(distances);
    omittedAsZero = List.copyOf(omittedAsZero);
    coveredReferences = List.copyOf(coveredReferences);
    if (geometry.isEmpty() || horizontal < 0 || up < 0 || down < 0) {
      throw new IllegalArgumentException("a peer place needs geometry and nonnegative reach");
    }
    var names = new LinkedHashSet<Name>();
    for (var role : List.of(geometry, distances, coveredReferences)) {
      for (var name : role) {
        if (!names.add(name)) throw new IllegalArgumentException("repeated peer place member");
      }
    }
    if (new LinkedHashSet<>(omittedAsZero).size() != omittedAsZero.size()
        || !distances.containsAll(omittedAsZero)) {
      throw new IllegalArgumentException("a zero rule needs a distinct distance member");
    }
  }
}

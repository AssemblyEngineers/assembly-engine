package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Name;

/// An ordered element selection with accepted kinds and inclusive count bounds. A new session
/// starts with an empty selection even if the minimum is positive. The minimum applies when a
/// client submits a replacement selection.
///
/// @param name the control name, unique among the tool's picks
/// @param kinds the explicitly accepted element kinds, each listed once
/// @param min the smallest submitted count. Zero allows the client to clear the selection.
/// @param max the largest submitted count, at most 64
/// @param aspect an additional way to match, by a registered claim. Requires authoring API 0.2.20
///   and extension API 0.5.32.
public record Pick(Name name, List<Name> kinds, int min, int max, Optional<Aspect.Id> aspect) {
  /// Accepts only the named kinds, at least one.
  ///
  /// @param name the control name
  /// @param kinds the accepted kinds, each listed once
  /// @param min the smallest submitted count
  /// @param max the largest submitted count, at most 64
  public Pick(Name name, List<Name> kinds, int min, int max) {
    this(name, kinds, min, max, Optional.empty());
  }

  /// Accepts each named kind and every kind claiming the aspect. The tool's component must define
  /// the aspect or require its owner directly. A claim says nothing about the presence or values of
  /// members on an individual element.
  ///
  /// @param name the control name
  /// @param kinds the explicitly accepted kinds, possibly empty
  /// @param min the smallest submitted count
  /// @param max the largest submitted count, at most 64
  /// @param aspect the additional claim that qualifies a kind
  /// @since 0.2.20
  public Pick(Name name, List<Name> kinds, int min, int max, Aspect.Id aspect) {
    this(name, kinds, min, max, Optional.of(aspect));
  }

  /// Copies the kinds in the supplied order.
  ///
  /// @param name the control name
  /// @param kinds the explicitly accepted kinds, each listed once
  /// @param min the smallest submitted count
  /// @param max the largest submitted count, at most 64
  /// @param aspect the additional claim, empty for a kind-only pick
  /// @throws NullPointerException when the name, the list or a kind is null
  /// @throws IllegalArgumentException when neither a kind nor an aspect is given, a kind repeats or
  ///   the bounds are outside 0 through 64 or reversed
  /// @since 0.2.20
  public Pick {
    Objects.requireNonNull(name, "a pick needs a name");
    kinds = List.copyOf(kinds);
    Objects.requireNonNull(aspect, "aspect");
    if (aspect.isEmpty() || !kinds.isEmpty()) {
      Checks.kinds(kinds, "a pick");
    }
    if (min < 0 || max > 64 || min > max) {
      throw new IllegalArgumentException("pick counts must be ordered within 0 to 64");
    }
  }

  /// The additional aspect that qualifies a kind, empty for a kind-only pick.
  ///
  /// @return the aspect ID when the pick accepts claimants, otherwise empty
  /// @since 0.2.20
  @Override
  public Optional<Aspect.Id> aspect() {
    return aspect;
  }

  /// Keep the four-component record hash for kind-only picks.
  @Override
  public int hashCode() {
    int hash = 31 * name.hashCode() + kinds.hashCode();
    hash = 31 * hash + min;
    hash = 31 * hash + max;
    return aspect.isEmpty() ? hash : 31 * hash + aspect.hashCode();
  }

  @Override
  public String toString() {
    return "Pick[name="
        + name
        + ", kinds="
        + kinds
        + ", min="
        + min
        + ", max="
        + max
        + (aspect.isEmpty() ? "" : ", aspect=" + aspect)
        + "]";
  }
}

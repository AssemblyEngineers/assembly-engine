package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.space.Box;

/// A localized reason a solve stopped or left part of its task unresolved.
///
/// @param reason the message to show for this location
/// @param box the inclusive region the reason concerns
/// @param subject the associated element member, row or field, or empty for a spatial report only
public record Stop(String reason, Box box, Optional<StopSubject> subject) {
  /// Checks the parts.
  ///
  /// @throws NullPointerException when a part is null
  public Stop {
    Objects.requireNonNull(reason, "a stop needs a reason");
    Objects.requireNonNull(box, "a stop needs a box");
    Objects.requireNonNull(subject, "a stop needs its subject option");
  }

  /// Reports a stop by region only.
  ///
  /// @param reason the message to show for this location
  /// @param box the inclusive region the reason concerns
  /// @throws NullPointerException when an argument is null
  public Stop(String reason, Box box) {
    this(reason, box, Optional.empty());
  }

  /// Reports a stop by region and associates it with an element member.
  ///
  /// @param reason the message to show for this location
  /// @param box the inclusive region the reason concerns
  /// @param subject the declared member, list row or record field to associate with this stop
  /// @throws NullPointerException when an argument is null
  public Stop(String reason, Box box, StopSubject subject) {
    this(reason, box, Optional.of(subject));
  }
}

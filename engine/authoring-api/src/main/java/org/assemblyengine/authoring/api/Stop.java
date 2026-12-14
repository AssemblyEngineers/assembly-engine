package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.space.Box;

/// Why a solve stopped, the cells it concerns, and optionally the responsible setting.
///
/// @param reason why the solve stopped there
/// @param box the cells it concerns
/// @param subject the responsible setting in the captured design, if known
public record Stop(String reason, Box box, Optional<StopSubject> subject) {
  /// Checks the parts.
  ///
  /// @throws NullPointerException when a part is null
  public Stop {
    Objects.requireNonNull(reason, "a stop needs a reason");
    Objects.requireNonNull(box, "a stop needs a box");
    Objects.requireNonNull(subject, "a stop needs its subject option");
  }

  /// Reports a stop without a setting.
  public Stop(String reason, Box box) {
    this(reason, box, Optional.empty());
  }

  /// Reports a stop at a setting.
  public Stop(String reason, Box box, StopSubject subject) {
    this(reason, box, Optional.of(subject));
  }
}

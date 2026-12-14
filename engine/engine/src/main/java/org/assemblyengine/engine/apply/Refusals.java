package org.assemblyengine.engine.apply;

import java.util.List;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;

/// What a pipeline reads out of a step's outcome when it stops at a refusal, so that the check for
/// a done outcome and the return that follows it are two lines.
final class Refusals {
  private Refusals() {}

  /// The findings of an outcome that was refused.
  ///
  /// @param refused an outcome the caller has found not to be done
  /// @throws IllegalArgumentException if the outcome is done
  static List<Finding> findings(Outcome<?> refused) {
    return switch (refused) {
      case Outcome.Refused<?> refusal -> refusal.findings();
      case Outcome.Done<?> _ ->
          throw new IllegalArgumentException("a done outcome has no findings");
    };
  }
}

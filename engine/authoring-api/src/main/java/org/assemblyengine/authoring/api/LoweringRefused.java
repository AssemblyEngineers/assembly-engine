package org.assemblyengine.authoring.api;

import java.util.List;

/// The reasons a plan would refuse a list of forms.
///
/// @param causes the cause names a plan's finding would carry, such as `unfit_path` or
///   `outside_bounds`, in its order
/// @since 0.2.4
public record LoweringRefused(List<String> causes) implements Lowering {
  /// Copies the causes.
  ///
  /// @throws NullPointerException when the list is null or holds null
  /// @throws IllegalArgumentException when there is no cause
  public LoweringRefused {
    causes = List.copyOf(causes);
    if (causes.isEmpty()) {
      throw new IllegalArgumentException("a refusal needs a cause");
    }
  }
}

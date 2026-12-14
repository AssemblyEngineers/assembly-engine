package org.assemblyengine.engine.core;

import java.util.List;
import java.util.function.Function;

/// How an operation ended when it can only be done or refused.
///
/// @param <T> what a done operation gives
public sealed interface Outcome<T> {
  /// Gives the outcome of the same operation with what it gave changed by `change`, or the same
  /// refusal when it was refused.
  ///
  /// @param change turns what a done operation gave into what the caller wants
  /// @param <U> what the changed outcome gives
  default <U> Outcome<U> map(Function<T, U> change) {
    return switch (this) {
      case Done<T> done -> new Done<>(change.apply(done.value()));
      case Refused<T> refused -> refused.refusedAs();
    };
  }

  /// The operation was done.
  ///
  /// @param value what it gave
  record Done<T>(T value) implements Outcome<T> {}

  /// The operation was refused and changed nothing.
  ///
  /// @param findings what refused it, never empty
  record Refused<T>(List<Finding> findings) implements Outcome<T> {
    /// Copies the findings and requires a reason for the refusal.
    public Refused {
      findings = List.copyOf(findings);
      if (findings.isEmpty()) {
        throw new IllegalArgumentException("a refusal has no findings");
      }
    }

    /// The same refusal for an operation that would have given another type, for a caller that
    /// passes on a refusal it did not make.
    ///
    /// @param <U> what the other operation would have given
    public <U> Refused<U> refusedAs() {
      return new Refused<>(findings);
    }
  }
}

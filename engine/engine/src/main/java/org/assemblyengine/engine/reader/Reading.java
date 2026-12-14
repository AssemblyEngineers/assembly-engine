package org.assemblyengine.engine.reader;

import java.util.function.Function;

/// The value a reader accepted or the reason it refused its input.
public sealed interface Reading<T> permits Reading.Accepted, Reading.Refused {
  /// Gives the reading of the same input with the accepted value changed by `change`, or the same
  /// refusal when the input was refused.
  ///
  /// @param change turns the accepted value into what the caller wants
  /// @param <U> what the changed reading holds
  default <U> Reading<U> map(Function<T, U> change) {
    return switch (this) {
      case Accepted<T> accepted -> new Accepted<>(change.apply(accepted.value()));
      case Refused<T> refused -> refused.refusedAs();
    };
  }

  /// A value that passed the reader's checks.
  record Accepted<T>(T value) implements Reading<T> {}

  /// Input that failed a reader's checks.
  record Refused<T>(Refusal refusal) implements Reading<T> {
    /// The same refusal as a reading that would have held another type.
    ///
    /// @param <U> what the other reading would have held
    <U> Refused<U> refusedAs() {
      return new Refused<>(refusal);
    }
  }
}

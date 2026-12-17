package org.assemblyengine.engine.command;

import java.util.Objects;

/// An exact reduced language number together with its canonical spelling.
public record NumericValue(long numerator, long denominator, String text) {
  /// Rejects an absent spelling.
  public NumericValue {
    Objects.requireNonNull(text, "a numeric value needs its spelling");
  }
}

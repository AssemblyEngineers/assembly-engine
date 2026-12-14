package org.assemblyengine.extension.api.lowering;

import java.util.Objects;
import org.assemblyengine.extension.api.Rational;

/// Where along a sweep's path a key is, counted in stations from the first.
public sealed interface Place {
  /// A key at a station of an index, which may lie past the last station.
  ///
  /// @param index the station's index, from 0
  record Station(long index) implements Place {
    /// Checks the index.
    ///
    /// @throws IllegalArgumentException when the index is below 0
    public Station {
      if (index < 0) {
        throw new IllegalArgumentException("a station's index is not below 0, not " + index);
      }
    }
  }

  /// A key at a fraction of the path: 0 at the first station and 1 at the last.
  ///
  /// @param fraction the fraction, from 0 to 1
  record Fraction(Rational fraction) implements Place {
    /// Checks the fraction.
    ///
    /// @throws NullPointerException when the fraction is null
    /// @throws IllegalArgumentException when the fraction is below 0 or above 1
    public Fraction {
      Objects.requireNonNull(fraction, "a place needs a fraction");
      if (fraction.numerator() < 0 || fraction.numerator() > fraction.denominator()) {
        throw new IllegalArgumentException("a fraction of a path lies from 0 to 1");
      }
    }
  }
}

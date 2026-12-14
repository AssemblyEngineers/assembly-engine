package org.assemblyengine.extension.api;

/// An exact number: a numerator over a positive denominator with no common factor, so two equal
/// values are two equal records and zero is only `0/1`. A lowerer reads one from a member of type
/// [Member.Type#NUMBER] and rounds it with [#floor()], [#ceil()] and [#round()]. The record has no
/// arithmetic: a lowerer that adds or multiplies two of them does so on the `long` fields, where an
/// overflow wraps the same way on every machine.
///
/// @param numerator the numerator, which carries the sign of the value
/// @param denominator the denominator, which is positive
public record Rational(long numerator, long denominator) {
  /// Checks that the parts are reduced.
  ///
  /// @throws IllegalArgumentException when the denominator is not positive, or the numerator and
  ///   the denominator have a common divisor above 1
  public Rational {
    if (denominator <= 0) {
      throw new IllegalArgumentException("the denominator " + denominator + " is not positive");
    }
    if (divisor(numerator, denominator) != 1) {
      throw new IllegalArgumentException(
          numerator + "/" + denominator + " is not reduced: zero is 0/1");
    }
  }

  /// The largest `long` that is not above the value.
  ///
  /// @return the value rounded toward negative infinity
  public long floor() {
    return Math.floorDiv(numerator, denominator);
  }

  /// The smallest `long` that is not below the value.
  ///
  /// @return the value rounded toward positive infinity
  public long ceil() {
    long below = floor();
    return Math.floorMod(numerator, denominator) == 0 ? below : below + 1;
  }

  /// The largest `long` that is not above the value plus one half, so a half goes toward positive
  /// infinity for a negative value as for a positive one. It never overflows.
  ///
  /// @return the value rounded to the nearest whole number
  public long round() {
    long below = floor();
    long rest = Math.floorMod(numerator, denominator);
    // `2 * rest >= denominator` without the doubling, which can pass the range of a `long`.
    return rest >= denominator - rest ? below + 1 : below;
  }

  /// The greatest common divisor of the absolute values, by Euclid's algorithm on remainders, which
  /// keep the sign of the dividend and stay inside the range even for the smallest `long`. The
  /// divisor divides the positive denominator, so its absolute value fits.
  private static long divisor(long numerator, long denominator) {
    long larger = numerator;
    long smaller = denominator;
    while (smaller != 0) {
      long rest = larger % smaller;
      larger = smaller;
      smaller = rest;
    }
    return Math.abs(larger);
  }
}

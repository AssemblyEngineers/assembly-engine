package org.assemblyengine.engine.language.syntax;

import java.math.BigInteger;
import java.util.Optional;

/// What the language says of the spelling of an integer, a decimal or a fraction: its value in
/// lowest terms, whether it fits 64 bits, whether a part of it is too long to be worked out, and
/// the canonical spelling of it. Each function reads the spelling alone, so the same text gives the
/// same answer under any locale.
///
/// The value is worked out only for a spelling no part of which has more than [#MAX_DIGITS] digits,
/// so the work any file asks of the reader is bounded by the size of its largest part.
public final class Numbers {
  /// The most digits a part of a decimal or a fraction may have: the whole part and the digits
  /// after the point of a decimal, the numerator and the denominator of a fraction. The minus sign
  /// is no digit.
  static final int MAX_DIGITS = 256;

  private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);
  private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

  private Numbers() {}

  /// A value in lowest terms, with a denominator above zero.
  ///
  /// @param numerator the numerator, which carries the sign
  /// @param denominator the denominator
  public record Reduced(BigInteger numerator, BigInteger denominator) {
    /// Whether the numerator and the denominator are both 64-bit signed integers.
    public boolean fits() {
      return numerator.compareTo(LONG_MIN) >= 0
          && numerator.compareTo(LONG_MAX) <= 0
          && denominator.compareTo(LONG_MAX) <= 0;
    }
  }

  /// Whether a decimal or a fraction has a part of more than [#MAX_DIGITS] digits. An integer has
  /// no such limit.
  static boolean tooLong(String spelling) {
    int cut = Math.max(spelling.indexOf('.'), spelling.indexOf('/'));
    if (cut < 0) {
      return false;
    }

    return digits(spelling.substring(0, cut)) > MAX_DIGITS
        || digits(spelling.substring(cut + 1)) > MAX_DIGITS;
  }

  /// The value of a spelling in lowest terms, or none for a fraction with a zero denominator and
  /// for a decimal or a fraction with a part of more than [#MAX_DIGITS] digits.
  public static Optional<Reduced> reduced(String spelling) {
    if (tooLong(spelling)) {
      return Optional.empty();
    }

    int slash = spelling.indexOf('/');
    if (slash >= 0) {
      return lowest(
          new BigInteger(spelling.substring(0, slash)),
          new BigInteger(spelling.substring(slash + 1)));
    }

    int point = spelling.indexOf('.');
    if (point >= 0) {
      return lowest(
          new BigInteger(spelling.substring(0, point) + spelling.substring(point + 1)),
          BigInteger.TEN.pow(spelling.length() - point - 1));
    }
    return lowest(new BigInteger(spelling), BigInteger.ONE);
  }

  /// The value of a numerator over a denominator in lowest terms, or none for a zero denominator.
  private static Optional<Reduced> lowest(BigInteger numerator, BigInteger denominator) {
    if (denominator.signum() == 0) {
      return Optional.empty();
    }

    BigInteger divisor = numerator.gcd(denominator);
    return Optional.of(new Reduced(numerator.divide(divisor), denominator.divide(divisor)));
  }

  /// The canonical spelling of an integer, a decimal or a fraction, which keeps its form. A decimal
  /// loses the zeros that end it but its first digit after the point, and a fraction is reduced
  /// with its sign on the numerator. A number with a part over the limit, and a fraction with a
  /// zero denominator, is written as it was.
  public static String canonical(String spelling) {
    int point = spelling.indexOf('.');
    if (point >= 0 && !tooLong(spelling)) {
      int end = spelling.length();
      while (end > point + 2 && spelling.charAt(end - 1) == '0') {
        end--;
      }
      return spelling.substring(0, end);
    }

    if (spelling.indexOf('/') >= 0) {
      return reduced(spelling)
          .map(value -> value.numerator() + "/" + value.denominator())
          .orElse(spelling);
    }
    return spelling;
  }

  private static int digits(String part) {
    return part.startsWith("-") ? part.length() - 1 : part.length();
  }
}

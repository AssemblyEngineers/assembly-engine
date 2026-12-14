package org.assemblyengine.engine.render.asset;

import java.math.BigDecimal;
import java.util.List;
import java.util.OptionalInt;

/// Compares model numbers and converts them after bounding their coefficients. A scene tile uses an
/// exact value from -1,000,000 to 1,000,000, and at most 32 places after the point once its
/// exponent is applied, which are the digits written after the point, trailing zeros among them,
/// less the exponent. Both are read from the number's text and no digit is turned into a number, so
/// a run of digits or an exponent of any length costs no more than reading it, and `1e999999999`
/// and `1e-999999999` are out of range at once.
final class ModelNumbers {
  private static final long MOST_PLACES = 32;
  // The place of the first digit of 1,000,000, the bound on the value.
  private static final long BOUND_PLACE = 6;
  // An exponent of more digits than this is taken as this many nines: no place count or leading
  // place of a number with it can then be in range, and the sums below cannot overflow a `long`.
  private static final int EXPONENT_DIGITS = 18;
  private static final long FAR = 999_999_999_999_999_999L;
  private static final int INT_DIGITS = 10;
  private static final int RADIX = 10;
  private static final int ZERO_SIGN = 0;
  private static final long ZERO_SCALE = 0;

  private ModelNumbers() {}

  /// Whether the value is an array of numbers each in range, as a `from`, `to`, `origin` or `uv` of
  /// a readable model is.
  static boolean inRange(AssetJson numbers) {
    return numbers instanceof AssetJson.Arr(List<AssetJson> items)
        && items.stream()
            .allMatch(item -> item instanceof AssetJson.Num(String text) && inRange(text));
  }

  /// A coefficient without insignificant zeros, and its signed decimal scale. The exponent is
  /// saturated far beyond any string length, so scans and comparisons need only bounded arithmetic.
  record Parts(int sign, String digits, long scale) {}

  /// Splits a validated JSON number without converting an arbitrary-length coefficient to an
  /// integer.
  static Parts parts(String text) {
    int marker = Math.max(text.indexOf('e'), text.indexOf('E'));
    int end = marker < 0 ? text.length() : marker;
    long power = marker < 0 ? 0 : exponent(text.substring(marker + 1));
    int start = text.startsWith("-") ? 1 : 0;
    int point = text.indexOf('.');
    long scale = (point < 0 ? 0 : end - point - 1L) - power;

    var digits = new StringBuilder(end - start);
    for (int i = start; i < end; i++) {
      char digit = text.charAt(i);
      if (digit != '.') {
        digits.append(digit);
      }
    }

    int first = 0;
    while (first < digits.length() && digits.charAt(first) == '0') {
      first++;
    }
    if (first == digits.length()) {
      return new Parts(ZERO_SIGN, "0", ZERO_SCALE);
    }

    int last = digits.length();
    while (digits.charAt(last - 1) == '0') {
      last--;
      scale--;
    }
    return new Parts(text.startsWith("-") ? -1 : 1, digits.substring(first, last), scale);
  }

  /// A whole number that an int holds, after the scale and coefficient length bound conversion.
  static OptionalInt integer(String text) {
    Parts number = parts(text);
    if (number.sign() == 0) {
      return OptionalInt.of(0);
    }
    long length = number.digits().length() - number.scale();
    if (number.scale() > 0 || length > INT_DIGITS) {
      return OptionalInt.empty();
    }

    long value = Long.parseLong(number.digits());
    for (long scale = number.scale(); scale < 0; scale++) {
      value *= RADIX;
    }
    value *= number.sign();
    return value < Integer.MIN_VALUE || value > Integer.MAX_VALUE
        ? OptionalInt.empty()
        : OptionalInt.of((int) value);
  }

  /// Compares validated decimal texts by sign, leading place and then digits, all exactly.
  static int compare(String left, String right) {
    Parts a = parts(left);
    Parts b = parts(right);
    int signs = Integer.compare(a.sign(), b.sign());
    if (signs != 0 || a.sign() == 0) {
      return signs;
    }

    long leftPlace = a.digits().length() - a.scale();
    long rightPlace = b.digits().length() - b.scale();
    int places = Long.compare(leftPlace, rightPlace);
    if (places != 0) {
      return a.sign() * places;
    }
    int length = Math.max(a.digits().length(), b.digits().length());
    for (int i = 0; i < length; i++) {
      char x = i < a.digits().length() ? a.digits().charAt(i) : '0';
      char y = i < b.digits().length() ? b.digits().charAt(i) : '0';
      if (x != y) {
        return a.sign() * Character.compare(x, y);
      }
    }
    return 0;
  }

  /// Materializes exact scene arithmetic only after its textual range check. Insignificant zeros
  /// are removed first, keeping accepted coefficients and scales small even for long input text.
  static BigDecimal decimal(String text) {
    if (!inRange(text)) {
      throw new IllegalStateException("scene number is outside its arithmetic range");
    }
    Parts number = parts(text);
    return number.sign() == 0
        ? BigDecimal.ZERO
        : new BigDecimal((number.sign() < 0 ? "-" : "") + number.digits())
            .scaleByPowerOfTen(Math.toIntExact(-number.scale()));
  }

  /// Whether a number written as RFC 8259 writes one is in range.
  static boolean inRange(String lexeme) {
    int marker = Math.max(lexeme.indexOf('e'), lexeme.indexOf('E'));
    String mantissa = marker < 0 ? lexeme : lexeme.substring(0, marker);
    long exponent = marker < 0 ? 0 : exponent(lexeme.substring(marker + 1));
    int start = mantissa.startsWith("-") ? 1 : 0;
    int point = mantissa.indexOf('.');
    int wholeEnd = point < 0 ? mantissa.length() : point;

    long places = (point < 0 ? 0 : mantissa.length() - point - 1) - exponent;
    if (places > MOST_PLACES) {
      return false;
    }

    // The first digit that is not zero, past the leading zeros of `0.000...`, places the number.
    int first = firstSignificant(mantissa, start);
    if (first < 0) {
      return true;
    }
    int digitsBefore = first < wholeEnd ? first - start : first - start - 1;
    long lead = (wholeEnd - start - 1L - digitsBefore) + exponent;
    return lead < BOUND_PLACE || (lead == BOUND_PLACE && isExactlyOne(mantissa, first));
  }

  /// The exponent written after `e`, with a sign or none, held to [#FAR] in size.
  private static long exponent(String text) {
    boolean negative = text.startsWith("-");
    int at = negative || text.startsWith("+") ? 1 : 0;
    while (at < text.length() - 1 && text.charAt(at) == '0') {
      at++;
    }

    String digits = text.substring(at);
    long size = digits.length() > EXPONENT_DIGITS ? FAR : Long.parseLong(digits);
    return negative ? -size : size;
  }

  /// The index of the first digit of the mantissa that is not zero, or -1 when every digit is.
  private static int firstSignificant(String mantissa, int start) {
    for (int i = start; i < mantissa.length(); i++) {
      char c = mantissa.charAt(i);
      if (c >= '1' && c <= '9') {
        return i;
      }
    }
    return -1;
  }

  /// Whether the digits from the first that is not zero are a 1 and then only zeros, which makes a
  /// number led at the place of millions exactly 1,000,000.
  private static boolean isExactlyOne(String mantissa, int first) {
    if (mantissa.charAt(first) != '1') {
      return false;
    }

    for (int i = first + 1; i < mantissa.length(); i++) {
      char c = mantissa.charAt(i);
      if (c != '0' && c != '.') {
        return false;
      }
    }
    return true;
  }
}

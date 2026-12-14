package org.assemblyengine.build.fixtures;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;

/// The value of a number token, the syntax findings a number can get and the canonical form of a
/// file, all worked out here from the tokens and with integers of any size up to the limit of
/// digits. A part past that limit is never turned into an integer: the number is refused and
/// written as it was. The canonical form is written from the tokens alone, as the contract has it,
/// and not by the language reader the engine's grammar feeds.
final class NumberSyntax {
  static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);
  static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);

  private NumberSyntax() {}

  /// A number's value in lowest terms, with a positive denominator.
  record Value(BigInteger numerator, BigInteger denominator) {
    /// Whether both parts fit a `long`, which for a positive denominator is the bound.
    boolean fits() {
      return numerator.compareTo(LONG_MIN) >= 0
          && numerator.compareTo(LONG_MAX) <= 0
          && denominator.compareTo(LONG_MAX) <= 0;
    }

    /// The value as `numerator/denominator`, the way `reads.txt` writes a `Rational`.
    String text() {
      return numerator + "/" + denominator;
    }
  }

  /// The most digits any one part of a decimal or a fraction may have, whatever its value.
  static final int MAX_DIGITS = 256;

  /// A part of a decimal or a fraction and how many digits it has.
  record Part(String name, int digits) {}

  /// The digit parts of the spelling of a decimal or a fraction: the whole part and the digits
  /// after the point, or the numerator and the denominator. The sign is no digit.
  static List<Part> parts(String spelling) {
    String unsigned = spelling.startsWith("-") ? spelling.substring(1) : spelling;
    int slash = unsigned.indexOf('/');
    int point = unsigned.indexOf('.');
    if (slash >= 0) {
      return List.of(
          new Part("numerator", slash), new Part("denominator", unsigned.length() - slash - 1));
    }
    return point >= 0
        ? List.of(new Part("whole", point), new Part("digits", unsigned.length() - point - 1))
        : List.of();
  }

  /// Whether a part of the number has more digits than the limit.
  static boolean tooLong(String spelling) {
    return parts(spelling).stream().anyMatch(part -> part.digits() > MAX_DIGITS);
  }

  /// A finding of the syntax stage: its place, code and cause.
  record Located(int line, int column, String code, String cause) {
    String text(String path) {
      return code + " " + cause + " " + path + " " + line + ":" + column;
    }
  }

  /// Whether the spelling of a fraction has the denominator 0, which the grammar spells as that one
  /// digit.
  static boolean zeroDenominator(String spelling) {
    int slash = spelling.indexOf('/');
    return slash >= 0 && spelling.substring(slash + 1).equals("0");
  }

  private static final Pattern INTEGER = Pattern.compile("0|-?[1-9][0-9]*");
  private static final Pattern DECIMAL =
      Pattern.compile("(?:0|-?[1-9][0-9]*)\\.[0-9]+|-0\\.[0-9]*[1-9][0-9]*");
  private static final Pattern FRACTION = Pattern.compile("(?:0|-?[1-9][0-9]*)/(?:0|[1-9][0-9]*)");

  /// Whether the spelling of a token of the given kind, `Integer`, `Decimal` or `Fraction`, is a
  /// number as the contract spells it, whatever grammar read it.
  static boolean spelledAsNumber(String kind, String spelling) {
    Pattern pattern =
        switch (kind) {
          case "Decimal" -> DECIMAL;
          case "Fraction" -> FRACTION;
          default -> INTEGER;
        };
    return pattern.matcher(spelling).matches();
  }

  /// The value of the spelling of an `Integer`, a `Decimal` or a `Fraction` token; empty for a
  /// fraction whose denominator is zero, which has none, and for a number with a part past the
  /// limit of digits, which is not read.
  static Optional<Value> value(String spelling) {
    if (tooLong(spelling) || zeroDenominator(spelling)) {
      return Optional.empty();
    }

    int slash = spelling.indexOf('/');
    int point = spelling.indexOf('.');
    if (slash >= 0) {
      return Optional.of(
          reduced(
              new BigInteger(spelling.substring(0, slash)),
              new BigInteger(spelling.substring(slash + 1))));
    }
    if (point >= 0) {
      boolean negative = spelling.startsWith("-");
      String whole = spelling.substring(negative ? 1 : 0, point);
      String digits = spelling.substring(point + 1);
      BigInteger scaled = new BigInteger(whole + digits);
      return Optional.of(
          reduced(negative ? scaled.negate() : scaled, BigInteger.TEN.pow(digits.length())));
    }
    return Optional.of(new Value(new BigInteger(spelling), BigInteger.ONE));
  }

  private static Value reduced(BigInteger numerator, BigInteger denominator) {
    BigInteger divisor = numerator.gcd(denominator);
    return new Value(numerator.divide(divisor), denominator.divide(divisor));
  }

  /// The findings of a file that matches the grammar, in the order of line, column and code: the
  /// integers out of range that the language reader found, and the decimals and fractions that have
  /// a part of too many digits, whose reduced value does not fit or whose denominator is zero.
  static List<Located> findings(Language.Source source, List<Language.Syntax> integers) {
    var found = new ArrayList<Located>();
    for (Language.Syntax integer : integers) {
      found.add(new Located(integer.line(), integer.column(), "AE1001", integer.cause()));
    }

    Ebnf.Symbol tree = source.tree().orElseThrow();
    for (Ebnf.Symbol number : numbers(tree)) {
      String spelling = Language.spelling(source.text(), number);
      if (zeroDenominator(spelling)) {
        int[] place = Language.place(source.text(), number.start() + spelling.indexOf('/') + 1);
        found.add(new Located(place[0], place[1], "AE1004", "zero_denominator"));
      } else if (tooLong(spelling) || !value(spelling).orElseThrow().fits()) {
        int[] place = Language.place(source.text(), number.start());
        found.add(new Located(place[0], place[1], "AE1004", "number_out_of_range"));
      }
    }

    found.sort(
        Comparator.comparingInt(Located::line)
            .thenComparingInt(Located::column)
            .thenComparing(Located::code)
            .thenComparing(Located::cause));
    return List.copyOf(found);
  }

  /// The decimals and fractions of a tree, in the order of the text.
  static List<Ebnf.Symbol> numbers(Ebnf.Symbol tree) {
    var all = new ArrayList<>(Language.all(tree, "Decimal"));
    all.addAll(Language.all(tree, "Fraction"));
    all.sort(Comparator.comparingInt(Ebnf.Symbol::start));
    return List.copyOf(all);
  }

  /// The canonical spelling of a number token of the given kind, `Integer`, `Decimal` or
  /// `Fraction`: a decimal without the zeros that end it but its first digit after the point, a
  /// fraction in lowest terms unless its denominator is zero, and an integer as it is. A number
  /// with a part past the limit of digits is as it was written.
  static String canonicalNumber(String kind, String spelling) {
    if (tooLong(spelling)) {
      return spelling;
    }
    if (kind.equals("Decimal")) {
      int point = spelling.indexOf('.');
      String digits = spelling.substring(point + 1);
      int end = digits.length();
      while (end > 1 && digits.charAt(end - 1) == '0') {
        end--;
      }
      return spelling.substring(0, point + 1) + digits.substring(0, end);
    }
    if (kind.equals("Fraction")) {
      if (zeroDenominator(spelling)) {
        return spelling;
      }
      int slash = spelling.indexOf('/');
      Value reduced =
          reduced(
              new BigInteger(spelling.substring(0, slash)),
              new BigInteger(spelling.substring(slash + 1)));
      return reduced.numerator() + "/" + reduced.denominator();
    }
    return spelling;
  }

  /// The canonical form of a file that matches the grammar.
  static String canonical(Language.Source source) {
    return TunedCanonical.canonical(source).text();
  }

  /// The blocks of a file, in order.
  static List<Ebnf.Symbol> blocks(Ebnf.Symbol file) {
    return file.all("block");
  }

  /// The members of a record, in order.
  static List<Ebnf.Symbol> members(Ebnf.Symbol record) {
    return record.all("member");
  }

  /// The value of a member: an `Integer`, a `Decimal`, a `Fraction`, a `String`, a `list` or a
  /// `record`.
  static Ebnf.Symbol value(Ebnf.Symbol member) {
    return (Ebnf.Symbol) member.first("value").children().getFirst();
  }
}

package org.assemblyengine.build.fixtures;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;

/// The syntax findings of a kit file: those the language reading gives, and the numbers of
/// `AE1004`, which it leaves out.
final class KitSyntax {
  private static final BigInteger MIN = BigInteger.valueOf(Long.MIN_VALUE);
  private static final BigInteger MAX = BigInteger.valueOf(Long.MAX_VALUE);
  private static final int LONGEST_PART = 256;

  /// A finding's line and column, and its line of `findings.txt`.
  private record Fault(int line, int column, String entry) {}

  private final Language.Source source;
  private final List<Fault> faults = new ArrayList<>();

  private KitSyntax(Language.Source source) {
    this.source = source;
  }

  /// The lines a kit's `findings.txt` holds for its syntax, empty for a kit with no such finding.
  static List<String> findings(Language.Reading reading) {
    var syntax = new KitSyntax(reading.source());
    reading
        .findings()
        .forEach(finding ->
            syntax.faults.add(new Fault(finding.line(), finding.column(), finding.entry())));
    reading.source().tree().ifPresent(syntax::numbers);
    return syntax.faults.stream()
        .sorted(Comparator.comparingInt(Fault::line).thenComparingInt(Fault::column))
        .map(Fault::entry)
        .toList();
  }

  private void numbers(Ebnf.Symbol symbol) {
    switch (symbol.name()) {
      case "Decimal" -> decimal(symbol);
      case "Fraction" -> fraction(symbol);
      default ->
          symbol.children().stream()
              .filter(Ebnf.Symbol.class::isInstance)
              .map(Ebnf.Symbol.class::cast)
              .forEach(this::numbers);
    }
  }

  private void decimal(Ebnf.Symbol symbol) {
    String[] parts = Language.spelling(source.text(), symbol).split("\\.", -1);
    var numerator = new BigInteger(parts[0] + parts[1]);
    BigInteger denominator = BigInteger.TEN.pow(parts[1].length());
    range(symbol, parts, numerator, denominator);
  }

  private void fraction(Ebnf.Symbol symbol) {
    String[] parts = Language.spelling(source.text(), symbol).split("/", -1);
    var denominator = new BigInteger(parts[1]);
    if (denominator.signum() == 0) {
      fault(symbol.start() + parts[0].length() + 1, "zero_denominator");
      return;
    }
    range(symbol, parts, new BigInteger(parts[0]), denominator);
  }

  private void range(
      Ebnf.Symbol symbol, String[] parts, BigInteger numerator, BigInteger denominator) {
    boolean overlong =
        List.of(parts).stream()
            .anyMatch(part -> part.replaceFirst("^-", "").length() > LONGEST_PART);
    BigInteger shared = numerator.gcd(denominator);
    BigInteger top = numerator.divide(shared);
    boolean fits =
        top.compareTo(MIN) >= 0
            && top.compareTo(MAX) <= 0
            && denominator.divide(shared).compareTo(MAX) <= 0;
    if (overlong || !fits) {
      fault(symbol.start(), "number_out_of_range");
    }
  }

  private void fault(int at, String cause) {
    int[] place = Language.place(source.text(), at);
    faults.add(
        new Fault(
            place[0],
            place[1],
            "AE1004 %s %s %d:%d".formatted(cause, source.path(), place[0], place[1])));
  }
}

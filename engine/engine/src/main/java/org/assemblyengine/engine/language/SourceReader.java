package org.assemblyengine.engine.language;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.DecimalValue;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.FileItem;
import org.assemblyengine.engine.language.syntax.Syntax.FractionValue;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Parameters;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.assemblyengine.engine.language.syntax.Utf8;

/// The syntax stage for one file, the first step of reading a site: UTF-8, then the grammar with
/// the nesting limit, then the range of every integer, decimal and fraction. The stages run in that
/// order and stop at the first that fails, so a file gets one finding for bad encoding, bad grammar
/// or nesting that is too deep, and a finding for each number out of range only when the file
/// otherwise parses.
public final class SourceReader {
  // A signed 64-bit integer has at most 63 bits besides its sign, and BigInteger's bit length
  // counts those.
  private static final int MAGNITUDE_BITS = 63;

  private SourceReader() {}

  /// Reads one file's bytes through every check of the stage. A file gets no range finding unless
  /// it matches the grammar.
  public static Outcome<Parsed> read(String path, byte[] bytes) {
    return ranged(match(path, bytes));
  }

  /// Designs can contain qualified element names, unlike headers and kits.
  public static Outcome<Parsed> readDesign(String path, byte[] bytes) {
    return ranged(match(path, bytes, Parser::parseDesign));
  }

  /// Check an editor candidate in place, including numbers in its body and template arguments.
  public static boolean readableDesignBlock(SourceText source, int start, int end) {
    var result = Parser.parseDesignInterval(source, start, end);
    return result instanceof Parser.Result.Matched matched
        && outOfRange(source, matched.tree().items()).isEmpty();
  }

  /// Only parsed files can have range findings.
  private static Outcome<Parsed> ranged(Outcome<Parsed> input) {
    return switch (input) {
      case Outcome.Refused<Parsed> refused -> refused;
      case Outcome.Done<Parsed>(var parsed) -> ranged(parsed);
    };
  }

  /// Reads one file's bytes as far as the grammar, with no check of the range of a number. The
  /// place of invalid UTF-8 is the first byte of the bad sequence, which is the end of the text
  /// decoded before it.
  static Outcome<Parsed> match(String path, byte[] bytes) {
    return match(path, bytes, Parser::parse);
  }

  /// Only assembly designs defer deciding whether a dotted word is legal.
  private static Outcome<Parsed> match(
      String path, byte[] bytes, Function<SourceText, Parser.Result> grammar) {
    return switch (Utf8.decode(path, bytes)) {
      case Utf8.Decoded.Invalid invalid ->
          unreadable(invalid.source(), Cause.INVALID_ENCODING, invalid.source().length(), "");
      case Utf8.Decoded.Valid valid -> parse(valid.source(), grammar.apply(valid.source()));
    };
  }

  /// Parses a file that is UTF-8.
  static Outcome<Parsed> parse(SourceText source, Parser.Result result) {
    return switch (result) {
      case Parser.Result.Failed failed -> {
        boolean atEnd = failed.offset() == source.length();
        Cause cause = atEnd ? Cause.UNEXPECTED_END : Cause.UNEXPECTED_CHARACTER;
        yield unreadable(source, cause, failed.offset(), failed.expectation());
      }
      case Parser.Result.TooDeep deep ->
          unreadable(source, Cause.NESTED_TOO_DEEP, deep.offset(), Parser.NESTING_EXPECTATION);
      case Parser.Result.Matched matched -> new Outcome.Done<>(new Parsed(source, matched.tree()));
    };
  }

  /// Refuses a parsed file with a number out of range.
  static Outcome<Parsed> ranged(Parsed parsed) {
    List<Finding> findings = outOfRange(parsed.source(), parsed.tree().items());

    return findings.isEmpty() ? new Outcome.Done<>(parsed) : new Outcome.Refused<>(findings);
  }

  static Outcome<Parsed> unreadable(
      SourceText source, Cause cause, int offset, String expectation) {
    var finding = new Finding.Plain(Code.SYNTAX, cause, Positions.at(source, offset), expectation);
    return new Outcome.Refused<>(List.of(finding));
  }

  /// A finding for each integer outside the signed 64-bit range, in the order of the text.
  private static List<Finding> outOfRange(SourceText source, List<FileItem> items) {
    var findings = new ArrayList<Finding>();
    for (FileItem item : items) {
      if (item instanceof Block block) {
        integers(source, block, findings);
      }
    }

    return List.copyOf(findings);
  }

  /// Check defaults, arguments and the body in written order.
  private static void integers(SourceText source, Block block, List<Finding> findings) {
    block
        .declaration()
        .flatMap(declaration -> declaration.parameters())
        .ifPresent(parameters -> integers(source, parameters, findings));
    block
        .call()
        .flatMap(call -> call.parameters())
        .ifPresent(parameters -> integers(source, parameters, findings));
    integers(source, block.body().entries(), findings);
  }

  private static void integers(SourceText source, Parameters parameters, List<Finding> findings) {
    for (var parameter : parameters.items()) {
      parameter.value().ifPresent(value -> integers(source, value, findings));
    }
  }

  /// Adds a finding for each integer out of range in a record and its nested blocks.
  private static void integers(SourceText source, List<Entry> entries, List<Finding> findings) {
    for (Entry entry : entries) {
      if (entry instanceof Member member) {
        integers(source, member.value(), findings);
      } else if (entry instanceof Block block) {
        integers(source, block, findings);
      } else if (entry instanceof Each row) {
        row.parameters().ifPresent(parameters -> integers(source, parameters, findings));
        integers(source, row.body().entries(), findings);
      }
    }
  }

  /// Adds a finding for each integer in a value that is outside the signed 64-bit range.
  private static void integers(SourceText source, Value value, List<Finding> findings) {
    switch (value) {
      case IntegerValue integer -> {
        if (new BigInteger(integer.text()).bitLength() > MAGNITUDE_BITS) {
          Place place = Positions.at(source, integer.offset());
          findings.add(new Finding.Plain(Code.SYNTAX, Cause.INTEGER_OUT_OF_RANGE, place));
        }
      }
      case DecimalValue decimal -> bounded(source, decimal.offset(), decimal.text(), findings);
      case FractionValue fraction -> {
        if (fraction.text().endsWith("/0")) {
          Place place = Positions.at(source, fraction.denominatorOffset());
          findings.add(new Finding.Plain(Code.NUMBER_SYNTAX, Cause.ZERO_DENOMINATOR, place));
        } else {
          bounded(source, fraction.offset(), fraction.text(), findings);
        }
      }
      case ListValue list -> list.items().forEach(item -> integers(source, item, findings));
      case RecordValue record -> integers(source, record.entries(), findings);
      case StringValue _, WordValue _, Placeholder _ -> {}
    }
  }

  /// Adds a finding for a decimal or a fraction whose reduced value does not fit 64 bits or that
  /// has a part too long to be reduced. A zero denominator is the caller's.
  private static void bounded(
      SourceText source, int offset, String spelling, List<Finding> findings) {
    boolean fits = Numbers.reduced(spelling).filter(Numbers.Reduced::fits).isPresent();
    if (!fits) {
      Place place = Positions.at(source, offset);
      findings.add(new Finding.Plain(Code.NUMBER_SYNTAX, Cause.NUMBER_OUT_OF_RANGE, place));
    }
  }
}

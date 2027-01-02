package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.BiPredicate;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DataFingerprints;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceRange;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.Recovery;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.FileTree;
import org.assemblyengine.engine.language.syntax.Utf8;

/// Reads designs for diagnostics only. A partial tree is evidence for independent checks, never an
/// input to planning. A refusal without a readable source supplies no declarations.
final class DesignRecovery {
  private DesignRecovery() {}

  /// The independently readable declarations, reserved identities and findings for one file.
  record Report(
      Optional<Parsed> parsed,
      List<Recovery.Unread> unavailable,
      List<Finding> findings,
      List<Recovery.Slip> slips) {}

  /// Try the strict grammar first. Encoding and depth failures stop recovery for this file.
  static Report read(String path, byte[] bytes, BiPredicate<String, String> legalChild) {
    var decoded = Utf8.decode(path, bytes);
    if (decoded instanceof Utf8.Decoded.Invalid invalid) {
      var source = invalid.source();
      return stopped(SourceReader.unreadable(source, Cause.INVALID_ENCODING, source.length(), ""));
    }
    var source = ((Utf8.Decoded.Valid) decoded).source();
    var result = Parser.parseDesign(source);
    if (result instanceof Parser.Result.TooDeep) {
      return stopped(SourceReader.parse(source, result));
    }
    if (result instanceof Parser.Result.Matched matched) {
      var parsed = new Parsed(source, matched.tree());
      if (SourceReader.ranged(parsed) instanceof Outcome.Done<Parsed>) {
        return new Report(Optional.of(parsed), List.of(), List.of(), List.of());
      }
      return checked(source, parsed.blocks(), List.of(), List.of(), "");
    }
    var recovered = Recovery.read(source, legalChild);
    if (recovered.tooDeep().isPresent()) {
      return stopped(SourceReader.parse(source, recovered.tooDeep().get()));
    }
    return checked(
        source,
        recovered.blocks(),
        recovered.unavailable(),
        recovered.slips(),
        DataFingerprints.of(bytes).digits());
  }

  private static Report stopped(Outcome<Parsed> result) {
    var refused = (Outcome.Refused<Parsed>) result;
    return new Report(Optional.empty(), List.of(), refused.findings(), List.of());
  }

  /// A number refusal makes only its own declaration unavailable. Use the strict range checks on
  /// the original nodes, including defaults, arguments and nested entries.
  private static Report checked(
      SourceText source,
      List<Block> blocks,
      List<Recovery.Unread> unread,
      List<Recovery.Slip> slips,
      String digest) {
    var complete = new ArrayList<Block>();
    var unavailable = new ArrayList<>(unread);
    var findings = new ArrayList<Finding>();
    for (var slip : slips) findings.add(finding(source, slip, digest));
    for (var block : blocks) {
      var parsed = new Parsed(source, new FileTree(List.of(block)));
      if (SourceReader.ranged(parsed) instanceof Outcome.Refused<Parsed> refused) {
        findings.addAll(refused.findings());
        unavailable.add(Recovery.Unread.of(block));
      } else {
        complete.add(block);
      }
    }
    findings.sort(Comparator.comparingInt(finding -> offset(source, finding)));
    unavailable.sort(Comparator.comparingInt(block -> block.identity().type().offset()));
    var parsed = new Parsed(source, new FileTree(List.copyOf(complete)));
    return new Report(Optional.of(parsed), List.copyOf(unavailable), List.copyOf(findings), slips);
  }

  private static int offset(SourceText source, Finding finding) {
    var at = (Place.Position) finding.place();
    return source.offset(at.line(), at.column());
  }

  /// Keep the grammar's expectation and mark the cause when recovery established its location.
  private static Finding finding(SourceText source, Recovery.Slip slip, String digest) {
    var failure = slip.failure();
    var cause =
        failure.offset() == source.length() || slip.missingBrace().isPresent()
            ? Cause.UNEXPECTED_END
            : Cause.UNEXPECTED_CHARACTER;
    var marks = new ArrayList<Origin>();
    int offset = failure.offset();
    if (slip.missingValue().isPresent()) {
      var name = slip.missingValue().get();
      offset = name.offset();
      var label = "`" + name.text() + "` needs a value.";
      marks.add(mark(source, offset, offset + name.text().length(), label));
    } else if (slip.missingBrace().isPresent()) {
      var brace = slip.missingBrace().get();
      offset = brace.opening();
      marks.add(mark(source, offset, offset + 1, "This block needs a closing brace."));
      int next = brace.next();
      if (next == source.length()) {
        marks.add(mark(source, next, next, "End of file"));
      } else {
        marks.add(mark(source, next, brace.nextEnd(), "Next block"));
      }
    }
    return new Finding.Plain(
            Code.SYNTAX, cause, Positions.at(source, offset), failure.expectation(), "", marks)
        .withSyntaxBlock(new Finding.SyntaxBlock(digest, slip.start(), slip.end(), slip.proven()));
  }

  private static Origin mark(SourceText source, int start, int end, String label) {
    return new Origin(
        label, new SourceRange(Positions.at(source, start), Positions.at(source, end)));
  }
}

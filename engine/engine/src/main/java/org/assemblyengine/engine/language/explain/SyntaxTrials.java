package org.assemblyengine.engine.language.explain;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.engine.core.DataFingerprints;
import org.assemblyengine.engine.core.Finding.SyntaxBlock;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.Binder.Trial;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.SourceReader;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.syntax.Recovery;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.jspecify.annotations.Nullable;

/// One budget and one set of proven boundaries per captured file. Repeating an explanation reuses
/// its answer, including a refusal, so rendering it twice cannot exhaust the budget.
final class SyntaxTrials {
  private static final int BLOCK_BYTES = 64 * 1024;
  private static final int FILE_BYTES = 1024 * 1024;
  private static final int CANDIDATES = 16;

  private final Map<String, FileTrials> files = new LinkedHashMap<>();

  FileTrials file(Document document) {
    return files.computeIfAbsent(document.source().path(), _ -> new FileTrials(document));
  }

  /// Each candidate changes just one punctuation mark. Whitespace may accompany an insertion but
  /// never replaces layout or comments already present in the source.
  record Change(int start, int end, String text, String title, String effect, boolean preferred) {
    Explanation.Fix fix(String path) {
      var edit = new Explanation.Edit(Explainer.range(path, start, end), text);
      String confidence = text.equals("=") ? "certain" : "likely";
      return new Explanation.Fix(title, effect, List.of(edit), preferred, Optional.of(confidence));
    }
  }

  /// The grammar used for the original read also governs each proposed edit.
  enum Grammar {
    DESIGN,
    LEGACY
  }

  /// Cache a refusal as well as a successful trial.
  private record Answer(Optional<Explanation.Fix> fix) {}

  /// Only an established boundary permits an edit. An uncertain interval can still guide advice.
  record Interval(int start, int end, boolean proven) {}

  /// Trial state shared by all explanations of one captured file.
  static final class FileTrials {
    private final Document document;
    private @Nullable String digest;
    private @Nullable List<Recovery.Slip> standalone;
    private final Map<Integer, Answer> answers = new LinkedHashMap<>();
    private final Map<Integer, OptionalInt> braces = new LinkedHashMap<>();
    private final Budget budget = new Budget();

    private FileTrials(Document document) {
      this.document = document;
    }

    /// The diagnostic pass had access to the enclosing kind's children. Reuse its interval only for
    /// the same capture, even if another revision has a failure at the same point.
    Optional<Interval> failure(int offset, SyntaxBlock block, Supplier<byte[]> bytes) {
      var captured = digest;
      if (captured == null) {
        captured = DataFingerprints.of(bytes.get()).digits();
        digest = captured;
      }
      if (!block.digest().equals(captured)
          || block.start() < 0
          || block.start() > offset
          || offset > block.end()
          || block.end() > document.source().length()) return Optional.empty();
      return Optional.of(new Interval(block.start(), block.end(), block.proven()));
    }

    /// Direct grammar reads have no registry or recovery evidence. A possible child cannot
    /// establish a sibling boundary in that case.
    Optional<Interval> standalone(int offset) {
      var slips = standalone;
      if (slips == null) {
        slips = Recovery.read(document.source(), (parent, child) -> true).slips();
        standalone = slips;
      }
      return Objects.requireNonNull(slips).stream()
          .filter(slip -> slip.failure().offset() == offset)
          .map(slip ->
              new Interval(
                  slip.start(), slip.end(), slip.proven() && slip.missingValue().isEmpty()))
          .findFirst();
    }

    /// Restrict advice and token comparisons to the original block.
    List<Token> tokens(Interval slip) {
      var all = document.tokens();
      int start = EditorSyntax.firstIndex(all, token -> token.start() >= slip.start());
      int end = EditorSyntax.firstIndex(all, token -> token.start() >= slip.end());
      return all.subList(start, end);
    }

    /// Only the original failure in a proven block can authorize a trial.
    Optional<Explanation.Fix> tryEdits(int offset, List<Change> choices, Grammar grammar) {
      return standalone(offset).flatMap(slip -> tryEdits(slip, choices, grammar));
    }

    /// Cache the result against the proven interval for this capture.
    Optional<Explanation.Fix> tryEdits(Interval slip, List<Change> choices, Grammar grammar) {
      if (!slip.proven()) return Optional.empty();
      return answers
          .computeIfAbsent(slip.start(), _ -> new Answer(tryBlock(slip, choices, grammar)))
          .fix();
    }

    /// A recovered outer record can only close at the last token. Earlier positions must close a
    /// nested record and leave another entry or a written closer to follow it.
    OptionalInt closingBrace(Interval slip, Function<Parsed, Trial> check) {
      if (!slip.proven()) return OptionalInt.empty();
      return braces.computeIfAbsent(slip.start(), _ -> tryBraces(slip, check));
    }

    /// Charge each gap once, ignoring layout and comments between the two significant tokens.
    private OptionalInt tryBraces(Interval slip, Function<Parsed, Trial> check) {
      int bytes = document.source().utf8Length(slip.start(), slip.end(), BLOCK_BYTES);
      if (bytes >= BLOCK_BYTES) return OptionalInt.empty();
      var significant =
          tokens(slip).stream().filter(token -> token.kind() != Tokens.Kind.COMMENT).toList();
      // A dotted word can require localization or be forbidden in a local position. This trial
      // has no assembly scope, so it cannot establish the validity of such a spelling.
      if (significant.stream()
          .anyMatch(token -> token.kind() == Tokens.Kind.NAME && token.spelling().contains("."))) {
        return OptionalInt.empty();
      }
      int depth = 0;
      OptionalInt found = OptionalInt.empty();
      for (int i = 0; i < significant.size(); i++) {
        var token = significant.get(i);
        if (token.spelling().equals("{")) depth++;
        if (token.spelling().equals("}")) depth--;
        if (i + 1 < significant.size()) {
          var next = significant.get(i + 1);
          if (depth < 2 || !(next.kind() == Tokens.Kind.NAME || next.spelling().equals("}"))) {
            continue;
          }
        }
        if (!budget.charge(slip.start(), bytes + 1)) return OptionalInt.empty();
        int at = token.end();
        var change = new Change(at, at, "}", "", "", false);
        var result = read(slip, change, Grammar.DESIGN).map(check).orElse(Trial.INVALID);
        if (result == Trial.INVALID) continue;
        if (result == Trial.UNVERIFIED || found.isPresent()) return OptionalInt.empty();
        found = OptionalInt.of(at);
      }
      return found;
    }

    /// Charge every alternative before reading it. A partial set cannot prove uniqueness.
    private Optional<Explanation.Fix> tryBlock(
        Interval slip, List<Change> choices, Grammar grammar) {
      var source = document.source();
      int original = source.utf8Length(slip.start(), slip.end(), BLOCK_BYTES);
      if (original > BLOCK_BYTES) return Optional.empty();
      var reading = new ArrayList<Explanation.Fix>();
      for (Change choice : choices) {
        if (choice.start() < slip.start() || choice.end() > slip.end()) return Optional.empty();
        int edited =
            original
                - source.utf8Length(choice.start(), choice.end(), BLOCK_BYTES)
                + choice.text().getBytes(UTF_8).length;
        if (!budget.charge(slip.start(), edited)) return Optional.empty();
        var parsed = read(slip, choice, grammar);
        if (parsed.isPresent()
            && parsed.get().blocks().getFirst().end() == parsed.get().source().length()) {
          reading.add(choice.fix(source.path()));
        }
      }
      return reading.size() == 1 ? Optional.of(reading.getFirst()) : Optional.empty();
    }

    /// Require one complete block and all unaffected tokens intact. A recovered missing brace
    /// includes layout before the next header or EOF, which can follow the trial's sole block.
    private Optional<Parsed> read(Interval slip, Change change, Grammar grammar) {
      var source = document.source();
      var edited =
          source.spelling(slip.start(), change.start())
              + change.text()
              + source.spelling(change.end(), slip.end());
      byte[] bytes = edited.getBytes(UTF_8);
      var result =
          grammar == Grammar.LEGACY
              ? SourceReader.read(source.path(), bytes)
              : SourceReader.readDesign(source.path(), bytes);
      if (!(result instanceof Outcome.Done<Parsed> done)) return Optional.empty();
      var parsed = done.value();
      var blocks = parsed.blocks();
      if (blocks.size() != 1
          || !preserves(tokens(slip), Tokens.scan(parsed.source()), slip, change)) {
        return Optional.empty();
      }
      if (change.text().strip().equals("=")
          && !memberAt(
              blocks.getFirst().body(),
              change.start() - slip.start() + change.text().indexOf('='))) {
        return Optional.empty();
      }
      return Optional.of(parsed);
    }
  }

  /// The only punctuation between a parsed member's name and its value is its separator. Descend
  /// through bodies and values, excluding call headers and parameter lists.
  private static boolean memberAt(Value value, int offset) {
    if (value instanceof ListValue list) {
      return list.items().stream().anyMatch(item -> memberAt(item, offset));
    }
    if (!(value instanceof RecordValue record)) return false;
    for (var entry : record.entries()) {
      if (entry instanceof Member member) {
        if (member.name().offset() < offset && offset < member.value().offset()) return true;
        if (memberAt(member.value(), offset)) return true;
      } else if (entry instanceof Block block && memberAt(block.body(), offset)) {
        return true;
      } else if (entry instanceof Each row && memberAt(row.body(), offset)) {
        return true;
      }
    }
    return false;
  }

  /// Compare the exact tokens, including comments, at the offsets implied by the one edit. In
  /// particular a deletion cannot join two names or change the spelling of a number.
  private static boolean preserves(
      List<Token> original, List<Token> edited, Interval slip, Change change) {
    int delta =
        change.text().codePointCount(0, change.text().length()) - (change.end() - change.start());
    int index = 0;
    boolean inserted = change.text().isEmpty();
    for (var token : original) {
      if (token.start() == change.start() && token.end() == change.end()) continue;
      int shift = token.start() < change.start() ? 0 : delta;
      int expected = token.start() - slip.start() + shift;
      if (!inserted && token.start() >= change.end()) {
        if (index >= edited.size() || !replacement(edited.get(index++), slip, change)) return false;
        inserted = true;
      }
      if (index >= edited.size()) return false;
      var found = edited.get(index++);
      if (!sameToken(token, found, expected)) return false;
    }
    if (!inserted) {
      if (index >= edited.size() || !replacement(edited.get(index++), slip, change)) return false;
    }
    return index == edited.size();
  }

  private static boolean sameToken(Token original, Token edited, int expected) {
    return edited.start() == expected
        && edited.kind() == original.kind()
        && edited.spelling().equals(original.spelling());
  }

  /// The replacement must occupy a single token inside the edited interval.
  private static boolean replacement(Token token, Interval slip, Change change) {
    int start = change.start() - slip.start();
    return token.start() >= start
        && token.end() <= start + change.text().length()
        && token.spelling().equals(change.text().strip());
  }

  /// Per-block candidate counts and the remaining input allowance for the file.
  static final class Budget {
    private final Map<Integer, Integer> counts = new LinkedHashMap<>();
    private int remaining = FILE_BYTES;

    /// Debit a trial only if all three limits allow it.
    boolean charge(int start, int bytes) {
      int count = counts.getOrDefault(start, 0);
      if (count >= CANDIDATES || bytes > BLOCK_BYTES || bytes > remaining) return false;
      counts.put(start, count + 1);
      remaining -= bytes;
      return true;
    }
  }
}

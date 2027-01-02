package org.assemblyengine.engine.language.explain;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.SourceReader;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.syntax.Recovery;
import org.assemblyengine.engine.language.syntax.Recovery.Slip;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;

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

  static final class FileTrials {
    private final Document document;
    private final Recovery.Result recovery;
    private final Map<Integer, Optional<Explanation.Fix>> answers = new LinkedHashMap<>();
    private final Budget budget = new Budget();

    private FileTrials(Document document) {
      this.document = document;
      recovery = Recovery.read(document.source(), (parent, child) -> true);
    }

    /// Use the original failure even for advice about a block whose end is uncertain.
    Optional<Slip> failure(int offset) {
      return recovery.slips().stream()
          .filter(slip -> slip.failure().offset() == offset)
          .findFirst();
    }

    List<Token> tokens(Slip slip) {
      var all = document.tokens();
      int start = EditorSyntax.firstIndex(all, token -> token.start() >= slip.start());
      int end = EditorSyntax.firstIndex(all, token -> token.start() >= slip.end());
      return all.subList(start, end);
    }

    Optional<Explanation.Fix> tryEdits(int offset, List<Change> choices, boolean legacy) {
      return Recovery.provenAt(recovery, offset)
          .filter(slip -> slip.failure().offset() == offset && slip.missingValue().isEmpty())
          .flatMap(
              slip -> answers.computeIfAbsent(slip.start(), _ -> tryBlock(slip, choices, legacy)));
    }

    private Optional<Explanation.Fix> tryBlock(Slip slip, List<Change> choices, boolean legacy) {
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
        if (reads(slip, choice, legacy)) reading.add(choice.fix(source.path()));
      }
      return reading.size() == 1 ? Optional.of(reading.getFirst()) : Optional.empty();
    }

    private boolean reads(Slip slip, Change change, boolean legacy) {
      var source = document.source();
      var edited =
          source.spelling(slip.start(), change.start())
              + change.text()
              + source.spelling(change.end(), slip.end());
      byte[] bytes = edited.getBytes(UTF_8);
      var result =
          legacy
              ? SourceReader.read(source.path(), bytes)
              : SourceReader.readDesign(source.path(), bytes);
      if (!(result instanceof Outcome.Done<Parsed> done)) return false;
      var parsed = done.value();
      var blocks = parsed.blocks();
      return blocks.size() == 1
          && blocks.getFirst().end() == parsed.source().length()
          && preserves(tokens(slip), Tokens.scan(parsed.source()), slip, change);
    }
  }

  /// Compare the exact tokens, including comments, at the offsets implied by the one edit. In
  /// particular a deletion cannot join two names or change the spelling of a number.
  private static boolean preserves(
      List<Token> original, List<Token> edited, Slip slip, Change change) {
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
      if (found.start() != expected
          || found.kind() != token.kind()
          || !found.spelling().equals(token.spelling())) return false;
    }
    if (!inserted) {
      if (index >= edited.size() || !replacement(edited.get(index++), slip, change)) return false;
    }
    return index == edited.size();
  }

  private static boolean replacement(Token token, Slip slip, Change change) {
    int start = change.start() - slip.start();
    return token.start() >= start
        && token.end() <= start + change.text().length()
        && token.spelling().equals(change.text().strip());
  }

  static final class Budget {
    private final Map<Integer, Integer> counts = new LinkedHashMap<>();
    private int remaining = FILE_BYTES;

    boolean charge(int start, int bytes) {
      int count = counts.getOrDefault(start, 0);
      if (count >= CANDIDATES || bytes > BLOCK_BYTES || bytes > remaining) return false;
      counts.put(start, count + 1);
      remaining -= bytes;
      return true;
    }
  }
}

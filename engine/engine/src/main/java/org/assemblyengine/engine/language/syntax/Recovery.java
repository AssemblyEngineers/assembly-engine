package org.assemblyengine.engine.language.syntax;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import org.assemblyengine.engine.language.syntax.Parser.Result.Failed;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.assemblyengine.engine.language.syntax.Tokens.Kind;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.jspecify.annotations.Nullable;

/// Diagnostic reading after a strict design parse failed. All offsets refer to the captured source.
/// Only a complete production yields a block. An unread header can reserve a name without a body.
public final class Recovery {
  /// A readable header reserves its name in the namespace of its declaration or row.
  public record Identity(Name type, Name name, boolean definition, boolean row) {}

  /// A declaration without a usable body and the nested names established before the restart.
  public record Unread(Identity identity, List<Identity> nested) {
    public Unread {
      nested = List.copyOf(nested);
    }

    /// A complete grammar tree can still be unavailable because a number is out of range.
    public static Unread of(Block block) {
      var nested = new ArrayList<Identity>();
      for (var entry : block.body().entries()) {
        if (entry instanceof Block child) {
          nested.add(new Identity(child.type(), child.name(), false, false));
        } else if (entry instanceof Each row) {
          nested.add(new Identity(row.keyword(), row.name(), false, true));
        }
      }
      var identity =
          new Identity(block.type(), block.name(), block.declaration().isPresent(), false);
      return new Unread(identity, nested);
    }
  }

  /// The unmatched opening brace and the range of the next header or end of file.
  public record MissingBrace(int opening, int next, int nextEnd) {}

  /// The half-open trial interval excludes layout after a written closing brace. A restart at a
  /// possible sibling can let reading continue even when the intervening text is unsafe to edit.
  public record Slip(
      int start,
      int end,
      boolean proven,
      Failed failure,
      Optional<Name> missingValue,
      Optional<MissingBrace> missingBrace) {}

  /// Independent blocks, unavailable names and slips, or a depth refusal for the whole file.
  public record Result(
      List<Block> blocks,
      List<Unread> unavailable,
      List<Slip> slips,
      Optional<Parser.Result.TooDeep> tooDeep) {}

  /// Facts recorded by the grammar before its first failure. Entry offsets distinguish a missing
  /// closing brace from a header encountered while reading a value or an argument.
  static final class Trace {
    @Nullable Identity identity;
    int headerEnd = -1;
    int opening = -1;
    final Set<Integer> entries = new LinkedHashSet<>();
    final Set<Identity> nested = new LinkedHashSet<>();
    @Nullable Failed failure;
    boolean tooDeep;
    private @Nullable Name empty;
    private int emptyAt = -1;
    private boolean word;

    /// A failed value at a closing brace or EOF can establish an empty member.
    void member(Name name, int start, int end, int next, @Nullable Value value) {
      if (value == null && start == end && (next == '}' || next == -1)) {
        empty = name;
        emptyAt = end;
        word = false;
      } else if (value instanceof WordValue candidate && !candidate.text().contains(".")) {
        // The grammar can take the next assignment's name as a word. Only its equals sign
        // establishes the omission. A bare word on the following line remains a valid value.
        empty = name;
        emptyAt = end;
        word = true;
      }
    }

    /// Only an unsuccessful diagnostic parse needs a restart or a depth refusal.
    Failed failure() {
      return Objects.requireNonNull(failure);
    }

    /// The candidate must lead directly to the first grammar failure through whitespace alone.
    Optional<Name> missingValue(SourceText source) {
      int offset = failure().offset();
      if (emptyAt < 0 || (word && source.at(offset) != '=')) return Optional.empty();
      int at = emptyAt;
      while (at < offset && isSpace(source.at(at))) at++;
      return at == offset ? Optional.ofNullable(empty) : Optional.empty();
    }
  }

  private final SourceText source;
  private final List<Token> tokens;
  private final int[] closing;
  private final BiPredicate<String, String> legalChild;
  private final List<Block> blocks = new ArrayList<>();
  private final List<Unread> unavailable = new ArrayList<>();
  private final List<Slip> slips = new ArrayList<>();

  /// Pair delimiters across the whole file before testing any restart candidate.
  private Recovery(SourceText source, BiPredicate<String, String> legalChild) {
    this.source = source;
    this.legalChild = legalChild;
    tokens = Tokens.scan(source);
    closing = delimiters(tokens);
  }

  /// When no registry is available, a possible child cannot establish a sibling boundary.
  public static Optional<Slip> provenAt(SourceText source, int offset) {
    return provenAt(read(source, (parent, child) -> true), offset);
  }

  /// Reuse the boundaries already established for this capture.
  public static Optional<Slip> provenAt(Result result, int offset) {
    return result.slips().stream()
        .filter(slip -> slip.proven() && slip.start() <= offset && offset <= slip.end())
        .filter(slip -> offset < slip.end() || offset == slip.failure().offset())
        .findFirst();
  }

  /// Recover independent blocks using the enclosing kind's permitted children.
  public static Result read(SourceText source, BiPredicate<String, String> legalChild) {
    return new Recovery(source, legalChild).read();
  }

  /// Restart at a later header after a slip. A depth failure discards all partial results.
  private Result read() {
    int index = 0;
    while (index < tokens.size()) {
      var token = tokens.get(index);
      if (token.kind() == Kind.COMMENT) {
        index++;
        continue;
      }
      var trace = new Trace();
      var block = Parser.designAt(source, token.start()).diagnosticBlock(trace);
      if (trace.tooDeep) {
        var deep = new Parser.Result.TooDeep(trace.failure().offset());
        return new Result(List.of(), List.of(), List.of(), Optional.of(deep));
      }
      if (block.isPresent()) {
        blocks.add(block.get());
        index = atOrAfter(index + 1, block.get().end());
      } else {
        index = restart(index, trace);
      }
    }
    return new Result(
        List.copyOf(blocks), List.copyOf(unavailable), List.copyOf(slips), Optional.empty());
  }

  private int atOrAfter(int index, int offset) {
    while (index < tokens.size() && tokens.get(index).start() < offset) index++;
    return index;
  }

  /// Only a written closing brace or a proven omission establishes the block's extent.
  private enum Boundary {
    WRITTEN,
    MISSING_BRACE,
    UNCERTAIN
  }

  /// A matched outer brace proves the extent even when several entries are malformed. Skip complete
  /// nested groups as units so their internal headers cannot become declarations.
  private int restart(int start, Trace trace) {
    int index = atOrAfter(start + 1, trace.headerEnd);
    int opening = atOrAfter(index, trace.opening);
    int end = recordEnd(trace, opening);
    boolean closed = end >= 0;
    int limit = closed ? end : tokens.size();
    boolean possibleChild = false;
    int depth = 0;
    while (index < limit) {
      var token = tokens.get(index);
      if (headerStart(index)) {
        var child = child(trace, token, depth);
        if (child.isPresent()) {
          if (depth == 1) trace.nested.add(child.get());
          possibleChild = true;
        } else if (!closed && sibling(token)) {
          var boundary =
              atEntry(trace, depth, token.start()) ? Boundary.MISSING_BRACE : Boundary.UNCERTAIN;
          return finish(start, trace, index, token.start(), boundary);
        }
      }
      if (nestedGroup(index, opening)) {
        index = closing[index] + 1;
      } else {
        if (opens(token)) depth++;
        index++;
      }
    }
    if (closed) {
      return finish(start, trace, nextHeader(limit + 1), tokens.get(limit).end(), Boundary.WRITTEN);
    }
    var boundary =
        !possibleChild && missingAtEnd(trace, depth) ? Boundary.MISSING_BRACE : Boundary.UNCERTAIN;
    return finish(start, trace, index, source.length(), boundary);
  }

  private boolean nestedGroup(int index, int opening) {
    return index != opening && closing[index] >= 0;
  }

  private int recordEnd(Trace trace, int opening) {
    if (trace.opening < 0) return -1;
    if (closing[opening] >= 0) return closing[opening];
    return afterDelimiterSlip(opening, trace.failure().offset());
  }

  /// A single missing or mistyped inner delimiter can leave the outer block unmatched. Require a
  /// written outer brace and a balanced suffix. The grammar retains its failure.
  private int afterDelimiterSlip(int opening, int failure) {
    int at = atOrAfter(opening + 1, failure);
    if (!delimiterSlip(at, failure)) return -1;
    String written = tokens.get(at).spelling();
    var stack = new ArrayDeque<Token>();
    for (int index = opening; index < tokens.size(); index++) {
      var token = tokens.get(index);
      if (index == at) {
        if (!innerSlip(stack, at)) return -1;
        if (written.equals("}") && stack.size() == 1 && endsBlock(index)) return index;
        if (!written.equals(",")) continue;
      }
      if (opens(token)) {
        stack.push(token);
      } else if (matches(stack.peek(), token)) {
        stack.pop();
        if (stack.isEmpty()) return index;
      } else if (closes(token)) {
        return -1;
      }
    }
    return -1;
  }

  /// Only a comma or a written list or record closer can signal a missing inner delimiter.
  private boolean delimiterSlip(int at, int failure) {
    if (at >= tokens.size() || tokens.get(at).start() != failure) return false;
    return switch (tokens.get(at).spelling()) {
      case ",", "}", "]" -> true;
      default -> false;
    };
  }

  /// Any closing delimiter can interrupt a search for the end of an unfinished group.
  private static boolean closes(Token token) {
    return switch (token.spelling()) {
      case "}", "]", ")" -> true;
      default -> false;
    };
  }

  /// The written brace can close the block after a missing bracket only at EOF or before an
  /// independent header, never just because the next token starts a new line.
  private boolean endsBlock(int index) {
    int next = index + 1;
    while (next < tokens.size() && tokens.get(next).kind() == Kind.COMMENT) next++;
    return next == tokens.size() || (startsLine(next) && sibling(tokens.get(next)));
  }

  /// A comma may separate two list records only if the second record is complete.
  private boolean innerSlip(ArrayDeque<Token> stack, int at) {
    if (stack.size() < 2) return false;
    String open = stack.pop().spelling();
    String written = tokens.get(at).spelling();
    if (written.equals("}")) return open.equals("[");
    if (written.equals("]")) return open.equals("{");
    if (!open.equals("{") || !stack.peek().spelling().equals("[")) return false;
    int next = at + 1;
    while (next < tokens.size() && tokens.get(next).kind() == Kind.COMMENT) next++;
    return next < tokens.size() && tokens.get(next).spelling().equals("{") && closing[next] >= 0;
  }

  /// EOF can stand for a missing brace only at the outer record's next entry.
  private boolean missingAtEnd(Trace trace, int depth) {
    return trace.opening >= 0
        && atEntry(trace, depth, source.length())
        && trace.failure().offset() == source.length();
  }

  private static boolean atEntry(Trace trace, int depth, int offset) {
    return depth == 1 && trace.entries.contains(offset);
  }

  /// Only a legal child or a row can compete with a sibling for the same header.
  private Optional<Identity> child(Trace trace, Token token, int depth) {
    var identity = trace.identity;
    if (depth == 0 || identity == null) return Optional.empty();
    String parent = identity.type().text();
    if (!token.spelling().equals("each") && !legalChild.test(parent, token.spelling())) {
      return Optional.empty();
    }
    return Parser.designAt(source, token.start()).childHeader();
  }

  private boolean sibling(Token token) {
    return Parser.designAt(source, token.start()).candidateHeader().isPresent();
  }

  /// Skip matched groups when looking for the next top-level header.
  private int nextHeader(int index) {
    while (index < tokens.size()) {
      Token token = tokens.get(index);
      if (headerStart(index) && sibling(token)) break;
      index = closing[index] >= 0 ? closing[index] + 1 : index + 1;
    }
    return index;
  }

  /// Reserve only headers within the unread interval. An uncertain restart retains the first error.
  private int finish(int start, Trace trace, int next, int end, Boundary boundary) {
    var identity = trace.identity;
    if (identity != null) {
      var nested = trace.nested.stream().filter(id -> id.type().offset() < end).toList();
      unavailable.add(new Unread(identity, nested));
    }
    Optional<MissingBrace> brace = Optional.empty();
    var failure = trace.failure();
    boolean insideNext = failure.offset() > end && failure.offset() < source.length();
    if (next < tokens.size() && (boundary == Boundary.MISSING_BRACE || insideNext)) {
      // A later failure belongs to the next production even if the preceding record has an
      // unfinished child. Keep the first failure of the prefix without guessing a delimiter.
      var prefix = new Trace();
      Parser.designAt(source, tokens.get(start).start(), end).diagnosticBlock(prefix);
      failure = prefix.failure();
    }
    if (boundary == Boundary.MISSING_BRACE) {
      int nextEnd = next < tokens.size() ? tokens.get(next).end() : end;
      brace = Optional.of(new MissingBrace(trace.opening, end, nextEnd));
    }
    slips.add(
        new Slip(
            tokens.get(start).start(),
            end,
            boundary != Boundary.UNCERTAIN,
            failure,
            brace.isEmpty() ? trace.missingValue(source) : Optional.empty(),
            brace));
    return next;
  }

  private boolean headerStart(int index) {
    return tokens.get(index).kind() == Kind.NAME && startsLine(index);
  }

  /// A restart candidate must be the first token after the line's indentation.
  private boolean startsLine(int index) {
    int start = tokens.get(index).start();
    int offset = start - 1;
    while (offset >= 0 && (source.at(offset) == ' ' || source.at(offset) == '\t')) offset--;
    return offset < 0 || source.at(offset) == '\n';
  }

  private static boolean isSpace(int c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r';
  }

  /// Count calls as well as lists and records when tracking the depth of a candidate header.
  private static boolean opens(Token token) {
    return switch (token.spelling()) {
      case "{", "[", "(" -> true;
      default -> false;
    };
  }

  /// Match only pairs with no unmatched opening between them. An unfinished inner record or list
  /// cannot supply evidence for a closing brace on the outer block.
  private static int[] delimiters(List<Token> tokens) {
    int[] closing = new int[tokens.size()];
    var stack = new ArrayDeque<Integer>();
    for (int index = 0; index < tokens.size(); index++) {
      closing[index] = -1;
      Token token = tokens.get(index);
      if (opens(token)) {
        stack.push(index);
      } else if (!stack.isEmpty() && matches(tokens.get(stack.peek()), token)) {
        closing[stack.pop()] = index;
      }
    }
    return closing;
  }

  /// Match only like delimiters so a mistyped closer cannot pop a different group.
  private static boolean matches(Token opening, Token closing) {
    return switch (opening.spelling()) {
      case "{" -> closing.spelling().equals("}");
      case "[" -> closing.spelling().equals("]");
      case "(" -> closing.spelling().equals(")");
      default -> false;
    };
  }
}

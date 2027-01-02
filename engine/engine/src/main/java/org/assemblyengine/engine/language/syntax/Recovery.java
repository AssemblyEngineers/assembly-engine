package org.assemblyengine.engine.language.syntax;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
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

/// Diagnostic reading after a strict design parse failed. All offsets refer to the captured source.
/// Only a complete production yields a block. An unread header can reserve a name without a body.
public final class Recovery {
  public record Identity(Name type, Name name, boolean definition, boolean row) {}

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

  public record Result(
      List<Block> blocks,
      List<Unread> unavailable,
      List<Slip> slips,
      Optional<Parser.Result.TooDeep> tooDeep) {}

  /// Facts recorded by the grammar before its first failure. Entry offsets distinguish a missing
  /// closing brace from a header encountered while reading a value or an argument.
  static final class Trace {
    Identity identity;
    int headerEnd = -1;
    int opening = -1;
    final Set<Integer> entries = new LinkedHashSet<>();
    final Set<Identity> nested = new LinkedHashSet<>();
    Failed failure;
    boolean tooDeep;
    private Name empty;
    private int emptyAt = -1;
    private boolean word;

    void member(Name name, int start, int end, int next, Optional<Value> value) {
      if (value.isEmpty() && start == end && (next == '}' || next == -1)) {
        empty = name;
        emptyAt = end;
        word = false;
      } else if (value.orElse(null) instanceof WordValue candidate
          && !candidate.text().contains(".")) {
        // The grammar can take the next assignment's name as a word. Only its equals sign
        // establishes the omission. A bare word on the following line remains a valid value.
        empty = name;
        emptyAt = end;
        word = true;
      }
    }

    Optional<Name> missingValue(SourceText source) {
      if (emptyAt < 0 || (word && source.at(failure.offset()) != '=')) return Optional.empty();
      int at = emptyAt;
      while (at < failure.offset() && isSpace(source.at(at))) at++;
      return at == failure.offset() ? Optional.of(empty) : Optional.empty();
    }
  }

  private final SourceText source;
  private final List<Token> tokens;
  private final int[] closing;
  private final BiPredicate<String, String> legalChild;
  private final List<Block> blocks = new ArrayList<>();
  private final List<Unread> unavailable = new ArrayList<>();
  private final List<Slip> slips = new ArrayList<>();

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

  public static Result read(SourceText source, BiPredicate<String, String> legalChild) {
    return new Recovery(source, legalChild).read();
  }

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
        var deep = new Parser.Result.TooDeep(trace.failure.offset());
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

  /// A matched outer brace proves the extent even when several entries are malformed. Skip complete
  /// nested groups as units so their internal headers cannot become declarations.
  private int restart(int start, Trace trace) {
    int index = atOrAfter(start + 1, trace.headerEnd);
    int opening = atOrAfter(index, trace.opening);
    int end = trace.opening < 0 ? -1 : closing[opening];
    if (end < 0 && trace.opening >= 0) {
      end = afterDelimiterSlip(opening, trace.failure.offset());
    }
    boolean closed = end >= 0;
    int limit = closed ? end : tokens.size();
    boolean ambiguous = false;
    int depth = 0;
    while (index < limit) {
      var token = tokens.get(index);
      if (token.kind() == Kind.NAME && startsLine(index)) {
        var child = child(trace, token, depth);
        if (child.isPresent()) {
          if (depth == 1) trace.nested.add(child.get());
          ambiguous |= !closed;
        } else if (!closed && sibling(token)) {
          boolean boundary = depth == 1 && trace.entries.contains(token.start());
          return finish(start, trace, index, token.start(), boundary, !ambiguous && boundary);
        }
      }
      if (index != opening && closing[index] >= 0) {
        index = closing[index] + 1;
      } else {
        if (opens(token)) depth++;
        index++;
      }
    }
    if (closed) {
      return finish(start, trace, nextHeader(limit + 1), tokens.get(limit).end(), false, true);
    }
    return atEnd(start, trace, index, depth, ambiguous);
  }

  /// A single missing or mistyped inner delimiter can leave the outer block unmatched. Require a
  /// written outer brace and a balanced suffix. The grammar retains its failure.
  private int afterDelimiterSlip(int opening, int failure) {
    int at = atOrAfter(opening + 1, failure);
    if (at >= tokens.size() || tokens.get(at).start() != failure) return -1;
    String written = tokens.get(at).spelling();
    if (!written.equals(",") && !written.equals("}") && !written.equals("]")) return -1;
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
      } else if (token.spelling().equals("}")
          || token.spelling().equals("]")
          || token.spelling().equals(")")) {
        return -1;
      }
    }
    return -1;
  }

  /// The written brace can close the block after a missing bracket only at EOF or before an
  /// independent header, never just because the next token starts a new line.
  private boolean endsBlock(int index) {
    int next = index + 1;
    while (next < tokens.size() && tokens.get(next).kind() == Kind.COMMENT) next++;
    return next == tokens.size() || (startsLine(next) && sibling(tokens.get(next)));
  }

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

  private int atEnd(int start, Trace trace, int index, int depth, boolean ambiguous) {
    boolean boundary =
        trace.opening >= 0
            && depth == 1
            && trace.entries.contains(source.length())
            && trace.failure.offset() == source.length();
    return finish(start, trace, index, source.length(), boundary, boundary && !ambiguous);
  }

  private Optional<Identity> child(Trace trace, Token token, int depth) {
    if (depth == 0 || trace.identity == null) return Optional.empty();
    String parent = trace.identity.type().text();
    if (!token.spelling().equals("each") && !legalChild.test(parent, token.spelling())) {
      return Optional.empty();
    }
    return Parser.designAt(source, token.start()).childHeader();
  }

  private boolean sibling(Token token) {
    return Parser.designAt(source, token.start()).candidateHeader().isPresent();
  }

  private int nextHeader(int index) {
    while (index < tokens.size()) {
      Token token = tokens.get(index);
      if (token.kind() == Kind.NAME && startsLine(index) && sibling(token)) break;
      index = closing[index] >= 0 ? closing[index] + 1 : index + 1;
    }
    return index;
  }

  private int finish(int start, Trace trace, int next, int end, boolean missing, boolean proven) {
    if (trace.identity != null) {
      var nested = trace.nested.stream().filter(id -> id.type().offset() < end).toList();
      unavailable.add(new Unread(trace.identity, nested));
    }
    Optional<MissingBrace> brace = Optional.empty();
    var failure = trace.failure;
    if (missing && proven) {
      int nextEnd = next < tokens.size() ? tokens.get(next).end() : end;
      brace = Optional.of(new MissingBrace(trace.opening, end, nextEnd));
      failure = new Failed(end, "Expected `}` to close `" + trace.identity.name().text() + "`.");
    }
    slips.add(
        new Slip(
            tokens.get(start).start(),
            end,
            proven,
            failure,
            brace.isEmpty() ? trace.missingValue(source) : Optional.empty(),
            brace));
    return next;
  }

  private boolean startsLine(int index) {
    int start = tokens.get(index).start();
    int offset = start - 1;
    while (offset >= 0 && (source.at(offset) == ' ' || source.at(offset) == '\t')) offset--;
    return offset < 0 || source.at(offset) == '\n';
  }

  private static boolean isSpace(int c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r';
  }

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

  private static boolean matches(Token opening, Token closing) {
    return switch (opening.spelling()) {
      case "{" -> closing.spelling().equals("}");
      case "[" -> closing.spelling().equals("]");
      case "(" -> closing.spelling().equals(")");
      default -> false;
    };
  }
}

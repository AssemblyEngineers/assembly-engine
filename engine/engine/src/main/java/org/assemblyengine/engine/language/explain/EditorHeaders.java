package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;

/// Recover the written slots of a header, including the space after an unfinished equals sign.
final class EditorHeaders {
  private EditorHeaders() {}

  /// Each comma ends one slot. Commas inside a position belong to its value.
  record Slot(int start, Optional<Token> name, Optional<Token> equals, List<Token> value) {}

  /// Written parameter slots and the closing boundary, even when the list is unfinished.
  record Parameters(List<Slot> slots, int end, boolean complete) {
    List<Token> names() {
      return slots.stream().flatMap(slot -> slot.name().stream()).toList();
    }

    Optional<Slot> at(int offset) {
      if (offset > end) return Optional.empty();
      return slots.stream().filter(slot -> slot.start() <= offset).reduce((_, last) -> last);
    }
  }

  /// The equals sign and any template name and arguments written so far.
  record Call(Token equals, Optional<Token> name, Optional<Parameters> arguments) {}

  /// The parameters before the equals sign belong to a definition or a reserved row. The next token
  /// is the body opener, if present, or the first token outside this header.
  record Header(
      Token kind,
      Token name,
      Optional<Token> keyword,
      Optional<Parameters> parameters,
      Optional<Call> call,
      int next) {
    boolean definition() {
      return keyword.isPresent();
    }

    boolean row() {
      return keyword.isEmpty() && kind.spelling().equals("each") && call.isEmpty();
    }
  }

  /// Distinguish a two-word block or a three-word definition from a member assignment.
  static boolean starts(List<Token> tokens, int at) {
    if (!name(tokens, at) || !name(tokens, at + 1)) return false;
    return is(tokens, at + 2, "{")
        || is(tokens, at + 2, "=")
        || (is(tokens, at, "each") && is(tokens, at + 2, "("))
        || (is(tokens, at, "template") && name(tokens, at + 2));
  }

  /// Read a header up to the next body or the boundary of its enclosing block.
  static Header read(List<Token> tokens, int at, int limit, int end) {
    boolean definition = is(tokens, at, "template") && name(tokens, at + 2);
    var keyword = definition ? Optional.of(tokens.get(at++)) : Optional.<Token>empty();
    Token kind = tokens.get(at++);
    Token name = tokens.get(at++);
    var inputs = Optional.<Parameters>empty();
    if ((definition || kind.spelling().equals("each")) && is(tokens, at, "(")) {
      int next = afterParameters(tokens, at, limit);
      inputs = Optional.of(parameters(tokens, at, next, end));
      at = next;
    }
    var call = Optional.<Call>empty();
    if (at < limit && is(tokens, at, "=")) {
      Token equals = tokens.get(at++);
      var target =
          at < limit && name(tokens, at) ? Optional.of(tokens.get(at++)) : Optional.<Token>empty();
      var arguments = Optional.<Parameters>empty();
      if (at < limit && is(tokens, at, "(")) {
        int next = afterParameters(tokens, at, limit);
        arguments = Optional.of(parameters(tokens, at, next, end));
        at = next;
      }
      call = Optional.of(new Call(equals, target, arguments));
    }
    return new Header(kind, name, keyword, inputs, call, at);
  }

  /// Stop at a new header or a brace even when the closing parenthesis is missing.
  private static int afterParameters(List<Token> tokens, int open, int limit) {
    for (int i = open + 1; i < limit; i++) {
      if (is(tokens, i, ")")) return i + 1;
      if (is(tokens, i, "{") || is(tokens, i, "}") || starts(tokens, i)) return i;
    }
    return limit;
  }

  /// Include the empty slot after a comma so completion can start before the next word.
  private static Parameters parameters(List<Token> tokens, int open, int next, int end) {
    boolean complete = is(tokens, next - 1, ")");
    int limit = complete ? next - 1 : next;
    int boundary = next < tokens.size() ? tokens.get(next).start() : end;
    var slots = new ArrayList<Slot>();
    int start = open + 1;
    int depth = 0;
    for (int i = start; i < limit; i++) {
      if (is(tokens, i, "[")) depth++;
      if (is(tokens, i, "]") && depth > 0) depth--;
      if (depth == 0 && is(tokens, i, ",")) {
        slots.add(slot(tokens, start, i));
        start = i + 1;
      }
    }
    slots.add(slot(tokens, start, limit));
    return new Parameters(
        List.copyOf(slots), complete ? tokens.get(limit).start() : boundary, complete);
  }

  /// Preserve the cursor position after the opening parenthesis or separator.
  private static Slot slot(List<Token> tokens, int start, int limit) {
    int offset = tokens.get(start - 1).end();
    var name =
        start < limit && name(tokens, start)
            ? Optional.of(tokens.get(start++))
            : Optional.<Token>empty();
    var equals =
        start < limit && is(tokens, start, "=")
            ? Optional.of(tokens.get(start++))
            : Optional.<Token>empty();
    return new Slot(offset, name, equals, tokens.subList(start, limit));
  }

  private static boolean name(List<Token> tokens, int at) {
    return at < tokens.size() && tokens.get(at).kind() == Tokens.Kind.NAME;
  }

  static boolean is(List<Token> tokens, int at, String word) {
    return at < tokens.size() && tokens.get(at).spelling().equals(word);
  }
}

package org.assemblyengine.engine.language.explain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;

/// A list that the record around it goes on without closing. Reading stops at what follows the
/// list, which is not where the mistake is.
///
/// @param brackets the `[` left open, the outer one first
/// @param next the name of the member after the list, or the `}` of the record around it
/// @param comma whether a comma stands between the last item and `next`
record UnclosedList(List<Token> brackets, Token next, boolean comma) {
  UnclosedList {
    brackets = List.copyOf(brackets);
  }

  /// Finds the list left open where reading failed. It is empty when the list is closed further on,
  /// or when a row without its `{` explains the failure as well, since then a missing `]` would be
  /// a guess.
  ///
  /// @param tokens the tokens of the file without comments
  /// @param failure the index of the token at which reading failed
  static Optional<UnclosedList> at(List<Token> tokens, int failure) {
    int next = follower(tokens, failure);
    if (next < 0) return Optional.empty();

    Deque<Token> open = new ArrayDeque<>();
    tokens.subList(0, next).forEach(token -> step(open, token));
    var brackets = new ArrayList<Token>();
    while (!open.isEmpty() && open.getFirst().spelling().equals("[")) {
      brackets.addFirst(open.pop());
    }
    if (brackets.isEmpty() || !leftOpen(tokens, next, open)) return Optional.empty();
    return Optional.of(
        new UnclosedList(brackets, tokens.get(next), tokens.get(next - 1).spelling().equals(",")));
  }

  /// What a person does to close the list.
  String repair() {
    String closing = "`" + "]".repeat(brackets.size()) + "`";
    String place = " before `" + next.spelling() + "`";
    return comma
        ? "Replace the `,`" + place + " with " + closing + "."
        : "Add the missing " + closing + place + ".";
  }

  /// The index of the member name or `}` that follows the list, or -1. After a comma a name reads
  /// as an item, so reading fails only at the `=` behind it.
  private static int follower(List<Token> tokens, int failure) {
    if (failure >= tokens.size()) return -1;
    if (tokens.get(failure).spelling().equals("}") || startsMember(tokens, failure)) return failure;
    return failure > 0 && startsMember(tokens, failure - 1) ? failure - 1 : -1;
  }

  private static boolean startsMember(List<Token> tokens, int index) {
    return tokens.get(index).kind() == Tokens.Kind.NAME
        && index + 1 < tokens.size()
        && tokens.get(index + 1).spelling().equals("=");
  }

  /// Whether the record around the list ends before a `]` closes the list. A `}` followed by a
  /// comma or `]` ends a row, so outside a row it belongs to one whose `{` is missing.
  ///
  /// @param around the brackets open around the list, the innermost first
  private static boolean leftOpen(List<Token> tokens, int next, Deque<Token> around) {
    Deque<Token> inner = new ArrayDeque<>();
    for (int i = next; i < tokens.size(); i++) {
      Token token = tokens.get(i);
      if (token.spelling().equals("]") && inner.isEmpty()) return false;
      if (token.spelling().equals("}")
          && inner.stream().noneMatch(bracket -> bracket.spelling().equals("{"))) {
        boolean endsRow =
            i + 1 < tokens.size() && List.of(",", "]").contains(tokens.get(i + 1).spelling());
        return inRow(around) || !endsRow;
      }
      step(inner, token);
    }
    return true;
  }

  /// Whether the innermost open record is an item of a list.
  private static boolean inRow(Deque<Token> open) {
    return open.size() > 1
        && open.stream().skip(1).findFirst().orElseThrow().spelling().equals("[");
  }

  /// Follows one token. A `}` also ends the lists left open inside its record, so that two lists
  /// without their `]` are both found.
  private static void step(Deque<Token> open, Token token) {
    switch (token.spelling()) {
      case "{", "[" -> open.push(token);
      case "]" -> {
        if (!open.isEmpty() && open.getFirst().spelling().equals("[")) open.pop();
      }
      case "}" -> {
        while (!open.isEmpty() && open.pop().spelling().equals("[")) {
          // The record's own `{` ends the loop.
        }
      }
      default -> {}
    }
  }
}

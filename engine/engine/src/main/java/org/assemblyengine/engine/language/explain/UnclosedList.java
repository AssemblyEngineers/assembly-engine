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
/// @param next the first name of the member or block after the list, or the `}` of the record
///   around it
/// @param comma the comma between the last item and `next`, if there is one
record UnclosedList(List<Token> brackets, Token next, Optional<Token> comma) {
  UnclosedList {
    brackets = List.copyOf(brackets);
  }

  /// Finds the list left open where reading failed. It is empty when the list is closed further on,
  /// or when a brace is missing or extra, since then a missing `]` would be a guess.
  ///
  /// @param tokens the tokens of the file without comments
  /// @param failure the index of the token at which reading failed
  static Optional<UnclosedList> at(List<Token> tokens, int failure) {
    int next = follower(tokens, failure);
    if (next < 0 || !hasEveryBrace(tokens)) return Optional.empty();

    Deque<Token> open = new ArrayDeque<>();
    tokens.subList(0, next).forEach(token -> step(open, token));
    var brackets = new ArrayList<Token>();
    while (!open.isEmpty() && open.getFirst().spelling().equals("[")) {
      brackets.addFirst(open.pop());
    }
    if (brackets.isEmpty() || !leftOpen(tokens, next)) return Optional.empty();
    Token previous = tokens.get(next - 1);
    return Optional.of(
        new UnclosedList(
            brackets,
            tokens.get(next),
            previous.spelling().equals(",") ? Optional.of(previous) : Optional.empty()));
  }

  /// The brackets that close the list.
  String closing() {
    return "]".repeat(brackets.size());
  }

  /// What a person does to close the list.
  String repair() {
    String place = " before `" + next.spelling() + "`";
    return comma.isPresent()
        ? "Replace the `,`" + place + " with `" + closing() + "`."
        : "Add the missing `" + closing() + "`" + place + ".";
  }

  /// The index of the `}` or the first name that follows the list, or -1. After a comma a name
  /// reads as an item, so reading fails only at the token behind it.
  private static int follower(List<Token> tokens, int failure) {
    if (failure >= tokens.size()) return -1;
    if (tokens.get(failure).spelling().equals("}") || startsEntry(tokens, failure)) return failure;
    return failure > 0 && startsEntry(tokens, failure - 1) ? failure - 1 : -1;
  }

  /// Whether a member (`name =`) or a nested block (`kind name {`) starts here.
  private static boolean startsEntry(List<Token> tokens, int index) {
    if (!isName(tokens, index)) return false;
    return isSpelled(tokens, index + 1, "=")
        || (isName(tokens, index + 1) && isSpelled(tokens, index + 2, "{"));
  }

  private static boolean isName(List<Token> tokens, int index) {
    return index < tokens.size() && tokens.get(index).kind() == Tokens.Kind.NAME;
  }

  private static boolean isSpelled(List<Token> tokens, int index, String spelling) {
    return index < tokens.size() && tokens.get(index).spelling().equals(spelling);
  }

  /// Whether the record around the list ends before a `]` closes the list.
  private static boolean leftOpen(List<Token> tokens, int next) {
    Deque<Token> inner = new ArrayDeque<>();
    for (Token token : tokens.subList(next, tokens.size())) {
      if (token.spelling().equals("]") && inner.isEmpty()) return false;
      if (token.spelling().equals("}")
          && inner.stream().noneMatch(bracket -> bracket.spelling().equals("{"))) {
        return true;
      }
      step(inner, token);
    }
    return true;
  }

  /// A row without its `{`, a `[` typed for `{` and a `}` typed for `]` all leave a `}` too many.
  private static boolean hasEveryBrace(List<Token> tokens) {
    return count(tokens, "{") == count(tokens, "}");
  }

  private static long count(List<Token> tokens, String brace) {
    return tokens.stream().filter(token -> token.spelling().equals(brace)).count();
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

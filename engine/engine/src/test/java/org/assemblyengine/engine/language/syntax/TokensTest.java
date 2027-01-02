package org.assemblyengine.engine.language.syntax;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Checks exact token ranges and recovery at incomplete input.
class TokensTest {
  @Test
  void retainsOffsetsAndIncompleteStringsAcrossLines() {
    var source =
        Utf8.decode(
                "f.ae",
                "cells a {\r\n block = \"😀\"\n next = \"par".getBytes(StandardCharsets.UTF_8))
            .source();

    assertEquals(
        List.of(
            new Tokens.Token(Tokens.Kind.NAME, 0, 5, "cells"),
            new Tokens.Token(Tokens.Kind.NAME, 6, 7, "a"),
            new Tokens.Token(Tokens.Kind.PUNCTUATION, 8, 9, "{"),
            new Tokens.Token(Tokens.Kind.NAME, 12, 17, "block"),
            new Tokens.Token(Tokens.Kind.PUNCTUATION, 18, 19, "="),
            new Tokens.Token(Tokens.Kind.STRING, 20, 23, "\"😀\""),
            new Tokens.Token(Tokens.Kind.NAME, 25, 29, "next"),
            new Tokens.Token(Tokens.Kind.PUNCTUATION, 30, 31, "="),
            new Tokens.Token(Tokens.Kind.STRING, 32, 36, "\"par")),
        Tokens.scan(source));
  }

  @Test
  void keepsAnInputReferenceWholeInAnUnfinishedCall() {
    var source = Utf8.decode("f.ae", "ink(n=$n,".getBytes(StandardCharsets.UTF_8)).source();
    assertEquals(
        List.of(
            new Tokens.Token(Tokens.Kind.NAME, 0, 3, "ink"),
            new Tokens.Token(Tokens.Kind.PUNCTUATION, 3, 4, "("),
            new Tokens.Token(Tokens.Kind.NAME, 4, 5, "n"),
            new Tokens.Token(Tokens.Kind.PUNCTUATION, 5, 6, "="),
            new Tokens.Token(Tokens.Kind.PLACEHOLDER, 6, 8, "$n"),
            new Tokens.Token(Tokens.Kind.PUNCTUATION, 8, 9, ",")),
        Tokens.scan(source));
  }

  @Test
  void escapedQuotesAndCommentsRemainSingleTokens() {
    var source =
        Utf8.decode("f.ae", "a { n=\"a\\\"b\" # x\t😀\n}".getBytes(StandardCharsets.UTF_8))
            .source();

    assertEquals(
        List.of("a", "{", "n", "=", "\"a\\\"b\"", "# x\t😀", "}"),
        Tokens.scan(source).stream().map(Tokens.Token::spelling).toList());
  }
}

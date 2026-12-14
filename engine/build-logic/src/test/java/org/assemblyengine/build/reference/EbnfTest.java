package org.assemblyengine.build.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/// The grammar reader and recognizer the language fixture check computes syntax findings with.
class EbnfTest {
  @Test
  void aTextMatchesWhenAnyAlternativeMatchesAllOfIt() {
    var grammar = Ebnf.read("s ::= 'a' 'b' | 'a' 'c'\n");

    assertTrue(grammar.match("s", "ac".codePoints().toArray()).tree().isPresent());
  }

  @Test
  void farthestIsTheLongestPrefixOfSomeSentence() {
    var grammar = Ebnf.read("s ::= 'abc' | 'x' [0-9]+\n");

    Ebnf.Match inside = grammar.match("s", "abd".codePoints().toArray());
    Ebnf.Match end = grammar.match("s", "x12".codePoints().toArray());
    Ebnf.Match cut = grammar.match("s", "ab".codePoints().toArray());

    assertTrue(inside.tree().isEmpty());
    assertEquals(2, inside.farthest());
    assertTrue(end.tree().isPresent());
    assertTrue(cut.tree().isEmpty());
    assertEquals(2, cut.farthest());
  }

  @Test
  void theTreeNamesEachRuleItMatched() {
    var grammar = Ebnf.read("s ::= n ',' n\nn ::= [0-9]+\n");
    int[] text = "12,3".codePoints().toArray();

    Ebnf.Symbol tree = grammar.match("s", text).tree().orElseThrow();

    assertEquals(2, tree.all("n").size());
    assertEquals("3", Language.spelling(text, tree.all("n").get(1)));
  }

  @Test
  void exclusionIsRefusedBecauseTheRecognizerCannotHonorIt() {
    assertThrows(IllegalArgumentException.class, () -> Ebnf.read("s ::= [a-z]+ - 'x'\n"));
  }

  @Test
  void aReferenceToAnUndefinedRuleIsRefused() {
    var refused = assertThrows(IllegalArgumentException.class, () -> Ebnf.read("s ::= t\n"));

    assertTrue(refused.getMessage().contains("t, which is not defined"), refused.getMessage());
  }
}

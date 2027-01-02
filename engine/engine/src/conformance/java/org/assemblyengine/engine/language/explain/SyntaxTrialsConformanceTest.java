package org.assemblyengine.engine.language.explain;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.language.explain.SyntaxTrials.Change;
import org.junit.jupiter.api.Test;

/// Exercise the limit on the complete set of alternatives before selecting a unique reading.
class SyntaxTrialsConformanceTest {
  private static final String SOURCE = "bell dawn { pitch : 2 }";
  private static final int COLON = SOURCE.indexOf(':');

  private static SyntaxTrials.FileTrials trials() {
    return new SyntaxTrials().file(EditorSyntax.read("main/notes.ae", SOURCE.getBytes(UTF_8)));
  }

  private static Change replace(String text) {
    return new Change(COLON, COLON + 1, text, "Change punctuation", "Keep the value", false);
  }

  @Test
  void theSixteenthCandidateCountsAndAnUntestedAlternativePreventsAnEdit() {
    var choices = new ArrayList<Change>();
    choices.add(replace("="));
    for (char mark : "[]{}(),;!%&*+/?".toCharArray()) {
      choices.add(replace(String.valueOf(mark)));
    }
    assertEquals(16, choices.size());
    assertTrue(trials().tryEdits(COLON, choices, false).isPresent());
    choices.add(replace("@"));
    assertTrue(trials().tryEdits(COLON, choices, false).isEmpty());
  }

  @Test
  void twoReadableAlternativesWithDifferentLayoutsDoNotChooseForTheAuthor() {
    var choices = List.of(replace("="), replace(" ="));
    assertTrue(trials().tryEdits(COLON, choices, false).isEmpty());
  }
}

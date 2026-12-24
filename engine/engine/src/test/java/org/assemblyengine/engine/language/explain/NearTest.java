package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Which known names are offered for a misspelled one, and how much it costs to ask.
class NearTest {
  @Test
  void suggestsTheNamesWithinTheLimitClosestFirst() {
    List<String> known = List.of("podium", "podia", "poduim", "portico", "stadium", "pod");

    // Two letters swapped are one edit, as a letter more or less is.
    assertEquals(List.of("podium", "podia", "poduim"), Near.to("podiun", known));
    assertEquals(Optional.of("podium"), Near.single("podiun", known));
    assertEquals(Optional.empty(), Near.single("podiu", known));
    assertEquals(List.of("pod"), Near.to("pdo", known));
  }

  @Test
  void countsNoFurtherThanOnePastTheLimit() {
    assertEquals(0, Near.distance("lintel", "lintel", 2));
    assertEquals(2, Near.distance("lintel", "lintles", 2));
    assertEquals(3, Near.distance("lintel", "portico", 2));
    assertEquals(3, Near.distance("lintel", "lintel_of_the_door", 2));
    assertEquals(3, Near.distance("", "abcdefgh", 2));
    // Longer than the band is wide, so each row starts further along than the one above it.
    assertEquals(3, Near.distance("abcdefghijklmnop", "xabcdefhgijklmno", 3));
    // The cell before the last row's band holds a low count that an earlier row left there.
    assertEquals(2, Near.distance("aaaaaf", "aaaf", 2));
  }

  /// A character outside the basic plane is two chars of a string and one of a name.
  @Test
  void countsACharacterOfTwoCharsAsOne() {
    String face = "\uD83D\uDE00";

    assertEquals(1, Near.distance(face + "ab", "xab", 1));
    assertEquals(1, Near.distance("a" + face, face + "a", 1));
    assertEquals(2, Near.distance(face + face, "ab", 2));
    // Three characters allow one edit as three letters do, though they are six chars.
    assertEquals(List.of(), Near.to(face.repeat(3), List.of(face + "ab")));
    assertEquals(List.of(face + face), Near.to(face.repeat(3), List.of(face + face)));
  }

  /// The whole distance table of two such names takes forty gigabytes.
  @Test
  void answersForNamesOfAHundredThousandLetters() {
    String written = "a".repeat(100_000) + "b";
    String known = "a".repeat(100_000) + "c";

    assertEquals(Optional.of(known), Near.single(written, List.of(known, "a".repeat(99_000))));
  }
}

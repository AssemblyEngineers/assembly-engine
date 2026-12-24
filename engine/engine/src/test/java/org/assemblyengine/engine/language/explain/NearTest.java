package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import org.assemblyengine.canonical.json.CodePointOrder;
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

  /// The names kept between asks, the narrowing limit and the letters that rule a name out are all
  /// shortcuts, so they are held to the answer of comparing with every known name in full. A small
  /// alphabet puts many names near each other.
  @Test
  void answersAsComparingWithEveryKnownNameDoes() {
    var random = new Random(299);
    for (int round = 0; round < 2_000; round++) {
      List<String> known = new ArrayList<>();
      for (int i = random.nextInt(60); i > 0; i--) known.add(name(random));
      var names = new Near.Names(known);
      var written = List.of(name(random), name(random), known.isEmpty() ? "ab" : known.getFirst());

      // The same name is asked again with other names left out.
      for (double share : new double[] {0, 0.3, 0.7, 0.97}) {
        var without = new LinkedHashSet<String>();
        for (String name : known) if (random.nextDouble() < share) without.add(name);
        for (String asked : written) {
          List<String> near = nearest(asked, known);
          List<String> open = near.stream().filter(name -> !without.contains(name)).toList();
          assertEquals(near, Near.to(asked, known), asked + " among " + known);
          assertEquals(
              only(asked, open),
              names.single(asked, without),
              asked + " among " + known + " without " + without);
          for (int count : new int[] {1, 5, 20}) {
            assertEquals(
                open.stream().limit(count).toList(),
                names.closest(asked, without, count),
                count + " for " + asked + " among " + known + " without " + without);
          }
        }
      }
    }
  }

  private static String name(Random random) {
    String[] letters = {"a", "b", "c", "\u00E9", "\uD83D\uDE00"};
    var name = new StringBuilder();
    int alphabet = 2 + random.nextInt(letters.length - 1);
    for (int i = 1 + random.nextInt(random.nextBoolean() ? 4 : 11); i > 0; i--) {
      name.append(letters[random.nextInt(alphabet)]);
    }
    return name.toString();
  }

  private static int far(String written, String name) {
    int limit = Math.max(1, Math.min(3, written.codePointCount(0, written.length()) / 3));
    return Near.distance(written, name, limit) > limit ? -1 : Near.distance(written, name, limit);
  }

  /// Every known name within the limit, closest first and then in code point order.
  private static List<String> nearest(String written, List<String> known) {
    return known.stream()
        .distinct()
        .sorted(CodePointOrder.INSTANCE)
        .filter(name -> !name.equals(written) && far(written, name) >= 0)
        .sorted(Comparator.comparingInt(name -> far(written, name)))
        .toList();
  }

  private static Optional<String> only(String written, List<String> near) {
    if (near.isEmpty()
        || (near.size() > 1 && far(written, near.get(0)) == far(written, near.get(1)))) {
      return Optional.empty();
    }
    return Optional.of(near.getFirst());
  }

  /// Once enough names are held the limit narrows, and a closer name that comes after them in code
  /// point order still has to be found.
  @Test
  void aCloserNameIsFoundAfterManyFartherOnes() {
    var known =
        new ArrayList<>(
            List.of(
                "AAaaaa", "AaAaaa", "AaaAaa", "AaaaAa", "AaaaaA", "aAAaaa", "aAaAaa", "aAaaAa",
                "aAaaaA"));
    known.add("aaaaab");

    assertEquals(Optional.of("aaaaab"), Near.single("aaaaaa", known));
  }

  /// More names are close than are kept for a written name, and most of the kept ones are left out.
  @Test
  void theCloseNamesLeftAfterManyAreLeftOutAreAllFound() {
    List<String> known =
        IntStream.range(0, 100).mapToObj(i -> "lintel" + (char) ('\u0100' + i)).toList();
    var names = new Near.Names(known);

    assertEquals(
        known.subList(30, 50),
        names.closest("lintel", new LinkedHashSet<>(known.subList(0, 30)), 20));
  }

  /// Comparing two of these long names takes a table of millions of cells, so comparing again for
  /// each ask takes minutes.
  @Test
  void aNameAskedForAgainIsComparedOnce() {
    String long_ = "n".repeat(2_000);
    var names = new Near.Names(IntStream.range(0, 200).mapToObj(i -> long_ + i).toList());

    assertTimeoutPreemptively(
        Duration.ofSeconds(30),
        () -> {
          for (int ask = 0; ask < 50_000; ask++) {
            assertEquals(
                Optional.empty(), names.single(long_ + "zz", Set.of(long_ + 7, long_ + 17)));
          }
        });
  }

  /// A thousand names against a thousand, none of which has a letter of the other. Their tables
  /// take minutes, and passing over them takes less than a second.
  @Test
  void namesOfOtherLettersArePassedOverWithoutTheirTables() {
    var names =
        new Near.Names(IntStream.range(0, 1_000).mapToObj(i -> "abcd".repeat(2_000) + i).toList());

    assertTimeoutPreemptively(
        Duration.ofSeconds(15),
        () -> {
          for (int ask = 0; ask < 1_000; ask++) {
            assertEquals(Optional.empty(), names.single("efgh".repeat(2_000) + ask));
          }
        });
  }

  /// The whole distance table of two such names takes forty gigabytes.
  @Test
  void answersForNamesOfAHundredThousandLetters() {
    String written = "a".repeat(100_000) + "b";
    String known = "a".repeat(100_000) + "c";

    assertEquals(Optional.of(known), Near.single(written, List.of(known, "a".repeat(99_000))));
  }
}

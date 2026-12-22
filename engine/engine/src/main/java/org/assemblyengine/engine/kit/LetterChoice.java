package org.assemblyengine.engine.kit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// Chooses the letter that each painted role or brace is drawn with.
final class LetterChoice {
  private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz";

  private LetterChoice() {}

  /// What the choice gives.
  sealed interface Choice permits Chosen, Exhausted {}

  /// A letter for every paint.
  ///
  /// @param letters the letter of each paint that has one, the needed ones among them
  /// @param added the letters the legend did not have, in the order in which they were given
  record Chosen(Map<String, String> letters, List<Kit.Letter> added) implements Choice {
    /// Copies the letters.
    Chosen {
      letters = Map.copyOf(letters);
      added = List.copyOf(added);
    }
  }

  /// The first paint that got no letter, since the legend and the earlier paints had them all.
  record Exhausted(String paint) implements Choice {}

  /// Keeps the first letter the legend gives a paint, and gives a paint with none the first free
  /// letter of its name, or else of the alphabet. A letter the legend has stays taken.
  ///
  /// @param needed the paints to draw, in the order in which they are given letters
  static Choice of(List<Kit.Letter> legend, Collection<String> needed) {
    var letters = new LinkedHashMap<String, String>();
    var taken = new LinkedHashSet<String>();
    for (Kit.Letter letter : legend) {
      letters.putIfAbsent(letter.paint(), letter.letter());
      taken.add(letter.letter());
    }

    var added = new ArrayList<Kit.Letter>();
    for (String paint : needed) {
      if (letters.containsKey(paint)) continue;
      Optional<String> free = free(paint, taken);
      if (free.isEmpty()) return new Exhausted(paint);
      String letter = free.orElseThrow();
      letters.put(paint, letter);
      taken.add(letter);
      added.add(new Kit.Letter(letter, paint));
    }

    return new Chosen(letters, added);
  }

  /// The digits and underscores of a name are no letters, so they are passed over.
  private static Optional<String> free(String name, Set<String> taken) {
    return (name + ALPHABET)
        .chars()
        .filter(character -> character >= 'a' && character <= 'z')
        .mapToObj(Character::toString)
        .filter(letter -> !taken.contains(letter))
        .findFirst();
  }
}

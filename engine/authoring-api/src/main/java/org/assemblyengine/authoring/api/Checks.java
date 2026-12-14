package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.function.Function;
import org.assemblyengine.extension.api.Name;

/// The checks several records of the API share.
final class Checks {
  private Checks() {}

  /// Refuses a list of element kinds that is empty or holds one kind twice.
  static void kinds(List<Name> kinds, String what) {
    if (kinds.isEmpty()) {
      throw new IllegalArgumentException(what + " needs at least one kind");
    }
    distinct(kinds, Function.identity(), what + " names the kind ");
  }

  /// Refuses a list of edits that holds two edits of one member.
  static void edits(List<Edit> edits, String what) {
    distinct(edits, Edit::member, what + " edits the member ");
  }

  /// Refuses two items with one key, which the message names.
  static <T, K> void distinct(List<T> items, Function<T, K> key, String twice) {
    List<K> keys = items.stream().map(key).toList();
    for (int index = 0; index < keys.size(); index++) {
      if (keys.indexOf(keys.get(index)) != index) {
        throw new IllegalArgumentException(twice + keys.get(index) + " twice");
      }
    }
  }
}

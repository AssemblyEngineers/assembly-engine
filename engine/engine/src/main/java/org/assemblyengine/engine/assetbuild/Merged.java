package org.assemblyengine.engine.assetbuild;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;

/// The entries of the archive: for each name, the entry of the highest source that gives it, with
/// the names in code point order.
///
/// @param winners the entry of each name and the source that supplied it
record Merged(SortedMap<String, Winner> winners) {
  /// An entry of the archive and the source that supplied it.
  record Winner(ReadSource source, Held held) {}

  /// Merges the sources, given from the lowest to the highest.
  static Merged of(List<ReadSource> sources) {
    var winners = new TreeMap<String, Winner>(CodePointOrder.INSTANCE);
    for (ReadSource source : sources) {
      for (Map.Entry<String, Held> entry : source.entries().entrySet()) {
        winners.put(entry.getKey(), new Winner(source, entry.getValue()));
      }
    }
    return new Merged(winners);
  }

  /// Whether the archive keeps the entry of this name from the source, rather than the entry of a
  /// higher source.
  boolean keeps(ReadSource source, String name) {
    Winner winner = Objects.requireNonNull(winners.get(name), "every name of a source is merged");
    return winner.source().sequence() == source.sequence();
  }
}

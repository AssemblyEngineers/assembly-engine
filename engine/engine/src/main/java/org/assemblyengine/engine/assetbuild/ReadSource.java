package org.assemblyengine.engine.assetbuild;

import java.util.SortedMap;

/// A source that was read and is not refused: the entries it gives, by name in code point order.
///
/// @param kind the kind of the source
/// @param name the name findings give the source: the path the command line gave, or for a nested
///   jar the name of the jar that holds it, `!/` and the name of its entry
/// @param label the name the manifest gives the source: its file name, or for a nested jar the
///   label of the jar that holds it, `!/` and the name of its entry
/// @param sequence the place of the source in the order of reading
/// @param end the sequence of the last source read below this one, or its own when none
/// @param entries the entries the source gives
record ReadSource(
    Kind kind, String name, String label, int sequence, int end, SortedMap<String, Held> entries) {
  /// The same source, with the sequence of the last source read below it.
  ReadSource endingAt(int last) {
    return new ReadSource(kind, name, label, sequence, last, entries);
  }

  /// The same source with these entries.
  ReadSource withEntries(SortedMap<String, Held> given) {
    return new ReadSource(kind, name, label, sequence, end, given);
  }
}

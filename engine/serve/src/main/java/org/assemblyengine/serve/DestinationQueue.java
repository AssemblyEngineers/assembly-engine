package org.assemblyengine.serve;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonValue;

/// The queue of the compile process or of the worker: what the client sent it, first to last, that
/// the child has not taken, with the bytes of message body it holds.
///
/// A newer move of a tool session's handle takes the place of the unsent move of the same session,
/// handle and index, and goes to the end, unless a request of that session stands after the older
/// move. Nothing else is removed but by a take, a cancel or the end of the child.
final class DestinationQueue {
  private final List<Entry> entries = new ArrayList<>();
  private long bytes;

  /// The bytes of message body the queue holds.
  long bytes() {
    return bytes;
  }

  /// The bytes the queue would hold with the entry added, after the move it takes the place of is
  /// removed.
  long holding(Entry entry) {
    int replaced = replaced(entry);
    return bytes - (replaced < 0 ? 0 : entries.get(replaced).size()) + entry.size();
  }

  List<Entry> entries() {
    return List.copyOf(entries);
  }

  Optional<Entry> replacedEntry(Entry entry) {
    int index = replaced(entry);
    return index < 0 ? Optional.empty() : Optional.of(entries.get(index));
  }

  void remove(Entry entry) {
    if (entries.remove(entry)) {
      bytes -= entry.size();
    }
  }

  /// Adds the entry at the end, removing the unsent move it takes the place of.
  void add(Entry entry) {
    int replaced = replaced(entry);
    if (replaced >= 0) {
      bytes -= entries.remove(replaced).size();
    }
    append(entry);
  }

  /// Appends an entry already coalesced at its arrival.
  void append(Entry entry) {
    entries.add(entry);
    bytes += entry.size();
  }

  /// Adds the entry ahead of everything the queue holds.
  void addFirst(Entry entry) {
    entries.addFirst(entry);
    bytes += entry.size();
  }

  /// Takes the first entry.
  Optional<Entry> poll() {
    if (entries.isEmpty()) {
      return Optional.empty();
    }
    Entry first = entries.removeFirst();
    bytes -= first.size();
    return Optional.of(first);
  }

  /// Removes the request with this id, if the queue holds it.
  Optional<Relayed> removeRequest(JsonValue id) {
    for (int index = 0; index < entries.size(); index++) {
      if (entries.get(index) instanceof Relayed relayed
          && relayed.request().equals(Optional.of(id))) {
        entries.remove(index);
        bytes -= relayed.size();
        return Optional.of(relayed);
      }
    }
    return Optional.empty();
  }

  /// The ids of the requests the queue holds, first to last.
  List<JsonValue> requests() {
    return entries.stream().flatMap(entry -> entry.request().stream()).toList();
  }

  /// Removes every entry.
  void clear() {
    entries.clear();
    bytes = 0;
  }

  /// Removes every entry and gives them, first to last.
  List<Entry> drain() {
    List<Entry> drained = List.copyOf(entries);
    clear();
    return drained;
  }

  /// The index of the unsent move the entry takes the place of, or -1: the latest of its key, when
  /// no request of its session stands after it.
  private int replaced(Entry entry) {
    if (!(entry instanceof Relayed move) || move.key().isEmpty()) {
      return -1;
    }
    int older = entries.size() - 1;
    while (older >= 0
        && !(entries.get(older) instanceof Relayed relayed && relayed.key().equals(move.key()))) {
      older--;
    }
    if (older < 0) {
      return -1;
    }
    for (Entry after : entries.subList(older + 1, entries.size())) {
      if (after instanceof Relayed relayed && relayed.barrierFor(move)) {
        return -1;
      }
    }
    return older;
  }
}

package org.assemblyengine.engine.plan.cells;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.space.Position;

/// One table per file and kind. Equality of canonical JSON values is equality of their bytes.
final class PackedTable {
  private PackedTable() {}

  /// Assign an ID only on first use, retaining insertion order for the serialized table.
  static final class Writer {
    private final LinkedHashMap<JsonValue, JsonInteger> ids = new LinkedHashMap<>();

    JsonInteger id(JsonValue entry) {
      return ids.computeIfAbsent(entry, _ -> JsonInteger.of(ids.size() + 1L));
    }

    JsonArray entries() {
      return new JsonArray(List.copyOf(ids.keySet()));
    }
  }

  /// Check uniqueness before expanding the entries, then track first use independently.
  static final class Reader {
    private final Tree table;
    private final List<Tree> entries;
    private int used;

    /// Reject duplicates even when they would expand to different positions.
    Reader(Tree table) {
      this.table = table;
      entries = table.array();
      var distinct = new LinkedHashSet<JsonValue>();
      for (var entry : entries) {
        if (!distinct.add(entry.value())) throw entry.mismatch("duplicate table entry");
      }
    }

    /// The used IDs must form a prefix, independently of any other table in the file.
    Tree entry(long id) {
      if (id < 1 || id > entries.size()) throw table.mismatch("ID outside the table");
      if (id > used + 1L) throw table.mismatch("expected IDs in first-use order");
      if (id > used) used++;
      return entries.get((int) id - 1);
    }

    /// Only state references admit zero. Resolve each singleton against the current row.
    Optional<State> state(ClaimJson json, long id, Position at) {
      if (id == 0) return Optional.empty();
      return Optional.of(json.readPackedState(entry(id), at));
    }

    void finish() {
      if (used != entries.size()) throw table.mismatch("unused table entry");
    }
  }
}

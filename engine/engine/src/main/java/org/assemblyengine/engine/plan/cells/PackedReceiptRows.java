package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.RecipeJson.array;
import static org.assemblyengine.engine.plan.cells.RecipeJson.integer;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.space.Position;

/// A single receipt's state table. Equality of canonical JSON values is equality of their bytes.
final class PackedReceiptRows {
  private final ClaimJson json;
  private final List<Tree> states;
  private int used;

  private PackedReceiptRows(ClaimJson json, List<Tree> states) {
    this.json = json;
    this.states = states;
  }

  /// Visit the before side first. Insertion order fixes both the IDs and the table order.
  static void write(Map<String, JsonValue> fields, ClaimJson json, List<HistoryRow> rows) {
    var ids = new LinkedHashMap<JsonValue, JsonInteger>();
    Function<State, JsonInteger> id =
        state -> ids.computeIfAbsent(json.packedState(state), _ -> integer(ids.size() + 1L));
    fields.put(
        "rows",
        array(
            rows,
            row ->
                new JsonArray(
                    List.of(
                        integer(row.at().x()),
                        integer(row.at().y()),
                        integer(row.at().z()),
                        row.before().map(id).orElse(integer(0)),
                        row.after().map(id).orElse(integer(0))))));
    fields.put("states", new JsonArray(List.copyOf(ids.keySet())));
  }

  /// Check uniqueness before expanding singleton units, which can differ at every use.
  static List<HistoryRow> read(Tree root, ClaimJson json) {
    var states = root.member("states").array();
    var distinct = new LinkedHashSet<JsonValue>();
    for (var state : states) {
      if (!distinct.add(state.value())) throw state.mismatch("duplicate receipt state");
    }
    var table = new PackedReceiptRows(json, states);
    var rows = root.member("rows").array().stream().map(table::row).toList();
    if (table.used != states.size()) throw root.member("states").mismatch("unused receipt state");
    return rows;
  }

  /// Construct the logical row only after resolving both states at the tuple's position.
  private HistoryRow row(Tree node) {
    var tuple = node.array();
    if (tuple.size() != 5) throw node.mismatch("expected x, y, z, before ID and after ID");
    var at = new Position(tuple.get(0).integer(), tuple.get(1).integer(), tuple.get(2).integer());
    return node.build(() -> new HistoryRow(at, state(tuple.get(3), at), state(tuple.get(4), at)));
  }

  /// At any point the used IDs must form a prefix of the table.
  private Optional<State> state(Tree node, Position at) {
    int id = (int) node.integerBetween(0, states.size());
    if (id == 0) return Optional.empty();
    if (id > used + 1) throw node.mismatch("receipt states must be in first-use order");
    if (id > used) used++;
    return Optional.of(json.readPackedState(states.get(id - 1), at));
  }
}

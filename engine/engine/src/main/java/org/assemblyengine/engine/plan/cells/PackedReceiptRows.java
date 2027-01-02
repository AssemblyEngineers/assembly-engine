package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.RecipeJson.array;
import static org.assemblyengine.engine.plan.cells.RecipeJson.integer;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.space.Position;

/// A single receipt's state table.
final class PackedReceiptRows {
  private final ClaimJson json;
  private final PackedTable.Reader states;

  private PackedReceiptRows(ClaimJson json, Tree states) {
    this.json = json;
    this.states = new PackedTable.Reader(states);
  }

  /// Visit the before side first. Insertion order fixes both the IDs and the table order.
  static void write(Map<String, JsonValue> fields, ClaimJson json, List<HistoryRow> rows) {
    var ids = new PackedTable.Writer();
    Function<State, JsonInteger> id = state -> ids.id(json.packedState(state));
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
    fields.put("states", ids.entries());
  }

  /// Check uniqueness before expanding singleton units, which can differ at every use.
  static List<HistoryRow> read(Tree root, ClaimJson json) {
    var table = new PackedReceiptRows(json, root.member("states"));
    var rows = root.member("rows").array().stream().map(table::row).toList();
    table.states.finish();
    return rows;
  }

  /// Construct the logical row only after resolving both states at the tuple's position.
  private HistoryRow row(Tree node) {
    var tuple = node.array();
    if (tuple.size() != 5) throw node.mismatch("expected x, y, z, before ID and after ID");
    var at = new Position(tuple.get(0).integer(), tuple.get(1).integer(), tuple.get(2).integer());
    return node.build(() ->
        new HistoryRow(
            at,
            states.state(json, tuple.get(3).integer(), at),
            states.state(json, tuple.get(4).integer(), at)));
  }
}

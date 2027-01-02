package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.RecipeJson.array;
import static org.assemblyengine.engine.plan.cells.RecipeJson.integer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.space.Position;

/// A single receipt's state table.
final class PackedReceiptRows {
  private final BiFunction<Tree, Position, State> decode;
  private final PackedTable.Reader states;
  private final List<State> templates = new ArrayList<>();

  private PackedReceiptRows(BiFunction<Tree, Position, State> decode, Tree states) {
    this.decode = decode;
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
  static List<HistoryRow> read(Tree root, BiFunction<Tree, Position, State> decode) {
    var table = new PackedReceiptRows(decode, root.member("states"));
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
        new HistoryRow(at, state(tuple.get(3).integer(), at), state(tuple.get(4).integer(), at)));
  }

  /// First-use order makes the decoded entries a dense prefix. Even a reused entry goes through
  /// HistoryRow so that sources, unit membership and supports are checked at this cell.
  private Optional<State> state(long id, Position at) {
    if (id == 0) return Optional.empty();
    var entry = states.entry(id);
    if (id <= templates.size()) return Optional.of(expand(templates.get((int) id - 1), at));
    var first = decode.apply(entry, at);
    templates.add(first);
    return Optional.of(first);
  }

  /// Only a null unit can decode to a singleton. Changing its position leaves the setters,
  /// declarations and composed result checked by the decoder independent of the row.
  private static State expand(State template, Position at) {
    if (template.claims().stream().noneMatch(claim -> claim.unit().size() == 1)) return template;
    var claims =
        template.claims().stream()
            .map(claim ->
                claim.unit().size() == 1
                    ? new Contribution(
                        claim.setter(),
                        List.of(at),
                        claim.supports(),
                        claim.source(),
                        claim.place(),
                        claim.conditions())
                    : claim)
            .toList();
    return new State(
        template.original(), claims, template.result(), template.legacy(), template.refresh());
  }
}

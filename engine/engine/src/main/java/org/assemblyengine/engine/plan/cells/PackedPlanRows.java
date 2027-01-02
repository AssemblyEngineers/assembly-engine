package org.assemblyengine.engine.plan.cells;

import static java.nio.charset.StandardCharsets.US_ASCII;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.space.Position;

/// Keep the two tables in memory, but never build a JSON tree for all the position tuples.
final class PackedPlanRows {
  private final JsonObject fields;
  private final byte[] bytes;
  private final int start;
  private final int length;

  /// The tuple range is a complete array within the checked document.
  private PackedPlanRows(JsonObject fields, byte[] bytes, int start, int length) {
    this.fields = fields;
    this.bytes = bytes;
    this.start = start;
    this.length = length;
  }

  JsonObject fields() {
    return fields;
  }

  /// Assign state IDs before then after, and comparison IDs independently.
  static byte[] write(Map<String, JsonValue> fields, ClaimJson json, List<PlanRow> rows) {
    var states = new PackedTable.Writer();
    var comparisons = new PackedTable.Writer();
    var tuples = new StringBuilder("[");
    for (var row : rows) {
      if (tuples.length() > 1) tuples.append(',');
      tuples
          .append('[')
          .append(row.at().x())
          .append(',')
          .append(row.at().y())
          .append(',')
          .append(row.at().z())
          .append(',')
          .append(row.before().map(state -> states.id(json.packedState(state)).value()).orElse(0L))
          .append(',')
          .append(row.after().map(state -> states.id(json.packedState(state)).value()).orElse(0L))
          .append(',')
          .append(comparisons.id(json.comparison(row)).value())
          .append(']');
    }
    fields.put("states", states.entries());
    fields.put("comparisons", comparisons.entries());
    fields.put("rows", new JsonArray(List.of()));
    return document(fields, tuples.append(']').toString().getBytes(US_ASCII));
  }

  /// Use canonical member order and encoding for everything except the integer tuples.
  private static byte[] document(Map<String, JsonValue> fields, byte[] tuples) {
    var out = new ByteArrayOutputStream(tuples.length);
    out.write('{');
    for (var member : new JsonObject(fields).members().entrySet()) {
      if (out.size() > 1) out.write(',');
      out.writeBytes(CanonicalJson.write(new JsonString(member.getKey())));
      out.write(':');
      out.writeBytes(
          member.getKey().equals("rows") ? tuples : CanonicalJson.write(member.getValue()));
    }
    out.write('}');
    return out.toByteArray();
  }

  /// The state table follows the rows. Find the tuple range while checking the complete document.
  static PackedPlanRows read(byte[] bytes) {
    var fields = new LinkedHashMap<String, JsonValue>();
    int start = 0;
    int length = 0;
    try {
      var stream = CanonicalJson.stream(bytes);
      expect(stream, Token.START_OBJECT);
      while (stream.next() == Token.KEY) {
        String key = stream.string();
        if (key.equals("rows")) {
          expect(stream, Token.START_ARRAY);
          start = stream.offset() - 1;
          var tuple = new long[6];
          for (var token = stream.next(); token != Token.END_ARRAY; token = stream.next()) {
            readTuple(stream, token, tuple);
          }
          length = stream.offset() - start;
          fields.put(key, new JsonArray(List.of()));
        } else {
          stream.next();
          fields.put(key, stream.value());
        }
      }
      expect(stream, Token.END);
      return new PackedPlanRows(new JsonObject(fields), bytes, start, length);
    } catch (NotCanonical e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
  }

  /// Expand each use at its own position. A proposal may be a later read, but only the logical row
  /// and its preceding changes can establish whether a recorded source is required.
  List<PlanRow> rows(Tree root, ClaimJson json) {
    var states = new PackedTable.Reader(root.member("states"));
    var comparisons = new PackedTable.Reader(root.member("comparisons"));
    var rows = new ArrayList<PlanRow>();
    try {
      var stream = CanonicalJson.stream(bytes, start, length);
      expect(stream, Token.START_ARRAY);
      var tuple = new long[6];
      for (var token = stream.next(); token != Token.END_ARRAY; token = stream.next()) {
        readTuple(stream, token, tuple);
        var at = new Position(tuple[0], tuple[1], tuple[2]);
        rows.add(json.readComparison(comparisons.entry(tuple[5]), at, states, tuple[3], tuple[4]));
      }
      expect(stream, Token.END);
    } catch (NotCanonical e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
    states.finish();
    comparisons.finish();
    return rows;
  }

  /// Reuse the same six slots for every tuple in a pass.
  private static void readTuple(CanonicalStream stream, Token token, long[] tuple)
      throws NotCanonical {
    if (token != Token.START_ARRAY) throw new IllegalArgumentException("Expected a plan tuple.");
    for (int i = 0; i < tuple.length; i++) {
      expect(stream, Token.INTEGER);
      tuple[i] = stream.integer();
    }
    expect(stream, Token.END_ARRAY);
  }

  private static void expect(CanonicalStream stream, Token token) throws NotCanonical {
    if (stream.next() != token)
      throw new IllegalArgumentException("Expected " + token + " in claims.json");
  }
}

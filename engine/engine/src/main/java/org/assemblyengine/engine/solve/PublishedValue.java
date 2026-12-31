package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.plan.element.DataFingerprints;
import org.assemblyengine.extension.api.ValueDeclarations.Publication;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.extension.api.space.Position;

/// One checked projection. Oversized sets keep the measured size without retaining the cells.
public final class PublishedValue {
  private final Publication declaration;
  private final JsonValue value;
  private final long size;

  /// The marker replaces the complete value before it enters the solved record.
  private PublishedValue(Publication declaration, JsonValue value, long size) {
    this.declaration = declaration;
    this.size = size;
    this.value =
        unavailable()
            ? new JsonArray(
                List.of(
                    new JsonString("unavailable"),
                    new JsonInteger(size),
                    new JsonInteger(declaration.limit())))
            : value;
  }

  /// The sign counts toward the byte limit.
  public static PublishedValue integer(Publication declaration, long number) {
    if (declaration.key().type() != ValueKey.Type.INTEGER) throw ValueCodec.invalid();
    var value = new JsonInteger(number);
    return new PublishedValue(declaration, value, CanonicalJson.write(value).length);
  }

  /// Count all triples even after the limit is reached. Check the full set for duplicates.
  public static PublishedValue positions(Publication declaration, List<Position> positions) {
    if (declaration.key().type() != ValueKey.Type.POSITIONS) throw ValueCodec.invalid();
    var rows = new ArrayList<JsonValue>();
    long size = positions.isEmpty() ? 2 : 1;
    Position previous = null;
    for (var position : positions.stream().sorted().toList()) {
      if (position.equals(previous)) throw ValueCodec.invalid();
      previous = position;
      var row =
          new JsonArray(
              List.of(
                  new JsonInteger(position.x()),
                  new JsonInteger(position.y()),
                  new JsonInteger(position.z())));
      size += 1L + CanonicalJson.write(row).length;
      if (size <= declaration.limit()) rows.add(row);
    }
    return new PublishedValue(declaration, new JsonArray(rows), size);
  }

  /// The owning slot and exact value identity.
  public Publication declaration() {
    return declaration;
  }

  /// The measured byte count before any oversize marker.
  public long size() {
    return size;
  }

  /// Whether the producer supplied more bytes than it declared.
  public boolean unavailable() {
    return size > declaration.limit();
  }

  /// The checked value or its oversize marker.
  public JsonValue value() {
    return value;
  }

  /// The canonical projection excludes unrelated publications and the opaque payload.
  public JsonArray projection() {
    var key = ValueCodec.key(declaration.key()).elements();
    return new JsonArray(
        List.of(
            key.getFirst(),
            key.get(1),
            key.getLast(),
            key.get(2),
            new JsonInteger(declaration.limit()),
            value));
  }

  /// The digest a reader retains for a known answer.
  public Fingerprint fingerprint() {
    return DataFingerprints.of(CanonicalJson.write(projection()));
  }

  /// Validate the stored order, declaration and exact bytes before returning the projection.
  public static PublishedValue read(Publication declaration, JsonValue projection) {
    var row = ValueCodec.array(projection);
    if (row.size() != 6) throw ValueCodec.invalid();
    var value = row.getLast();
    PublishedValue checked;
    if (value instanceof JsonArray marker
        && !marker.elements().isEmpty()
        && marker.elements().getFirst().equals(new JsonString("unavailable"))) {
      var parts = marker.elements();
      if (parts.size() != 3) throw ValueCodec.invalid();
      long size = ((JsonInteger) parts.get(1)).value();
      if (size <= declaration.limit()) throw ValueCodec.invalid();
      checked = new PublishedValue(declaration, marker, size);
    } else if (declaration.key().type() == ValueKey.Type.INTEGER) {
      checked = integer(declaration, ((JsonInteger) value).value());
    } else {
      var rows = ValueCodec.array(value);
      if (rows.size() > declaration.limit() / 8) throw ValueCodec.invalid();
      checked = positions(declaration, rows.stream().map(PublishedValue::position).toList());
    }
    if (!checked.projection().equals(projection)) throw ValueCodec.invalid();
    return checked;
  }

  /// A triple in coordinate order.
  public static Position position(JsonValue value) {
    var row = ValueCodec.array(value);
    if (row.size() != 3) throw ValueCodec.invalid();
    return new Position(
        ((JsonInteger) row.getFirst()).value(),
        ((JsonInteger) row.get(1)).value(),
        ((JsonInteger) row.getLast()).value());
  }
}

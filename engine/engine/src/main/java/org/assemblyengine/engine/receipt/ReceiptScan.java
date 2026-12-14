package org.assemblyengine.engine.receipt;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.sync.protocol.Position;

/// Reads the bytes of a `receipt.json` as canonical JSON without building a value for `supports`,
/// which holds up to a position for each cell of the receipt's request, so the memory of reading a
/// receipt follows no count of them. Each position is given to a visitor as it is read and none is
/// kept by the scan.
final class ReceiptScan {
  private static final String SUPPORTS = "supports";
  private static final String NOT_A_POSITION = "must be a position of three integers";
  private static final int AXES = 3;

  private ReceiptScan() {}

  /// What a scan found.
  ///
  /// @param value the receipt as a value, in which a `supports` array that the scan streamed is an
  ///   empty array, since its positions went to the visitor
  /// @param supports what the scan did with the receipt's `supports`
  record Scanned(JsonValue value, SupportsScan supports) {}

  /// What a scan did with the receipt's `supports`.
  sealed interface SupportsScan permits SupportsScan.Inline, SupportsScan.Streamed {
    /// The scan kept the member in `value`: the receipt has none, or it is not an array, which the
    /// schema refuses.
    record Inline() implements SupportsScan {}

    /// The scan gave the member's positions to the visitor, so `value` holds an empty array in its
    /// place.
    ///
    /// @param broken the rule the member breaks, if it breaks one of the schema's other than that
    ///   it holds no position twice
    /// @param unordered whether the member has a position that is not after the one before it, in
    ///   ascending order of y, then of z, then of x: the positions of an apply receipt are in that
    ///   order, which shows that none is held twice, and a receipt that is not in it needs another
    ///   check for that
    record Streamed(Optional<String> broken, boolean unordered) implements SupportsScan {}
  }

  /// Reads the bytes, which must be canonical JSON. The positions of a top-level `supports` array
  /// are given to the visitor in order, whatever else the receipt holds, and the scan keeps none of
  /// them.
  ///
  /// @throws Abort when the bytes are not canonical JSON
  static Scanned scan(byte[] bytes, Consumer<Position> visitor, ReceiptReading.Context context) {
    if (bytes.length == 0 || bytes[0] != '{') {
      return new Scanned(read(bytes, context), new SupportsScan.Inline());
    }

    try {
      CanonicalStream stream = CanonicalJson.stream(bytes);
      stream.next();
      var members = new LinkedHashMap<String, JsonValue>();
      SupportsScan supports = new SupportsScan.Inline();

      for (Token token = stream.next(); token != Token.END_OBJECT; token = stream.next()) {
        String key = stream.string();
        if (stream.next() == Token.START_ARRAY && key.equals(SUPPORTS)) {
          supports = supports(stream, visitor);
          members.put(key, new JsonArray(List.of()));
        } else {
          members.put(key, stream.value());
        }
      }

      while (stream.next() != Token.END) {
        // Each token is checked as it is read, and none is kept.
      }

      return new Scanned(new JsonObject(members), supports);
    } catch (CanonicalStream.NotCanonical _) {
      throw notCanonical(context);
    }
  }

  /// The value of bytes that are not an object, for the schema to refuse.
  private static JsonValue read(byte[] bytes, ReceiptReading.Context context) {
    return switch (CanonicalJson.read(bytes)) {
      case ReadResult.Refused _ -> throw notCanonical(context);
      case ReadResult.Accepted accepted -> accepted.value();
    };
  }

  private static Abort notCanonical(ReceiptReading.Context context) {
    return context.abort(Cause.NOT_CANONICAL, ReceiptFiles.RECEIPT + " is not canonical JSON");
  }

  /// Reads the elements of the `supports` array whose opening the stream just gave, to its end.
  /// Each must be a position of three integers; the first that is not breaks a rule, and the rest
  /// is read only to its end, so that bytes that are not canonical are found wherever they are.
  private static SupportsScan.Streamed supports(CanonicalStream stream, Consumer<Position> visitor)
      throws CanonicalStream.NotCanonical {
    String broken = null;
    boolean unordered = false;
    int elements = 0;
    // The containers open inside the array: 1 within an element, 0 between elements.
    int depth = 0;
    int axes = 0;
    var at = new long[AXES];
    Position previous = null;

    for (Token token = stream.next();
        token != Token.END_ARRAY || depth > 0;
        token = stream.next()) {
      switch (token) {
        case START_ARRAY -> {
          depth++;
          axes = depth == 1 ? 0 : axes;
          broken = depth > 1 && broken == null ? NOT_A_POSITION : broken;
        }
        case START_OBJECT -> {
          depth++;
          broken = broken == null ? NOT_A_POSITION : broken;
        }
        case END_OBJECT -> depth--;
        case INTEGER -> {
          if (broken == null && depth == 1 && axes < AXES) {
            at[axes] = stream.integer();
            axes++;
          } else if (broken == null) {
            broken = NOT_A_POSITION;
          }
        }
        case END_ARRAY -> {
          depth--;
          if (depth == 0 && broken == null && axes != AXES) {
            broken = NOT_A_POSITION;
          } else if (depth == 0 && broken == null) {
            var position = new Position(at[0], at[1], at[2]);
            unordered |= previous != null && !ascends(previous, position);
            previous = position;
            elements++;
            visitor.accept(position);
          }
        }
        case KEY -> {}
        case STRING, TRUE, FALSE, NULL, END -> broken = broken == null ? NOT_A_POSITION : broken;
      }
    }

    if (broken == null && elements == 0) {
      broken = "must hold at least 1 elements";
    }

    return new SupportsScan.Streamed(Optional.ofNullable(broken), unordered);
  }

  /// Whether `next` comes after `previous` in ascending order of y, then of z, then of x.
  static boolean ascends(Position previous, Position next) {
    int byY = Long.compare(previous.y(), next.y());
    int byZ = Long.compare(previous.z(), next.z());
    int byX = Long.compare(previous.x(), next.x());
    return byY != 0 ? byY < 0 : byZ != 0 ? byZ < 0 : byX < 0;
  }
}

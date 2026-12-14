package org.assemblyengine.serve;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.jspecify.annotations.Nullable;

/// Transfers one logical value as bounded, independently encoded events.
final class ControlTransfer {
  private static final int TEXT_FRAGMENT = 65536;

  private ControlTransfer() {}

  static int fragmentEnd(int length, int start) {
    return start + Math.min(TEXT_FRAGMENT, length - start);
  }

  /// Assigns identities for one pipe and emits each transfer in order.
  static final class Writer {
    private final OutputStream output;
    private long identity;
    private long ordinal;

    Writer(OutputStream output) {
      this.output = output;
    }

    /// Writes all pieces before the completion marker.
    void write(JsonObject value) throws IOException {
      ordinal = 0;
      value(value);
      envelope(
          Map.of(
              "count",
              new JsonInteger(ordinal),
              "id",
              new JsonInteger(identity),
              "version",
              new JsonInteger(1)));
      if (identity == Long.MAX_VALUE) {
        throw new IOException("control transfer identities exhausted");
      }
      identity++;
    }

    /// Visits the value without serializing its complete representation.
    private void value(JsonValue value) throws IOException {
      switch (value) {
        case JsonObject object -> {
          event("object", null);
          for (var member : object.members().entrySet()) {
            text("key", member.getKey());
            value(member.getValue());
          }
          event("end", null);
        }
        case JsonArray array -> {
          event("array", null);
          for (JsonValue element : array.elements()) {
            value(element);
          }
          event("end", null);
        }
        case JsonString string -> text("string", string.value());
        case JsonInteger _, JsonBoolean _, JsonNull _ -> event("scalar", value);
      }
    }

    /// Splits text without separating a surrogate pair.
    private void text(String kind, String text) throws IOException {
      event(kind, null);
      for (int start = 0; start < text.length(); ) {
        int end = fragmentEnd(text.length(), start);
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
          end--;
        }
        event("text", new JsonString(text.substring(start, end)));
        start = end;
      }
      event("end", null);
    }

    /// Encodes one event with its transfer position.
    private void event(String type, @Nullable JsonValue data) throws IOException {
      var members = new LinkedHashMap<String, JsonValue>();
      members.put("version", new JsonInteger(1));
      members.put("id", new JsonInteger(identity));
      members.put("ordinal", new JsonInteger(ordinal));
      members.put("event", new JsonString(type));
      if (data != null) {
        members.put("data", data);
      }
      envelope(members);
      if (ordinal == Long.MAX_VALUE) {
        throw new IOException("control transfer has too many pieces");
      }
      ordinal++;
    }

    /// Enforces the limit on encoded bytes, including metadata.
    private void envelope(Map<String, JsonValue> members) throws IOException {
      byte[] body = CanonicalJson.write(new JsonObject(members));
      if (body.length > Frames.CONTROL_LIMIT) {
        throw new IOException("control envelope exceeds its limit");
      }
      Frames.writeControlBody(output, body);
    }
  }

  /// Reconstructs privately until the matching completion arrives.
  static JsonObject read(InputStream input, JsonObject first) throws IOException {
    return read(input, first, IntUnaryOperator.identity());
  }

  /// Reconstructs with the supplied current scalar length for representability checks.
  static JsonObject read(InputStream input, JsonObject first, IntUnaryOperator currentLength)
      throws IOException {
    var candidate = new Candidate(currentLength);
    JsonObject envelope = first;
    long identity = integer(envelope, "id");
    long ordinal = 0;
    while (true) {
      if (integer(envelope, "version") != 1
          || integer(envelope, "id") != identity
          || identity < 0) {
        throw invalid();
      }
      if (envelope.members().containsKey("count")) {
        if (envelope.members().size() != 3
            || ordinal == 0
            || integer(envelope, "count") != ordinal) {
          throw invalid();
        }
        return candidate.complete();
      }
      if (integer(envelope, "ordinal") != ordinal || ordinal == Long.MAX_VALUE) {
        throw invalid();
      }
      JsonValue event = envelope.members().get("event");
      JsonValue data = envelope.members().get("data");
      if (!(event instanceof JsonString type)
          || envelope.members().size() != (data == null ? 4 : 5)) {
        throw invalid();
      }
      candidate.accept(type.value(), data);
      ordinal++;
      envelope = Frames.nextControlBody(input);
    }
  }

  /// Reads a required integer envelope field.
  private static long integer(JsonObject object, String key) throws IOException {
    if (object.members().get(key) instanceof JsonInteger number) {
      return number.value();
    }
    throw invalid();
  }

  private static IOException invalid() {
    return new IOException("invalid control transfer");
  }

  /// A valid scalar exceeds the length a Java string can represent.
  static final class ScalarTooLarge extends IOException {
    private static final long serialVersionUID = 1L;

    ScalarTooLarge() {
      super("control scalar cannot be represented");
    }
  }

  /// Checks representability separately from the validity of the transfer.
  static void checkScalarLength(int current, int addition) throws ScalarTooLarge {
    if ((long) current + addition > Integer.MAX_VALUE) {
      throw new ScalarTooLarge();
    }
  }

  /// A value currently under construction.
  private static final class Container {
    private final String type;
    private final ArrayList<JsonValue> elements = new ArrayList<>();
    private final Map<String, JsonValue> members = new LinkedHashMap<>();
    private @Nullable String key;
    private final StringBuilder text = new StringBuilder();

    Container(String type) {
      this.type = type;
    }
  }

  /// Holds an unpublished value and its incomplete components.
  private static final class Candidate {
    private final ArrayDeque<Container> stack = new ArrayDeque<>();
    private final IntUnaryOperator currentLength;
    private @Nullable JsonValue root;

    Candidate(IntUnaryOperator currentLength) {
      this.currentLength = currentLength;
    }

    /// Applies one validated event to the candidate.
    void accept(String type, @Nullable JsonValue data) throws IOException {
      switch (type) {
        case "object", "array", "string", "key" -> {
          if (data != null || stack.size() >= JsonValue.MAX_DEPTH * 2 + 2) throw invalid();
          stack.push(new Container(type));
        }
        case "text" -> {
          if (!(data instanceof JsonString text)
              || stack.isEmpty()
              || !(stack.peek().type.equals("string") || stack.peek().type.equals("key")))
            throw invalid();
          checkScalarLength(
              currentLength.applyAsInt(stack.peek().text.length()), text.value().length());
          stack.peek().text.append(text.value());
        }
        case "scalar" -> {
          if (data == null
              || data instanceof JsonObject
              || data instanceof JsonArray
              || data instanceof JsonString) throw invalid();
          add(data);
        }
        case "end" -> {
          if (data != null || stack.isEmpty()) throw invalid();
          Container top = stack.pop();
          try {
            switch (top.type) {
              case "key" -> {
                if (stack.isEmpty()
                    || !stack.peek().type.equals("object")
                    || stack.peek().key != null) throw invalid();
                stack.peek().key = top.text.toString();
              }
              case "string" -> add(new JsonString(top.text.toString()));
              case "array" -> add(new JsonArray(top.elements));
              case "object" -> {
                if (top.key != null) throw invalid();
                add(new JsonObject(top.members));
              }
              default -> throw invalid();
            }
          } catch (IllegalArgumentException failure) {
            throw invalid();
          }
        }
        default -> throw invalid();
      }
    }

    /// Attaches a complete value to its parent or the root.
    private void add(JsonValue value) throws IOException {
      if (stack.isEmpty()) {
        if (root != null) throw invalid();
        root = value;
      } else {
        Container parent = stack.peek();
        if (parent.type.equals("array")) {
          parent.elements.add(value);
        } else if (parent.type.equals("object") && parent.key != null) {
          if (parent.members.putIfAbsent(parent.key, value) != null) throw invalid();
          parent.key = null;
        } else {
          throw invalid();
        }
      }
    }

    JsonObject complete() throws IOException {
      if (!stack.isEmpty() || !(root instanceof JsonObject object)) throw invalid();
      return object;
    }
  }
}

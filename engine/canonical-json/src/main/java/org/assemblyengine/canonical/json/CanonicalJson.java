package org.assemblyengine.canonical.json;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/// The writer and the reader of canonical JSON.
///
/// The writer produces the one byte string a value has. The reader accepts a byte string exactly
/// when it is that byte string, by decoding strictly, writing the value back and comparing the
/// bytes, so it never repairs its input. [CanonicalStream] lists the rules of the canonical form.
public final class CanonicalJson {
  private static final HexFormat HEX = HexFormat.of();
  private static final int DECODE_CHARS = 8192;

  private CanonicalJson() {}

  /// The canonical bytes of a value: UTF-8 with no whitespace, object members in code point order
  /// of their keys, and integers in plain decimal.
  ///
  /// A [JsonValue] holds only values, so there is nothing for the writer to refuse: a lone
  /// surrogate, or a nesting that is too deep, is refused when the value is built.
  public static byte[] write(JsonValue value) {
    var out = new StringBuilder();
    write(value, out, Integer.MAX_VALUE);
    return out.toString().getBytes(StandardCharsets.UTF_8);
  }

  /// The canonical bytes of a value when there are at most `limit` of them, else empty. Writing
  /// stops once they are too many, so the memory it takes follows the limit and not the value, and
  /// a value too large for any array gets an answer too.
  public static Optional<byte[]> writeWithin(JsonValue value, int limit) {
    var out = new StringBuilder();
    write(value, out, limit);
    // A char is at least one byte, so this many chars need no encoding to be too many.
    if (out.length() > limit) {
      return Optional.empty();
    }
    byte[] bytes = out.toString().getBytes(StandardCharsets.UTF_8);
    return bytes.length > limit ? Optional.empty() : Optional.of(bytes);
  }

  /// Reads bytes that a format requires to be canonical JSON, accepting them exactly when they are
  /// the canonical bytes of a value.
  public static ReadResult read(byte[] bytes) {
    ReadResult read = readValue(bytes);
    if (!(read instanceof ReadResult.Accepted accepted)) {
      return read;
    }

    // The parser takes any layout and any escape, so only this comparison makes the reader strict.
    int differs = Arrays.mismatch(write(accepted.value()), bytes);
    if (differs >= 0) {
      return new ReadResult.Refused(
          "the bytes are not the canonical bytes of their value, they first differ at byte "
              + differs);
    }
    return accepted;
  }

  /// Opens bytes that a format requires to be canonical JSON for reading one token at a time, so
  /// that a document too large to hold as a value can be checked and read part by part. It refuses
  /// bytes that are not well-formed UTF-8 here, and the rest of what [#read] refuses as the tokens
  /// come. Memory does not grow with the size of the document.
  ///
  /// @throws CanonicalStream.NotCanonical when the bytes are not well-formed UTF-8
  public static CanonicalStream stream(byte[] bytes) throws CanonicalStream.NotCanonical {
    return stream(bytes, 0, bytes.length);
  }

  /// Reads one canonical JSON value confined to a byte range inside a larger frame.
  public static CanonicalStream stream(byte[] bytes, int offset, int length)
      throws CanonicalStream.NotCanonical {
    CharsetDecoder decoder = Utf8.decoder();
    ByteBuffer in = ByteBuffer.wrap(bytes, offset, length);
    CharBuffer out = CharBuffer.allocate(DECODE_CHARS);

    CoderResult result;
    do {
      out.clear();
      result = decoder.decode(in, out, true);
      if (result.isError()) {
        throw new CanonicalStream.NotCanonical(
            "the bytes are not well-formed UTF-8 (" + result + ")");
      }
    } while (result.isOverflow());

    return new CanonicalStream(bytes, offset, offset + length);
  }

  /// Reads bytes that a format accepts in any layout, such as a file a person edits by hand:
  /// well-formed UTF-8 that is a JSON text (RFC 8259) and a value of [JsonValue]: an integer has no
  /// fraction or exponent. It does not ask for canonical bytes, so whitespace, key order and a
  /// final newline are free.
  public static ReadResult readValue(byte[] bytes) {
    return readValue(bytes, ignored -> {});
  }

  /// Also reports the enclosing top-level member when a duplicate key prevents reading an object. A
  /// format can identify its own fields without interpreting the wording of a refusal.
  public static ReadResult readValue(byte[] bytes, Consumer<String> duplicateMember) {
    String text;
    try {
      text = Utf8.decode(bytes);
    } catch (CharacterCodingException e) {
      return new ReadResult.Refused("the bytes are not well-formed UTF-8 (" + e.getMessage() + ")");
    }

    try {
      return new ReadResult.Accepted(new Parser(text, duplicateMember).document());
    } catch (Parser.Refusal e) {
      return new ReadResult.Refused(e.reason());
    }
  }

  /// Appends the canonical form of a value, leaving off the rest of it once the output is longer
  /// than `limit` chars. This module is built for Java 17, which has no pattern matching in switch,
  /// so the sealed kinds are taken apart with instanceof.
  private static void write(JsonValue value, StringBuilder out, int limit) {
    if (value instanceof JsonNull) {
      out.append("null");
    } else if (value instanceof JsonBoolean bool) {
      out.append(bool == JsonBoolean.TRUE ? "true" : "false");
    } else if (value instanceof JsonInteger integer) {
      out.append(integer.value());
    } else if (value instanceof JsonString string) {
      writeString(string.value(), out, limit);
    } else if (value instanceof JsonArray array) {
      writeArray(array, out, limit);
    } else if (value instanceof JsonObject object) {
      writeObject(object, out, limit);
    } else {
      throw new IllegalStateException("the writer has no case for " + value.getClass().getName());
    }
  }

  /// Appends an array: its elements in their order, separated by commas.
  private static void writeArray(JsonArray array, StringBuilder out, int limit) {
    out.append('[');
    String separator = "";
    for (JsonValue element : array.elements()) {
      if (out.length() > limit) {
        return;
      }
      out.append(separator);
      write(element, out, limit);
      separator = ",";
    }
    out.append(']');
  }

  /// Appends an object. The members are already in code point order of their keys, as an object
  /// keeps them.
  private static void writeObject(JsonObject object, StringBuilder out, int limit) {
    out.append('{');
    String separator = "";
    for (Map.Entry<String, JsonValue> member : object.members().entrySet()) {
      if (out.length() > limit) {
        return;
      }
      out.append(separator);
      writeString(member.getKey(), out, limit);
      out.append(':');
      write(member.getValue(), out, limit);
      separator = ",";
    }
    out.append('}');
  }

  /// Appends a string with the escapes the canonical form uses: the quotation mark, the reverse
  /// solidus and the code points below U+0020. Every other char is written as it is: a string holds
  /// no lone surrogate, so a surrogate pair passes through and encodes as one UTF-8 sequence.
  private static void writeString(String text, StringBuilder out, int limit) {
    out.append('"');
    for (int i = 0; i < text.length() && out.length() <= limit; i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\b' -> out.append("\\b");
        case '\t' -> out.append("\\t");
        case '\n' -> out.append("\\n");
        case '\f' -> out.append("\\f");
        case '\r' -> out.append("\\r");
        default -> {
          if (c < ' ') {
            out.append("\\u00").append(HEX.toHexDigits((byte) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }
}

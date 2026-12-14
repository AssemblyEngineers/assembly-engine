package org.assemblyengine.serve;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;
import java.util.function.IntUnaryOperator;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// The frames of the pipe between the front and a child process.
///
/// A frame is a line naming its kind, a line giving the length of its body, an empty line and the
/// body, each line ending in CRLF. A `message` frame carries a message of the client's, or one for
/// the client, byte for byte. A `control` frame carries a canonical JSON object that the two
/// processes tell each other and that never reaches the client.
final class Frames {
  private static final String MESSAGE = "message";
  private static final String CONTROL = "control";
  private static final String KIND = "Ae-Frame: ";
  private static final String LENGTH = "Content-Length: ";
  private static final byte[] ID = "{\"id\":".getBytes(StandardCharsets.UTF_8);
  // The longest id the front reads from a response it skips. A child writes ids the client chose,
  // and no client is answered with an id this long.
  private static final int LONGEST_ID = 1 << 20;
  private static final int LONGEST_LINE = 64;
  static final int CONTROL_LIMIT = 1 << 20;

  private Frames() {}

  /// A frame read from a pipe.
  sealed interface Frame permits Message, Control, Oversized {}

  /// A message, its body as it was written.
  static final class Message implements Frame {
    private final byte[] body;

    Message(byte[] body) {
      this.body = body;
    }

    /// The body, which the reader does not change.
    byte[] body() {
      return body;
    }
  }

  /// What one process tells the other.
  record Control(JsonObject value) implements Frame {}

  /// A response longer than the reader's limit, of which only the id was read.
  record Oversized(JsonValue id) implements Frame {}

  /// Writes a message frame and flushes it.
  static void writeMessage(OutputStream output, byte[] body) throws IOException {
    write(output, MESSAGE, body);
  }

  /// Writes a control frame and flushes it.
  static void writeControl(OutputStream output, JsonObject value) throws IOException {
    new ControlTransfer.Writer(output).write(value);
  }

  static void writeControlBody(OutputStream output, byte[] body) throws IOException {
    write(output, CONTROL, body);
  }

  /// Writes a frame of the kind and flushes it.
  private static void write(OutputStream output, String kind, byte[] body) throws IOException {
    String headers = KIND + kind + "\r\n" + LENGTH + body.length + "\r\n\r\n";
    output.write(headers.getBytes(StandardCharsets.US_ASCII));
    output.write(body);
    output.flush();
  }

  /// Reads the next frame, or empty when the pipe ends between frames. A message frame whose body
  /// is longer than `limit` and that starts as a response does, with its id, is skipped once its id
  /// is read. Anything else malformed is a failure of the process at the other end.
  static Optional<Frame> read(InputStream input, long limit) throws IOException {
    return read(input, limit, IntUnaryOperator.identity());
  }

  /// Reads with the supplied current scalar length for representability checks.
  static Optional<Frame> read(InputStream input, long limit, IntUnaryOperator currentLength)
      throws IOException {
    Optional<String> first = line(input);
    if (first.isEmpty()) {
      return Optional.empty();
    }
    String kind = header(first.orElseThrow(), KIND);
    long length = length(header(line(input).orElseThrow(Frames::ended), LENGTH));
    if (!line(input).orElseThrow(Frames::ended).isEmpty()) {
      throw new IOException("a frame's headers do not end with an empty line");
    }

    return Optional.of(
        switch (kind) {
          case CONTROL ->
              new Control(ControlTransfer.read(input, controlBody(input, length), currentLength));
          case MESSAGE -> length > limit ? large(input, length) : new Message(bytes(input, length));
          default -> throw new IOException("a frame names no kind this pipe carries: " + kind);
        });
  }

  /// Reads a message longer than the limit: a response is skipped once its id is read, and anything
  /// else is read whole, since only a response can be answered in its place.
  private static Frame large(InputStream input, long length) throws IOException {
    byte[] start = bytes(input, ID.length);
    if (!Arrays.equals(start, ID)) {
      byte[] rest = bytes(input, length - ID.length);
      byte[] body = Arrays.copyOf(start, Math.toIntExact(length));
      System.arraycopy(rest, 0, body, ID.length, rest.length);
      return new Message(body);
    }

    IdToken id = idToken(input);
    input.skipNBytes(length - ID.length - id.consumed());
    return switch (CanonicalJson.readValue(id.text().getBytes(StandardCharsets.UTF_8))) {
      case ReadResult.Accepted accepted -> new Oversized(accepted.value());
      case ReadResult.Refused refused ->
          throw new IOException("a response's id cannot be read: " + refused.reason());
    };
  }

  /// The text of an id and how many bytes reading it took from the pipe.
  private record IdToken(String text, int consumed) {}

  /// Reads the id that follows `{"id":` in a canonical response. A string ends at its closing
  /// quote; an integer or null ends at the comma after it, which is read too.
  private static IdToken idToken(InputStream input) throws IOException {
    var token = new ByteArrayOutputStream();
    int first = next(input);
    token.write(first);
    boolean escaped = false;
    while (token.size() <= LONGEST_ID) {
      int next = next(input);
      if (first != '"' && next == ',') {
        return new IdToken(token.toString(StandardCharsets.UTF_8), token.size() + 1);
      }
      token.write(next);
      if (first == '"' && next == '"' && !escaped) {
        return new IdToken(token.toString(StandardCharsets.UTF_8), token.size());
      }
      escaped = first == '"' && next == '\\' && !escaped;
    }
    throw new IOException("a response's id is longer than " + LONGEST_ID + " bytes");
  }

  /// The object a control frame holds.
  static JsonObject controlBody(InputStream input, long length) throws IOException {
    if (length > CONTROL_LIMIT) {
      throw new IOException("a control envelope exceeds its limit");
    }
    byte[] body = bytes(input, length);
    if (CanonicalJson.read(body) instanceof ReadResult.Accepted(JsonObject value)) {
      return value;
    }
    throw new IOException("a control frame does not hold a canonical JSON object");
  }

  /// Reads the next envelope in an unfinished transfer.
  static JsonObject nextControlBody(InputStream input) throws IOException {
    String kind = header(line(input).orElseThrow(Frames::ended), KIND);
    long length = length(header(line(input).orElseThrow(Frames::ended), LENGTH));
    if (!line(input).orElseThrow(Frames::ended).isEmpty() || !kind.equals(CONTROL)) {
      throw new IOException("a control transfer was interrupted");
    }
    return controlBody(input, length);
  }

  /// The value of a header line that must be the named header.
  private static String header(String line, String name) throws IOException {
    if (!line.startsWith(name)) {
      throw new IOException("a frame's header is not `" + name.strip() + "`");
    }
    return line.substring(name.length());
  }

  /// The length a header gives, in plain decimal digits.
  private static long length(String text) throws IOException {
    if (text.isEmpty() || text.length() > 18 || !text.chars().allMatch(c -> c >= '0' && c <= '9')) {
      throw new IOException("a frame's length is not a whole number");
    }
    return Long.parseLong(text);
  }

  /// Reads one header line without its CRLF, or empty at the end of the pipe before any byte.
  private static Optional<String> line(InputStream input) throws IOException {
    var line = new ByteArrayOutputStream();
    int next = input.read();
    if (next < 0) {
      return Optional.empty();
    }
    while (next != '\r') {
      if (line.size() == LONGEST_LINE || next == '\n') {
        throw new IOException("a frame's header line is malformed");
      }
      line.write(next);
      next = next(input);
    }
    if (next(input) != '\n') {
      throw new IOException("a frame's header line does not end in CRLF");
    }
    return Optional.of(line.toString(StandardCharsets.US_ASCII));
  }

  /// Reads exactly `length` bytes.
  private static byte[] bytes(InputStream input, long length) throws IOException {
    if (length > Integer.MAX_VALUE - 8) {
      throw new IOException("a frame is longer than this process can hold");
    }
    byte[] read = input.readNBytes((int) length);
    if (read.length != length) {
      throw ended();
    }
    return read;
  }

  /// Reads one byte inside a frame, where the end of the pipe is a failure.
  private static int next(InputStream input) throws IOException {
    int next = input.read();
    if (next < 0) {
      throw ended();
    }
    return next;
  }

  private static IOException ended() {
    return new EOFException("the pipe ended inside a frame");
  }
}

package org.assemblyengine.lsp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// Reads and writes LSP messages on injected byte streams.
final class LspTransport {
  private static final byte[] HEADER_END = "\r\n".getBytes(StandardCharsets.US_ASCII);
  // The longest body an array can hold. A longer declaration is a framing failure; a shorter one is
  // read as its bytes arrive, so a declaration alone allocates nothing.
  private static final int LONGEST_BODY = Integer.MAX_VALUE - 8;
  // The part of a body read at a time.
  private static final int CHUNK = 64 * 1024;

  private final InputStream input;
  private final OutputStream output;

  LspTransport(InputStream input, OutputStream output) {
    this.input = input;
    this.output = output;
  }

  /// Reads one framed message, or empty when the stream ends between messages.
  Optional<Message> read() throws IOException {
    return readFrame().map(body -> new Message(CanonicalJson.readValue(body)));
  }

  /// Reads the body of one framed message as it was sent, or empty when the stream ends between
  /// messages.
  Optional<byte[]> readFrame() throws IOException {
    Optional<Headers> headers = readHeaders();
    if (headers.isEmpty()) {
      return Optional.empty();
    }
    long length = headers.orElseThrow().contentLength();
    if (length > LONGEST_BODY) {
      throw new FramingException("Content-Length is larger than an array of this process holds");
    }
    return Optional.of(readBody((int) length));
  }

  /// Writes one canonical JSON message as an indivisible framed output.
  synchronized void write(JsonValue value) throws IOException {
    writeFrame(CanonicalJson.write(value));
  }

  /// Frames a body that is already canonical JSON and writes it as one indivisible output.
  synchronized void writeFrame(byte[] body) throws IOException {
    output.write("Content-Length: ".getBytes(StandardCharsets.US_ASCII));
    output.write(Integer.toString(body.length).getBytes(StandardCharsets.US_ASCII));
    output.write(HEADER_END);
    output.write(HEADER_END);
    output.write(body);
    output.flush();
  }

  /// Reads and validates headers, returning empty only at a clean message boundary.
  private Optional<Headers> readHeaders() throws IOException {
    Long contentLength = null;
    boolean contentTypeSeen = false;
    boolean anyHeader = false;

    while (true) {
      Optional<String> readLine = readHeaderLine();
      if (readLine.isEmpty() && !anyHeader) {
        return Optional.empty();
      }
      if (readLine.isEmpty()) {
        throw new FramingException("the stream ended before the header terminator");
      }
      String line = readLine.orElseThrow();
      if (line.isEmpty()) {
        if (contentLength == null) {
          throw new FramingException("the message has no Content-Length header");
        }
        return Optional.of(new Headers(contentLength));
      }

      anyHeader = true;
      int separator = line.indexOf(':');
      if (separator <= 0 || !isValidHeaderName(line.substring(0, separator))) {
        throw new FramingException("a header line has no field name and colon");
      }

      String name = line.substring(0, separator).toLowerCase(Locale.ROOT);
      String value = trimOptionalWhitespace(line.substring(separator + 1));
      if (name.equals("content-length")) {
        if (contentLength != null) {
          throw new FramingException("the message has more than one Content-Length header");
        }
        contentLength = parseContentLength(value);
      } else if (name.equals("content-type")) {
        if (contentTypeSeen) {
          throw new FramingException("the message has more than one Content-Type header");
        }
        contentTypeSeen = true;
        validateContentType(value);
      }
    }
  }

  /// Reads one ASCII header line, excluding its CRLF delimiter.
  private Optional<String> readHeaderLine() throws IOException {
    var line = new ByteArrayOutputStream();
    int next = input.read();
    if (next < 0) {
      return Optional.empty();
    }

    while (true) {
      if (next == '\r') {
        if (input.read() != '\n') {
          throw new FramingException("a header line does not end in CRLF");
        }
        return Optional.of(line.toString(StandardCharsets.US_ASCII));
      }
      if (next == '\n' || next > 0x7f || (next < 0x20 && next != '\t')) {
        throw new FramingException("headers must use ASCII with CRLF line endings");
      }
      line.write(next);
      next = input.read();
      if (next < 0) {
        throw new FramingException("the stream ended inside a header line");
      }
    }
  }

  /// Reads exactly the declared body length, handling streams that return short reads. The body
  /// grows as its bytes arrive, so a length declared and never sent allocates nothing.
  private byte[] readBody(int length) throws IOException {
    var body = new ByteArrayOutputStream(Math.min(length, CHUNK));
    byte[] chunk = new byte[CHUNK];
    while (body.size() < length) {
      int count = input.read(chunk, 0, Math.min(chunk.length, length - body.size()));
      if (count < 0) {
        throw new FramingException(
            "the stream ended after " + body.size() + " of " + length + " body bytes");
      }
      if (count == 0) {
        int next = input.read();
        if (next < 0) {
          throw new FramingException(
              "the stream ended after " + body.size() + " of " + length + " body bytes");
        }
        body.write(next);
      } else {
        body.write(chunk, 0, count);
      }
    }
    return body.toByteArray();
  }

  /// Parses a decimal byte length and refuses signs, non-digits and unrepresentable sizes.
  private static long parseContentLength(String value) throws FramingException {
    if (value.isEmpty()) {
      throw new FramingException("Content-Length must be a non-negative decimal integer");
    }
    for (int index = 0; index < value.length(); index++) {
      if (value.charAt(index) < '0' || value.charAt(index) > '9') {
        throw new FramingException("Content-Length must be a non-negative decimal integer");
      }
    }
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException exception) {
      throw new FramingException("Content-Length is too large for this process");
    }
  }

  /// Removes the optional spaces and tabs around a header value.
  private static String trimOptionalWhitespace(String value) {
    int start = 0;
    int end = value.length();
    while (start < end && (value.charAt(start) == ' ' || value.charAt(start) == '\t')) {
      start++;
    }
    while (end > start && (value.charAt(end - 1) == ' ' || value.charAt(end - 1) == '\t')) {
      end--;
    }
    return value.substring(start, end);
  }

  /// Checks that a field name uses the ASCII token characters allowed by HTTP framing.
  private static boolean isValidHeaderName(String name) {
    for (int index = 0; index < name.length(); index++) {
      char character = name.charAt(index);
      if (!(character >= 'a' && character <= 'z')
          && !(character >= 'A' && character <= 'Z')
          && !(character >= '0' && character <= '9')
          && "!#$%&'*+-.^_`|~".indexOf(character) < 0) {
        return false;
      }
    }
    return true;
  }

  /// Accepts the LSP JSON-RPC media type with UTF-8 or its legacy charset spelling.
  private static void validateContentType(String value) throws FramingException {
    String[] parts = value.toLowerCase(Locale.ROOT).split(";", -1);
    if (!parts[0].trim().equals("application/vscode-jsonrpc")) {
      throw new FramingException("Content-Type must be application/vscode-jsonrpc");
    }
    boolean charsetSeen = false;
    for (int index = 1; index < parts.length; index++) {
      String parameter = parts[index].trim();
      int separator = parameter.indexOf('=');
      if (separator <= 0 || separator == parameter.length() - 1) {
        throw new FramingException("Content-Type has a malformed parameter");
      }
      if (parameter.substring(0, separator).trim().equals("charset")) {
        if (charsetSeen) {
          throw new FramingException("Content-Type has more than one charset parameter");
        }
        charsetSeen = true;
        String charset =
            parameter.substring(separator + 1).trim().replace(" ", "").replace("\t", "");
        if (!charset.equals("utf-8") && !charset.equals("utf8")) {
          throw new FramingException("Content-Type charset must be UTF-8");
        }
      }
    }
  }

  /// A complete message whose JSON body was accepted or refused by the canonical JSON reader.
  record Message(ReadResult body) {}

  /// The framing data needed to read a complete body.
  private record Headers(long contentLength) {}

  /// A malformed or incomplete LSP byte frame.
  static final class FramingException extends IOException {
    private static final long serialVersionUID = 1L;

    FramingException(String message) {
      super(message);
    }
  }
}

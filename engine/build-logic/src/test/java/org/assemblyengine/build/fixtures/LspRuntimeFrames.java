package org.assemblyengine.build.fixtures;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;

/// Reads the byte-framed messages emitted by a language server process.
///
/// This is deliberately not the server's own `LspTransport`: the replay is the oracle for the
/// server's framing, so it parses the bytes with a separate implementation, and a framing defect
/// shared with the server's reader cannot hide behind the same code.
final class LspRuntimeFrames {
  private static final int MAX_HEADER = 8192;
  private static final int MAX_BODY = 16 * 1024 * 1024;

  private LspRuntimeFrames() {}

  /// Reads one complete UTF-8 body, or an empty result at a clean stream boundary.
  static Optional<String> read(InputStream input) throws IOException {
    var header = new ByteArrayOutputStream();
    int matched = 0;
    byte[] end = {'\r', '\n', '\r', '\n'};
    while (matched < end.length) {
      int next = input.read();
      if (next < 0) {
        if (header.size() == 0) {
          return Optional.empty();
        }
        throw new EOFException("incomplete frame header");
      }
      if (next > 127 || header.size() >= MAX_HEADER) {
        throw new IOException("invalid or oversized frame header");
      }
      header.write(next);
      matched = next == end[matched] ? matched + 1 : next == end[0] ? 1 : 0;
    }

    int length = length(header.toString(StandardCharsets.US_ASCII));
    byte[] body = input.readNBytes(length);
    if (body.length != length) {
      throw new EOFException("frame body is shorter than Content-Length");
    }
    try {
      return Optional.of(
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(body))
              .toString());
    } catch (CharacterCodingException failure) {
      throw new IOException("frame body is not UTF-8", failure);
    }
  }

  /// Extracts exactly one bounded decimal byte count from CRLF-separated headers.
  private static int length(String header) throws IOException {
    int result = -1;
    boolean contentType = false;
    for (String line : header.substring(0, header.length() - 4).split("\r\n", -1)) {
      HeaderField field = HeaderField.parse(line);
      switch (field.name()) {
        case "content-length" -> {
          if (result >= 0) {
            throw new IOException("invalid or duplicate Content-Length");
          }
          result = contentLength(field.value());
        }
        case "content-type" -> {
          if (contentType) {
            throw new IOException("duplicate Content-Type");
          }
          requireContentType(field.value());
          contentType = true;
        }
        default -> {
          // Unknown fields still have to satisfy the header syntax.
        }
      }
    }
    if (result < 0) {
      throw new IOException("missing Content-Length");
    }
    return result;
  }

  private record HeaderField(String name, String value) {
    static HeaderField parse(String line) throws IOException {
      int colon = line.indexOf(':');
      if (colon <= 0
          || !line.substring(0, colon).chars().allMatch(LspRuntimeFrames::fieldCharacter)
          || line.indexOf('\r') >= 0
          || line.indexOf('\n') >= 0) {
        throw new IOException("malformed frame header");
      }
      String name = line.substring(0, colon).toLowerCase(Locale.ROOT);
      String rawValue = line.substring(colon + 1);
      if (!rawValue.chars().allMatch(c -> c == '\t' || c >= 32 && c <= 126)) {
        throw new IOException("invalid frame header value");
      }
      return new HeaderField(name, rawValue.trim());
    }
  }

  private static int contentLength(String value) throws IOException {
    if (value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
      throw new IOException("invalid or duplicate Content-Length");
    }
    int bytes;
    try {
      bytes = Integer.parseInt(value);
    } catch (NumberFormatException failure) {
      throw new IOException("Content-Length is too large", failure);
    }
    if (bytes > MAX_BODY) {
      throw new IOException("frame body is too large");
    }
    return bytes;
  }

  /// Accepts only the JSON-RPC media type and its UTF-8 charset.
  private static void requireContentType(String value) throws IOException {
    String[] parts = value.toLowerCase(Locale.ROOT).split(";", -1);
    if (!parts[0].trim().equals("application/vscode-jsonrpc")) {
      throw new IOException("unsupported Content-Type");
    }
    boolean charset = false;
    for (int index = 1; index < parts.length; index++) {
      String[] parameter = parts[index].trim().split("=", -1);
      if (parameter.length != 2 || parameter[0].trim().isEmpty() || parameter[1].trim().isEmpty()) {
        throw new IOException("malformed Content-Type parameter");
      }
      if (parameter[0].trim().equals("charset")) {
        String encoding = parameter[1].trim();
        if (charset || !(encoding.equals("utf-8") || encoding.equals("utf8"))) {
          throw new IOException("unsupported Content-Type charset");
        }
        charset = true;
      }
    }
  }

  private static boolean fieldCharacter(int c) {
    return c >= 'a' && c <= 'z'
        || c >= 'A' && c <= 'Z'
        || c >= '0' && c <= '9'
        || "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
  }
}

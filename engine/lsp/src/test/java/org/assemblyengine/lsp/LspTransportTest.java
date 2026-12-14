package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;

/// Tests byte framing, body parsing and output serialization.
class LspTransportTest {
  @Test
  void aBodyOfAnyLengthAnArrayHoldsIsReadAsItArrivesAndALongerOneIsAFramingFailure() {
    // The stream ends right after the headers: a length an array holds is read as its bytes come,
    // so even the longest is declared without anything allocated for it. Past the 64 MiB a queue
    // of `ae serve` holds is no limit of the language server's.
    String past64MiB = framing("Content-Length: 67108865\r\n\r\n").getMessage();
    assertTrue(past64MiB.startsWith("the stream ended after 0 of 67108865"), past64MiB);
    String longest = framing("Content-Length: 2147483639\r\n\r\n").getMessage();
    assertTrue(longest.startsWith("the stream ended after 0 of 2147483639"), longest);
    String past = framing("Content-Length: 2147483640\r\n\r\n").getMessage();
    assertTrue(past.contains("larger than an array"), past);
  }

  @Test
  void theRelayReaderRejectsADeclarationTooLongForAnArray() {
    byte[] headers = "Content-Length: 2147483640\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
    var failure =
        assertThrows(
            LspTransport.FramingException.class,
            () -> LspProtocol.read(new ByteArrayInputStream(headers)));
    assertTrue(failure.getMessage().contains("larger than an array"));
  }

  private static LspTransport.FramingException framing(String headers) {
    return assertThrows(
        LspTransport.FramingException.class,
        () -> transport(headers.getBytes(StandardCharsets.US_ASCII)).read());
  }

  @Test
  void relayReadsTheWholeBodyAndTheNextFrame() throws Exception {
    String next = "Content-Length: 2\r\n\r\n{}";
    var input =
        new ChunkedInputStream(
            concat(
                frame(
                    "{\"id\":{\"a\":1},\"method\":7,\"params\":{}}"
                        .getBytes(StandardCharsets.UTF_8)),
                next.getBytes(StandardCharsets.US_ASCII)),
            3);

    byte[] first = LspProtocol.read(input).orElseThrow();
    byte[] body = LspProtocol.read(input).orElseThrow();

    assertArrayEquals(
        "{\"id\":{\"a\":1},\"method\":7,\"params\":{}}".getBytes(StandardCharsets.UTF_8), first);
    assertArrayEquals("{}".getBytes(StandardCharsets.UTF_8), body);
    byte[] cut = "Content-Length: 40\r\n\r\n{\"id\":1}".getBytes(StandardCharsets.US_ASCII);
    assertThrows(
        LspTransport.FramingException.class, () -> LspProtocol.read(new ByteArrayInputStream(cut)));
  }

  @Test
  void readsPartialAndConcatenatedFramesWithByteLengths() throws Exception {
    byte[] first = "{ \"é\" : \"😀\" }".getBytes(StandardCharsets.UTF_8);
    byte[] second = "{}".getBytes(StandardCharsets.UTF_8);
    byte[] input = concat(frame(first), frame(second));
    var transport = new LspTransport(new ChunkedInputStream(input, 2), new ByteArrayOutputStream());

    assertInstanceOf(ReadResult.Accepted.class, transport.read().orElseThrow().body());
    assertInstanceOf(ReadResult.Accepted.class, transport.read().orElseThrow().body());
    assertTrue(transport.read().isEmpty());
  }

  @Test
  void acceptsDefaultAndLegacyUtf8ContentTypes() throws Exception {
    byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
    var defaultType = transport(frame(body));
    var legacyType =
        transport(
            concat(
                "Content-Length: 2\r\nContent-Type: application/vscode-jsonrpc; charset=utf8\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII),
                body));

    assertTrue(defaultType.read().isPresent());
    assertTrue(legacyType.read().isPresent());
  }

  @Test
  void separatesParseRefusalFromFrameFailure() throws Exception {
    byte[] malformed = {(byte) 0xc3, (byte) 0x28};
    ReadResult malformedUtf8 = transport(frame(malformed)).read().orElseThrow().body();
    ReadResult malformedJson =
        transport(frame("{".getBytes(StandardCharsets.UTF_8))).read().orElseThrow().body();
    ReadResult loneSurrogate =
        transport(frame("\"\\uD800\"".getBytes(StandardCharsets.UTF_8)))
            .read()
            .orElseThrow()
            .body();

    assertInstanceOf(ReadResult.Refused.class, malformedUtf8);
    assertInstanceOf(ReadResult.Refused.class, malformedJson);
    assertInstanceOf(ReadResult.Refused.class, loneSurrogate);
    assertThrowsFraming("Content-Length: 4\r\n\r\n{}".getBytes(StandardCharsets.US_ASCII));
  }

  @Test
  void treatsOnlyBetweenMessageEofAsCleanAndRejectsTruncatedHeadersAndBodies() throws Exception {
    assertTrue(transport(new byte[0]).read().isEmpty());
    assertThrowsFraming("Content-Length: 2\r\n".getBytes(StandardCharsets.US_ASCII));
    assertThrowsFraming("Content-Length: 3\r\n\r\n{}".getBytes(StandardCharsets.US_ASCII));
  }

  @Test
  void rejectsMalformedAndAmbiguousHeaders() throws Exception {
    assertThrowsFraming(
        "content-length: 1\r\nContent-Length: 1\r\n\r\nx".getBytes(StandardCharsets.US_ASCII));
    assertThrowsFraming("Content-Length: +1\r\n\r\nx".getBytes(StandardCharsets.US_ASCII));
    assertThrowsFraming("Content-Length: 1\n\nx".getBytes(StandardCharsets.US_ASCII));
    assertThrowsFraming("Bad Header: 1\r\n\r\nx".getBytes(StandardCharsets.US_ASCII));
    assertThrowsFraming(
        "Content-Length: 1\r\nContent-Type: application/json\r\n\r\nx"
            .getBytes(StandardCharsets.US_ASCII));
  }

  @Test
  void writesCanonicalJsonWithExactUtf8LengthAndFlushes() throws Exception {
    var output = new FlushCountingOutputStream();
    var transport = new LspTransport(new ByteArrayInputStream(new byte[0]), output);
    var value = new JsonObject(java.util.Map.of("text", new JsonString("é😀")));
    byte[] body = CanonicalJson.write(value);

    transport.write(value);

    assertArrayEquals(frame(body), output.toByteArray());
    assertEquals(1, output.flushes);
  }

  private static void assertThrowsFraming(byte[] bytes) {
    var transport = transport(bytes);
    try {
      transport.read();
    } catch (LspTransport.FramingException expected) {
      return;
    } catch (IOException exception) {
      throw new AssertionError(exception);
    }
    throw new AssertionError("expected a framing failure");
  }

  private static LspTransport transport(byte[] input) {
    return new LspTransport(new ByteArrayInputStream(input), new ByteArrayOutputStream());
  }

  private static byte[] frame(byte[] body) {
    byte[] header =
        ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
    return concat(header, body);
  }

  private static byte[] concat(byte[] first, byte[] second) {
    byte[] result = new byte[first.length + second.length];
    System.arraycopy(first, 0, result, 0, first.length);
    System.arraycopy(second, 0, result, first.length, second.length);
    return result;
  }

  /// Limits bulk reads to exercise partial body reads.
  private static final class ChunkedInputStream extends ByteArrayInputStream {
    private final int chunkSize;

    private ChunkedInputStream(byte[] bytes, int chunkSize) {
      super(bytes);
      this.chunkSize = chunkSize;
    }

    @Override
    public synchronized int read(byte[] bytes, int offset, int length) {
      return super.read(bytes, offset, Math.min(length, chunkSize));
    }
  }

  /// Records flush calls while retaining the emitted bytes.
  private static final class FlushCountingOutputStream extends ByteArrayOutputStream {
    private int flushes;

    @Override
    public void flush() {
      flushes++;
    }
  }
}

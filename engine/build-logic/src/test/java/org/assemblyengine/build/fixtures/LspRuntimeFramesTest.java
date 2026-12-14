package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Exercises framing independently of the server's transport implementation.
class LspRuntimeFramesTest {
  @Test
  void readsByteCountsAndConsecutiveFrames() throws IOException {
    var input = bytes("Content-Length: 4\r\n\r\n😀Content-Length: 2\r\n\r\n{}");
    assertEquals(Optional.of("😀"), LspRuntimeFrames.read(input));
    assertEquals(Optional.of("{}"), LspRuntimeFrames.read(input));
    assertEquals(Optional.empty(), LspRuntimeFrames.read(input));
  }

  @Test
  void rejectsMalformedHeadersAndShortBodies() {
    for (String frame :
        new String[] {
          "Content-Length: 2\n\n{}",
          "Content-Length : 2\r\n\r\n{}",
          "Content-Length: 2\r\nContent-Length: 2\r\n\r\n{}",
          "Content-Length: 2\r\nContent-Type: application/vscode-jsonrpc; charset=latin1\r\n\r\n{}",
          "Content-Length: 2\r\nContent-Type: application/vscode-jsonrpc\r\nContent-Type: application/vscode-jsonrpc\r\n\r\n{}",
          "Other: 2\r\n\r\n{}",
          "Content-Length: -1\r\n\r\n",
          "Content-Length: 3\r\n\r\n{}",
          "Content-Length: 999999999999\r\n\r\n"
        }) {
      assertThrows(IOException.class, () -> LspRuntimeFrames.read(bytes(frame)), frame);
    }
  }

  @Test
  void rejectsLengthThatSplitsAUnicodeCharacter() {
    assertThrows(
        IOException.class, () -> LspRuntimeFrames.read(bytes("Content-Length: 1\r\n\r\né")));
  }

  private static ByteArrayInputStream bytes(String value) {
    return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
  }
}

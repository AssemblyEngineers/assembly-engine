package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Exercises process deadlines, output boundaries and lifecycle failures.
class LspRuntimeProcessTest {
  private static final Duration TIMEOUT = Duration.ofSeconds(2);

  @Test
  void readsAFrameAndAcceptsCleanExit() throws Exception {
    try (var process = start("printf 'Content-Length: 2\\r\\n\\r\\n{}'")) {
      assertEquals(Optional.of("{}"), process.read());
      process.requireExit(0);
    }
  }

  @Test
  void sendsLiteralPayloadWithUtf8ByteLength() throws Exception {
    try (var process = start("exec cat")) {
      String payload = "{\"text\":\"é\\ud800\"}";
      process.sendAll(List.of(payload, "{}"));
      assertEquals(Optional.of(payload), process.read());
      assertEquals(Optional.of("{}"), process.read());
      process.requireExit(0);
    }
  }

  @Test
  void rejectsUnexpectedFramesAndExitStatus() throws Exception {
    try (var process = start("printf 'problem' >&2; printf 'Content-Length: 2\\r\\n\\r\\n{}'")) {
      IOException failure = assertThrows(IOException.class, () -> process.requireExit(0));
      assertTrue(failure.getMessage().contains("unexpected frame after last expected output"));
      assertTrue(failure.getMessage().contains("stderr: problem"));
    }
    try (var process = start("printf 'problem' >&2; exit 7")) {
      assertThrows(IOException.class, () -> process.requireExit(0));
    }
  }

  @Test
  void rejectsAProcessThatNeverProducesAFrame() throws Exception {
    try (var process = start("exec sleep 30")) {
      assertThrows(IOException.class, process::read);
    }
  }

  @Test
  void rejectsAProcessThatDoesNotExit() throws Exception {
    try (var process = start("exec sleep 30")) {
      assertThrows(IOException.class, () -> process.requireExit(0));
    }
  }

  @Test
  void stopsAnOwnedProcessAndPreservesInterruption() throws Exception {
    var process = start("exec sleep 30");
    Thread.currentThread().interrupt();
    try {
      process.close();
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  private static LspRuntimeProcess start(String script) throws IOException {
    return new LspRuntimeProcess(List.of("/bin/sh", "-c", script), Path.of("."), TIMEOUT);
  }
}

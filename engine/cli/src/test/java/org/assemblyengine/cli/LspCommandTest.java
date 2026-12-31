package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;

/// Exercises the command's byte streams and protocol lifecycle.
class LspCommandTest {
  @TempDir Path site;

  @Test
  void writesOnlyFramedMessagesAndReturnsTheLifecycleStatus() throws Exception {
    world();
    var input = new ByteArrayOutputStream();
    frame(
        input,
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
            + site.toUri()
            + "\"}}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"shutdown\"}");
    frame(input, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
    var bytes = new ByteArrayOutputStream();
    var errors = new ByteArrayOutputStream();
    try (var output = new PrintStream(bytes, false, StandardCharsets.UTF_8);
        var error = new PrintStream(errors, false, StandardCharsets.UTF_8)) {
      assertEquals(
          0,
          Ae.run(
              List.of("lsp", "--snapshot", "bda5", "--registry", "0fd2"),
              site,
              new ByteArrayInputStream(input.toByteArray()),
              new Ae.Output(output, error, Ansi.OFF)));
    }
    String protocol = bytes.toString(StandardCharsets.UTF_8);
    assertTrue(protocol.startsWith("Content-Length: "));
    assertTrue(protocol.contains("\"id\":2,\"jsonrpc\":\"2.0\",\"result\":null"));
    assertEquals("", errors.toString(StandardCharsets.UTF_8));
  }

  @Test
  void freshProcessesReturnIdenticalFramesForTheSameKernelInputs() throws Exception {
    world();
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
    Files.copy(fixture.resolve("floor.ae"), site.resolve("bay/floor.ae"));
    for (String name :
        List.of(
            ".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json",
            ".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json")) {
      Path target = site.resolve(name.replace(".ae/", ".ae-world/"));
      Files.createDirectories(target.getParent());
      Files.copy(fixture.resolve(name), target);
    }
    assertArrayEquals(runSession(), runSession());
  }

  /// Prepare the editor's world before sending a direct initialization.
  private void world() throws IOException {
    Files.createDirectories(site.resolve("bay"));
    Files.createDirectories(site.resolve(".ae-world"));
    Files.writeString(site.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        site.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
  }

  /// Runs one session in a fresh JVM and retains the exact response frames.
  private byte[] runSession() throws Exception {
    var command =
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp",
            System.getProperty("java.class.path"),
            Main.class.getName(),
            "lsp",
            "--snapshot",
            "bda5",
            "--registry",
            "0fd2");
    Process process = new ProcessBuilder(command).directory(site.toFile()).start();
    var readers = Executors.newFixedThreadPool(2);
    try {
      var frames = new ByteArrayOutputStream();
      var input = process.getOutputStream();
      send(
          input,
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
              + site.toUri()
              + "\"}}");
      byte[] initialize =
          readers.submit(() -> readFrame(process.getInputStream())).get(10, TimeUnit.SECONDS);
      assertTrue(new String(initialize, StandardCharsets.UTF_8).contains("\"id\":1"));
      frames.write(initialize);
      send(input, "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}");
      send(input, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      byte[] elements =
          readers.submit(() -> readFrame(process.getInputStream())).get(20, TimeUnit.SECONDS);
      String elementsText = new String(elements, StandardCharsets.UTF_8);
      assertTrue(elementsText.contains("\"id\":2"));
      assertTrue(elementsText.contains("\"stale\":false"));
      assertTrue(elementsText.contains("\"snapshot\":\""));
      assertTrue(elementsText.contains("\"bay.floor\""));
      frames.write(elements);
      send(input, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"shutdown\"}");
      byte[] shutdown =
          readers.submit(() -> readFrame(process.getInputStream())).get(10, TimeUnit.SECONDS);
      assertTrue(new String(shutdown, StandardCharsets.UTF_8).contains("\"id\":3"));
      frames.write(shutdown);
      send(input, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
      input.close();
      assertTrue(process.waitFor(10, TimeUnit.SECONDS));
      assertEquals(0, process.exitValue());
      assertEquals("", new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8));
      assertEquals(-1, process.getInputStream().read());
      return frames.toByteArray();
    } finally {
      process.destroyForcibly();
      assertTrue(process.waitFor(5, TimeUnit.SECONDS));
      readers.shutdownNow();
      assertTrue(readers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  private static void send(java.io.OutputStream output, String message) throws IOException {
    byte[] body = message.getBytes(StandardCharsets.UTF_8);
    output.write(
        ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    output.write(body);
    output.flush();
  }

  /// Reads one complete frame, preserving its header and body for byte comparison.
  private static byte[] readFrame(InputStream input) throws IOException {
    var bytes = new ByteArrayOutputStream();
    while (!bytes.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
      int next = input.read();
      if (next < 0 || bytes.size() >= 1024) throw new IOException("invalid frame header");
      bytes.write(next);
    }
    String header = bytes.toString(StandardCharsets.US_ASCII);
    if (!header.matches("Content-Length: [0-9]+\\r\\n\\r\\n"))
      throw new IOException("invalid frame header: " + header);
    int length = Integer.parseInt(header.substring(16, header.length() - 4));
    byte[] body = input.readNBytes(length);
    if (body.length != length) throw new IOException("truncated frame");
    bytes.write(body);
    return bytes.toByteArray();
  }

  /// Writes one UTF-8 body with its byte count.
  private static void frame(ByteArrayOutputStream input, String message) throws Exception {
    byte[] body = message.getBytes(StandardCharsets.UTF_8);
    input.write(
        ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    input.write(body);
  }
}

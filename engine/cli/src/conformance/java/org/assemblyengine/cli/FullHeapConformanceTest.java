package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.EngineFault;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.ObjectMapper;

/// Checks what `ae` says about a full heap for each command and size, and which errors count as
/// one, without filling a heap.
class FullHeapConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "full-heap");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final long MIB = 1 << 20;

  @TestFactory
  Stream<DynamicTest> everyCommandAndSize() throws IOException {
    return rows("cases.txt").map(fields -> dynamicTest(fields[0], () -> checkCase(fields)));
  }

  @TestFactory
  Stream<DynamicTest> everyMemoryError() throws IOException {
    return rows("errors.txt").map(fields -> dynamicTest(fields[0], () -> checkError(fields)));
  }

  private static Stream<String[]> rows(String file) throws IOException {
    List<String> lines = Files.readAllLines(FIXTURES.resolve(file));
    assertFalse(lines.isEmpty(), file + " holds no case");
    return lines.stream().map(line -> line.split("\\|", -1));
  }

  private void checkCase(String[] fields) {
    String invariant = fields[1];
    Invocation invocation = Invocation.parse(List.of(fields[2].split(" ")));
    Optional<FullHeap> full =
        FullHeap.of(invocation, Long.parseLong(fields[3]) * MIB, Long.parseLong(fields[4]) * MIB);
    String message = fields[5];
    if (message.equals("<none>")) {
      assertEquals(Optional.empty(), full);
      return;
    }

    Throwable thrown = new OutOfMemoryError("Java heap space");
    boolean render = invariant.equals("render-fits-in-memory");
    if (render) {
      String words = message.substring(0, message.indexOf(". This command"));
      thrown = new EngineFault(invariant, words, thrown);
    }
    assertEquals(
        Optional.of(new Event.Fault.Engine(invariant, message)),
        full.orElseThrow().faultOf(thrown));
    // The renderer's fault is reported by the command, which the heap no longer fails.
    if (!render) checkPrinted(full.orElseThrow(), fields[2], invariant, message);
  }

  /// What is built ahead: the line on standard error, and with `--json` the `failed` event, which
  /// `ae batch` leaves out since its standard output carries replies.
  private void checkPrinted(FullHeap full, String words, String invariant, String message) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();

    full.write(
        new PrintStream(out, false, StandardCharsets.UTF_8),
        new PrintStream(err, false, StandardCharsets.UTF_8));

    assertEquals(
        "engine fault " + invariant + ": " + message + "\n", err.toString(StandardCharsets.UTF_8));
    if (words.startsWith("--json ")) {
      var event = JSON.readTree(out.toString(StandardCharsets.UTF_8));
      assertEquals("failed", event.path("event").asString());
      assertEquals("engine", event.path("fault").path("kind").asString());
      assertEquals(invariant, event.path("fault").path("invariant").asString());
      assertEquals(message, event.path("fault").path("message").asString());
    } else {
      assertEquals("", out.toString(StandardCharsets.UTF_8));
    }
  }

  private void checkError(String[] fields) {
    var error = new OutOfMemoryError(fields[2]);
    boolean full = fields[1].equals("full");

    assertEquals(full, FullHeap.is(error));
    var heap = FullHeap.of(Invocation.parse(List.of("fmt")), 64 * MIB, 65536 * MIB).orElseThrow();
    assertEquals(full, heap.faultOf(error).isPresent());
  }
}

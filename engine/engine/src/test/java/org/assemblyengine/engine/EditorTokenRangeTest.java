package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises token ranges from captured editor source.
class EditorTokenRangeTest {
  @TempDir Path site;

  private static EditorResult result(byte[] bytes, List<EditorResult.Diagnostic> findings) {
    return new EditorResult(
        findings,
        Map.of("a.ae", new EditorResult.Source(bytes)),
        List.of(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of()));
  }

  private Optional<EditorQuery.Range> range(EditorResult result, int offset) {
    return new Engine(site).editorTokenRanges(result, "a.ae").containing(offset);
  }

  @Test
  void returnsIndependentHalfOpenRangesForTokensAndNoRangeForLayoutOrEof() {
    EditorResult result = result("road x{}".getBytes(StandardCharsets.UTF_8), List.of());

    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 0, 4)), range(result, 0));
    assertEquals(Optional.empty(), range(result, 4));
    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 5, 6)), range(result, 5));
    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 6, 7)), range(result, 6));
    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 7, 8)), range(result, 7));
    assertEquals(Optional.empty(), range(result, 8));
    assertEquals(Optional.empty(), range(result, -1));
  }

  @Test
  void includesEscapesAndStopsAnIncompleteStringAtTheValidPrefix() {
    EditorResult escaped = result("v=\"a\\\"b\"".getBytes(StandardCharsets.UTF_8), List.of());
    EditorResult incomplete = result("v=\"a\\\"".getBytes(StandardCharsets.UTF_8), List.of());

    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 2, 8)), range(escaped, 5));
    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 2, 6)), range(incomplete, 5));
    assertEquals(Optional.empty(), range(incomplete, 6));
  }

  @Test
  void countsSupplementaryCharactersAndCarriageReturnsAsCodePoints() {
    EditorResult result = result("#😀\r\nroad".getBytes(StandardCharsets.UTF_8), List.of());

    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 0, 2)), range(result, 1));
    assertEquals(Optional.empty(), range(result, 2));
    assertEquals(Optional.empty(), range(result, 3));
    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 4, 8)), range(result, 4));
  }

  @Test
  void usesCapturedBytesAfterCallerAndDiskContentsChangeEvenAfterSyntaxRefusal() throws Exception {
    byte[] callerBytes = "road first {".getBytes(StandardCharsets.UTF_8);
    var syntax =
        new EditorResult.Diagnostic(
            new Finding.Plain(Code.SYNTAX, Cause.UNEXPECTED_END, new Place.Position("a.ae", 1, 13)),
            Finding.Standing.ERROR);
    EditorResult result = result(callerBytes, List.of(syntax));
    callerBytes[0] = 'x';
    Files.writeString(site.resolve("a.ae"), "cells disk {}", StandardCharsets.UTF_8);

    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 5, 10)), range(result, 5));
    assertEquals(Optional.empty(), range(result, 5 + "cells".length()));
  }

  @Test
  void scansTheValidUtf8PrefixWithoutConvertingOffsetsToUtf16() {
    byte[] bytes = "road 😀".getBytes(StandardCharsets.UTF_8);
    byte[] invalid = java.util.Arrays.copyOf(bytes, bytes.length + 1);
    invalid[bytes.length] = (byte) 0xFF;
    EditorResult result = result(invalid, List.of());

    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 0, 4)), range(result, 3));
    assertEquals(Optional.of(new EditorQuery.Range("a.ae", 5, 6)), range(result, 5));
    assertEquals(Optional.empty(), range(result, 6));
  }
}

package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.command.Queried;
import org.junit.jupiter.api.Test;

/// Pins the text of an `ae query` answer where the names of a content's properties decide the
/// order: they are written in code point order, so a capital letter comes before a lowercase one.
class QueryTextTest {
  @Test
  void propertiesAreWrittenInCodePointOrderOfTheirNames() {
    var content =
        new Queried.Content(
            "mod:block", Map.of("b", "1", "B", "2", "a", "3", "A", "4"), Optional.of("CgAA"));
    var answer =
        new Queried(
            "minecraft:overworld",
            "sha256:" + "a".repeat(64),
            7,
            2,
            1,
            List.of(content),
            List.of(
                new Queried.Run(OptionalInt.of(0), 0, 0, 0, 0),
                new Queried.Run(OptionalInt.empty(), 1, 1, 0, 0)));

    var bytes = new ByteArrayOutputStream();
    var out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    new EventSink(Rendering.TEXT, InputStream.nullInputStream(), out, out)
        .emit(new Event.QueryAnswered(answer));

    assertEquals(
        "snapshot: sha256:"
            + "a".repeat(64)
            + "\ndimension: minecraft:overworld\ntick: 7\ncells: 2, unknown: 1\n"
            + "x=0..0 y=0 z=0: mod:block[A=4,B=2,a=3,b=1] payload=CgAA\n"
            + "x=1..1 y=0 z=0: unknown\n",
        bytes.toString(StandardCharsets.UTF_8));
  }
}

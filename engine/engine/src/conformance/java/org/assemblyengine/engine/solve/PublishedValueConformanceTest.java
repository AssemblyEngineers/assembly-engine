package org.assemblyengine.engine.solve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueDeclarations.Publication;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// The independent projection vectors fix bytes and hashes without involving the solver.
class PublishedValueConformanceTest {
  private static final Name MEMBER = new Name("result");
  private static final ValueKey MARKS =
      new ValueKey("test.spark", new Name("marks"), ValueKey.Type.POSITIONS, 1);

  @Test
  void checksEveryProjectionAndItsFingerprint() throws IOException {
    var path =
        Path.of(
            System.getProperty("assembly.fixtureRoot"), "published-values", "projections.jsonl");
    for (String line : Files.readAllLines(path)) {
      var parsed =
          (ReadResult.Accepted)
              CanonicalJson.read(line.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      var vector = ((JsonArray) parsed.value()).elements();
      var projection = ((JsonArray) vector.getFirst()).elements();
      var key =
          ValueCodec.readKey(
              new JsonArray(
                  List.of(
                      projection.getFirst(),
                      projection.get(1),
                      projection.get(3),
                      projection.get(2))));
      var declaration = new Publication(MEMBER, key, ValueCodec.number(projection.get(4)));
      var value = PublishedValue.read(declaration, vector.getFirst());
      assertEquals(((JsonString) vector.getLast()).value(), value.fingerprint().text());
      if (key.type() == ValueKey.Type.POSITIONS) {
        var positions =
            ((JsonArray) value.value()).elements().stream().map(PublishedValue::position).toList();
        assertEquals(
            vector.getFirst(),
            PublishedValue.positions(declaration, positions.reversed()).projection());
      }
    }
  }

  @Test
  void keepsTheExactSizeOfAnOversizedSetWithoutItsCells() {
    var positions = IntStream.range(0, 200).mapToObj(x -> new Position(x, 4, 2)).toList();
    var known = PublishedValue.positions(new Publication(MEMBER, MARKS, 1891), positions);
    assertEquals(1891, CanonicalJson.write(known.value()).length);
    var declaration = new Publication(MEMBER, MARKS, 1890);
    var oversized = PublishedValue.positions(declaration, positions);
    assertTrue(oversized.unavailable());
    assertEquals(
        new JsonArray(
            List.of(new JsonString("unavailable"), new JsonInteger(1891), new JsonInteger(1890))),
        oversized.value());
    assertEquals(
        oversized.projection(),
        PublishedValue.read(declaration, oversized.projection()).projection());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PublishedValue.positions(
                declaration, List.of(positions.getFirst(), positions.getFirst())));
  }
}

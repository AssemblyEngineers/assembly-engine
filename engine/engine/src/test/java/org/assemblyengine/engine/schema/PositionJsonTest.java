package org.assemblyengine.engine.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins the JSON a position is written as and the shapes [Tree#position] reads it from.
class PositionJsonTest {
  private static Tree parse(String json) {
    var read = CanonicalJson.read(json.getBytes(StandardCharsets.UTF_8));
    JsonValue value = ((ReadResult.Accepted) read).value();
    return Tree.of(value, Cause.INVALID_MEMBERS, "cells.json");
  }

  @Test
  void writesTheThreeCoordinatesInOrder() {
    var written = PositionJson.write(new Position(1, -2, 3));

    assertEquals("[1,-2,3]", new String(CanonicalJson.write(written), StandardCharsets.UTF_8));
  }

  @Test
  void writesASyncProtocolPositionAsTheSameArray() {
    var written = PositionJson.write(new org.assemblyengine.sync.protocol.Position(1, -2, 3));

    assertEquals("[1,-2,3]", new String(CanonicalJson.write(written), StandardCharsets.UTF_8));
  }

  @Test
  void readsWhatItWrites() {
    var written = PositionJson.write(new Position(-9, 70, 12));

    var read = Tree.of(written, Cause.INVALID_MEMBERS, "cells.json").position();

    assertEquals(-9, read.x());
    assertEquals(70, read.y());
    assertEquals(12, read.z());
  }

  @Test
  void refusesAnArrayOfTwoOrFourIntegers() {
    var two = assertThrows(Abort.class, () -> parse("[1,2]").position());
    var four = assertThrows(Abort.class, () -> parse("[1,2,3,4]").position());

    assertEquals(
        "cells.json the file must be a position of three integers", two.refusal().reason());
    assertEquals(
        "cells.json the file must be a position of three integers", four.refusal().reason());
  }

  @Test
  void refusesAValueThatIsNoArray() {
    var abort = assertThrows(Abort.class, () -> parse("{\"at\":7}").member("at").position());

    assertEquals("cells.json /at must be an array", abort.refusal().reason());
  }

  @Test
  void namesTheCoordinateThatIsNoInteger() {
    var abort = assertThrows(Abort.class, () -> parse("[1,\"y\",3]").position());

    assertEquals("cells.json /1 must be an integer", abort.refusal().reason());
  }
}

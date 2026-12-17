package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.editor.EditorResult.Input;
import org.junit.jupiter.api.Test;

/// Tests the identity of the captured inputs and open versions of an editor snapshot.
class SnapshotIdTest {
  @Test
  void hashesCanonicalBytesWithAnAbsentInput() {
    var inputs = List.of(new Input("design", "site.ae", Optional.empty()));

    assertEquals(
        "fc9199318b80b621b62c63c7a07bf7484f7202ad2965fb749cd277f1c77a44c0",
        SnapshotId.of(inputs, Map.of("site.ae", 2)));
    assertNotEquals(SnapshotId.of(inputs, Map.of("site.ae", 2)), SnapshotId.of(inputs, Map.of()));
  }

  @Test
  void sortsInputsByCodePointAndIncludesTheirDigests() {
    var first = new Input("design", "\uFF61.ae", Optional.of("one"));
    var second = new Input("design", "😀.ae", Optional.of("two"));

    assertEquals(
        SnapshotId.of(List.of(first, second), Map.of()),
        SnapshotId.of(List.of(second, first), Map.of()));
    assertNotEquals(
        SnapshotId.of(List.of(first, second), Map.of()),
        SnapshotId.of(List.of(first, new Input("design", "😀.ae", Optional.empty())), Map.of()));
  }
}

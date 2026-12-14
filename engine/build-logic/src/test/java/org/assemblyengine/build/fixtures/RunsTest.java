package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigInteger;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class RunsTest {
  @Test
  void equalContentEndsAtRowBoundariesAndDifferentPayloadsSplitARow() {
    QueryView view =
        new QueryView(
            "minecraft:overworld",
            -1,
            1,
            0,
            List.of(
                new ObjectMapper()
                    .readTree(
                        """
                        [{
                          "chunk": [0, 0],
                          "status": "ok",
                          "palette": [
                            {"block": "minecraft:stone"},
                            {"block": "minecraft:chest", "payload": "a"},
                            {"block": "minecraft:chest", "payload": "b"}
                          ],
                          "runs": [1, 1, 2, 1, 0, 14, 2, 2, 0, 238]
                        }]
                        """)));

    Runs runs = Runs.cut(view, point(0, -1, 0), point(1, 0, 1), false);

    assertEquals(5, runs.runs().size());
    assertEquals(4, runs.unknown());
    assertNull(runs.runs().getLast().content());
    assertEquals(
        List.of("a", "b"), runs.palette().stream().map(QueryView.Content::payload).toList());
    assertEquals(
        Set.of(
            "known-below-zero",
            "run-row-break",
            "run-payload-split",
            "run-in-row",
            "unknown-above",
            "unknown-above-low-floor",
            "palette-first-use",
            "palette-unused-left-out"),
        runs.facts());
  }

  private static BigInteger[] point(long x, long y, long z) {
    return new BigInteger[] {BigInteger.valueOf(x), BigInteger.valueOf(y), BigInteger.valueOf(z)};
  }
}

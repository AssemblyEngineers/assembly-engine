package org.assemblyengine.engine.schema;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/// Checks the shared written forms against the expressions that say what they accept, which repeat
/// their groups with backtracking, and on ids and paths of 100,000 parts.
class FormsTest {
  private static final int PARTS = 100_000;

  @Test
  void aComponentIdIsNamesJoinedByDots() {
    PatternChecks.assertAgree(
        "[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*",
        Forms.COMPONENT_ID,
        PatternChecks.texts(7, "a", "1", "_", ".", "A"));
  }

  @Test
  void aDataPathIsSegmentsWithAnOptionalExtension() {
    PatternChecks.assertAgree(
        "[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?(/[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?)*",
        Forms.DATA_PATH,
        PatternChecks.texts(7, "a", "1", "_", ".", "/", "A"));
  }

  @Test
  void aComponentIdOfManyPartsIsMatchedOnASmallStack() throws Exception {
    String id = "a" + ".a".repeat(PARTS);

    assertTrue(PatternChecks.matches(Forms.COMPONENT_ID, id));
    assertFalse(PatternChecks.matches(Forms.COMPONENT_ID, id + ".A"));
  }

  @Test
  void aDataPathOfManyPartsIsMatchedOnASmallStack() throws Exception {
    String path = "a.b" + "/a.b".repeat(PARTS);

    assertTrue(PatternChecks.matches(Forms.DATA_PATH, path));
    assertFalse(PatternChecks.matches(Forms.DATA_PATH, path + "/A"));
  }
}

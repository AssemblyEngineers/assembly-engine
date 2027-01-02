package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/// Holds the escaping to a path text that needs it, which a temporary folder of a Mac never does.
class JsonPathsTest {
  // The text is not a Path, so that a system whose paths cannot hold a quote runs this too.
  @Test
  void escapesWhatWouldEndOrChangeAJsonString() {
    assertEquals(
        "C:\\\\sites\\\\the \\\"harbor\\\"", JsonPaths.inString("C:\\sites\\the \"harbor\""));
  }
}

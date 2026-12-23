package org.assemblyengine.engine.plan.directory;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.schema.PatternChecks;
import org.junit.jupiter.api.Test;

/// Checks the form of a data file's path as a plan's manifest holds it.
class PlanDataFileFormTest {
  @Test
  void aPathIsBelowTheDataOfTheSiteOrOfALibrary() {
    String library = ".ae/libraries/" + "0".repeat(64) + "/";
    String shortLibrary = ".ae/libraries/" + "0".repeat(63) + "/";
    var texts = new ArrayList<String>();
    for (String below : PatternChecks.texts(6, "a", "1", "_", ".", "/", "A")) {
      for (String root :
          List.of("", "data/", library + "data/", shortLibrary + "data/", "x/data/")) {
        texts.add(root + below);
      }
    }

    PatternChecks.assertAgree(
        "(\\.ae/libraries/[0-9a-f]{64}/)?data/[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?"
            + "(/[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?)*",
        PlanReader.DATA_FILE,
        texts);
  }

  @Test
  void aPathOfManyPartsIsMatchedOnASmallStack() throws Exception {
    String path = "data/a" + "/a.b".repeat(100_000);

    assertTrue(PatternChecks.matches(PlanReader.DATA_FILE, path));
    assertFalse(PatternChecks.matches(PlanReader.DATA_FILE, path + "/A"));
  }
}

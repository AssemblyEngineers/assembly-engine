package org.assemblyengine.engine.registry.isolation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.engine.schema.PatternChecks;
import org.junit.jupiter.api.Test;

/// Checks the forms of the class names and descriptors a jar holds.
class ClassNameFormTest {
  private static final int PARTS = 100_000;
  private static final String NAME = "[^./;\\[]+(?:/[^./;\\[]+)*";

  @Test
  void aClassNameIsPartsJoinedBySlashes() {
    PatternChecks.assertAgree(
        NAME, ClassFile.CLASS, PatternChecks.texts(7, "a", "/", ".", ";", "["));
  }

  @Test
  void anArrayNameGivesTheClassItHolds() {
    PatternChecks.assertAgree(
        "\\[+(?:[BCDFIJSZ]|L(" + NAME + ");)",
        ClassFile.ARRAY,
        PatternChecks.texts(6, "[", "L", "I", "a", "/", ";", "."),
        1);
  }

  @Test
  void aDescriptorThatTakesOnlyTextAndPrimitivesIsAccepted() {
    PatternChecks.assertAgree(
        "\\((?:[BCDFIJSZ]|Ljava/lang/String;)*\\).*",
        Reach.JOINS_ONLY_TEXT,
        PatternChecks.texts(5, "(", ")", "I", "Ljava/lang/String;", "L", "V", "X", "\n"));
  }

  @Test
  void aNameOfManyPartsIsMatchedOnASmallStack() throws Exception {
    String name = "a" + "/a".repeat(PARTS);

    assertTrue(PatternChecks.matches(ClassFile.CLASS, name));
    assertFalse(PatternChecks.matches(ClassFile.CLASS, name + "/"));
    assertTrue(PatternChecks.matches(ClassFile.ARRAY, "[L" + name + ";"));
    assertFalse(PatternChecks.matches(ClassFile.ARRAY, "[L" + name + "/;"));
  }

  @Test
  void aDescriptorOfManyParametersIsMatchedOnASmallStack() throws Exception {
    String parameters = "(" + "Ljava/lang/String;".repeat(PARTS);

    assertTrue(PatternChecks.matches(Reach.JOINS_ONLY_TEXT, parameters + ")V"));
    assertFalse(PatternChecks.matches(Reach.JOINS_ONLY_TEXT, parameters + "[I)V"));
  }
}

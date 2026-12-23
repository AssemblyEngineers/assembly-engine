package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.engine.schema.PatternChecks;
import org.junit.jupiter.api.Test;

/// Checks the form of a package or binary name in `component.json`, and the reading of a lock whose
/// ids have many parts.
class JarNameFormTest {
  private static final int PARTS = 100_000;

  @Test
  void aNameIsJavaIdentifiersJoinedByDots() {
    PatternChecks.assertAgree(
        "[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*",
        Jar.JAVA_NAME,
        PatternChecks.texts(6, "a", "Z", "$", "_", "1", ".", "-"));
  }

  @Test
  void aNameOfManyPartsIsMatchedOnASmallStack() throws Exception {
    String name = "a" + ".a".repeat(PARTS);

    assertTrue(PatternChecks.matches(Jar.JAVA_NAME, name));
    assertFalse(PatternChecks.matches(Jar.JAVA_NAME, name + ".1"));
  }

  @Test
  void aLockWithIdsOfManyPartsIsReadOnASmallStack() throws Exception {
    String id = "a" + ".a".repeat(PARTS);
    String print = "sha256:" + "0".repeat(64);
    String lock =
        "{\"components\":{\"%s\":\"%s\"},\"libraries\":{\"%s\":\"%s\"}}"
            .formatted(id, print, id, print);
    byte[] bytes = lock.getBytes(java.nio.charset.StandardCharsets.UTF_8);

    var read = PatternChecks.onSmallStack(() -> Lock.inspect(bytes).result());

    assertTrue(
        read instanceof org.assemblyengine.engine.reader.Reading.Accepted<Lock> accepted
            && accepted.value().components().containsKey(id)
            && accepted.value().libraries().containsKey(id));
    assertTrue(PatternChecks.onSmallStack(() -> SiteLock.isComponentId(id)));
  }
}

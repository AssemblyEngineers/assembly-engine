package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.engine.solve.PartClasses;
import org.junit.jupiter.api.Test;

/// Pins the part rules where the worker cases of the fixtures do not reach: a part whose only fault
/// is a class in a package of either API alone, and a part with a class in a package beside an API
/// package. The entry is this test's own class file, which keeps the entry rules.
class PartRulesTest {
  private static final String ENTRY = RegistrationTest.Roads.class.getName();

  private static byte[] entryBytes() throws IOException {
    try (InputStream in =
        RegistrationTest.Roads.class.getResourceAsStream("RegistrationTest$Roads.class")) {
      return in.readAllBytes();
    }
  }

  private static LockedComponent part(String id, String... extra) throws IOException {
    SortedMap<String, byte[]> classes = new TreeMap<>(Map.of(ENTRY, entryBytes()));
    for (String name : extra) {
      classes.put(name, new byte[0]);
    }
    return new LockedComponent(
        id,
        ".ae/components/" + id + ".jar",
        List.of(),
        List.of(),
        Optional.of(
            new LockedComponent.AuthoringPart(
                "0.2.0", ENTRY, List.of(), new PartClasses.Read(classes))),
        PartRulesTest.class.getClassLoader());
  }

  @Test
  void aClassInAnExtensionApiPackageAloneShadowsTheApi() throws IOException {
    assertEquals(
        Map.of("fixture.roads", Cause.SHADOWS_API),
        PartRules.broken(
            List.of(part("fixture.roads", "org.assemblyengine.extension.api.rule.Lens"))));
  }

  @Test
  void aClassInTheAuthoringApiPackageAloneShadowsTheApi() throws IOException {
    assertEquals(
        Map.of("fixture.roads", Cause.SHADOWS_API),
        PartRules.broken(List.of(part("fixture.roads", "org.assemblyengine.authoring.api.Lens"))));
  }

  @Test
  void aClassBesideAnApiPackageShadowsNothingAndTheEntryKeepsTheRules() throws IOException {
    assertEquals(
        Map.of(),
        PartRules.broken(
            List.of(part("fixture.roads", "org.assemblyengine.extension.api.rules.Lens"))));
  }
}

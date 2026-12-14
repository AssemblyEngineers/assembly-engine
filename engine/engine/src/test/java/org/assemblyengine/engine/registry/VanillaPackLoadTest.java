package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.registry.isolation.Api;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Loads the vanilla block pack checked in under `engine/packs` through the component load a plan
/// runs. The pack's generator checks its bytes against its source, and the plan fixtures hold
/// frozen copies of the pack, so only this load notices a pack the engine refuses, whether for its
/// API level or for its entry class.
class VanillaPackLoadTest {
  private static final Path JAR = Path.of("..", "packs", "vanilla-1.20.1", "vanilla-1.20.1.jar");
  private static final String ID = "vanilla_1_20_1";
  private static final Pattern LEVEL = Pattern.compile("\"api\":\"(\\d+)\\.(\\d+)\\.(\\d+)\"");

  @TempDir Path site;

  @Test
  void theCheckedInPackLoadsWithItsFamilies() throws IOException {
    byte[] jar = Files.readAllBytes(JAR);
    Fingerprint fingerprint = Fingerprint.of(jar);
    Path components = Files.createDirectories(site.resolve(".ae").resolve("components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"" + ID + "\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");

    var outcome = ComponentRegistry.load(site);

    Loaded loaded =
        (Loaded) assertInstanceOf(Outcome.Done.class, outcome, outcome.toString()).value();
    assertEquals(List.of(ID), loaded.components());
    assertFalse(loaded.families().isEmpty());
  }

  // The load accepts a pack at an earlier patch, so only this equality notices a patch the engine
  // moves past. The level is not exposed, so it is the one level that is accepted while the next
  // patch is not.
  @Test
  void theCheckedInPackIsAtTheEnginesApiLevel() throws IOException {
    Matcher level = LEVEL.matcher(componentJson(Files.readAllBytes(JAR)));
    assertTrue(level.find(), "component.json has an api");
    long major = Long.parseLong(level.group(1));
    long minor = Long.parseLong(level.group(2));
    long patch = Long.parseLong(level.group(3));

    assertTrue(Api.accepts(major, minor, patch), "the engine accepts the pack's level");
    assertFalse(Api.accepts(major, minor, patch + 1), "the pack's level is the engine's own");
  }

  private static String componentJson(byte[] jar) throws IOException {
    try (var zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
      for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        if (entry.getName().equals("component.json")) {
          return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
        }
      }
    }
    throw new AssertionError("the pack has no component.json");
  }
}

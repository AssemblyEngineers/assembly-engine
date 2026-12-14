package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/// Checks the inventory against a repaired copy of a retained CRC specimen.
final class FixtureJarOracleControls {
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  private static final String RETAINED_CRC =
      "engine/conformance/fixtures/components/jar-crc-mismatch/.ae/components/"
          + "f88bfdf2f317db8d0f982e8b70f7b4c62df761929682b33d945ffb16352dcff8.jar";

  private FixtureJarOracleControls() {}

  static void checkRetainedCrc(Path source) throws IOException {
    copyInventory(source);
    FixtureJars.validateInventory(source);

    Path jar = source.resolve(RETAINED_CRC);
    byte[] original = Files.readAllBytes(jar);
    byte[] repaired = repack(jar);
    assertReadableEntries(repaired);
    Files.write(jar, repaired);

    IOException refusal =
        assertThrows(IOException.class, () -> FixtureJars.validateInventory(source));
    assertTrue(
        refusal.getMessage().contains("retained or excluded bytes changed"), refusal.getMessage());
    assertTrue(refusal.getMessage().contains(RETAINED_CRC), refusal.getMessage());

    Files.write(jar, original);
    FixtureJars.validateInventory(source);
  }

  private static void copyInventory(Path source) throws IOException {
    for (String relative :
        List.of("engine/conformance/jars.json", "engine/conformance/jar-inputs/inventory.json")) {
      copy(source, relative);
    }
    var catalog =
        FixtureJarManifest.readJson(source.resolve("engine/conformance/jar-inputs/inventory.json"));
    for (var row : catalog.get("artifacts").array()) {
      if (!row.get("classification").text().equals("generated")) {
        copy(source, row.get("path").path());
      }
    }
  }

  private static void copy(Path source, String relative) throws IOException {
    Path target = source.resolve(relative);
    Files.createDirectories(target.getParent());
    Files.copy(REPOSITORY.resolve(relative), target);
  }

  /// Recomputes archive integrity fields while preserving each entry's payload.
  private static byte[] repack(Path source) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var input = new ZipFile(source.toFile());
        var output = new ZipOutputStream(bytes)) {
      for (ZipEntry entry : Collections.list(input.entries())) {
        var written = new ZipEntry(entry.getName());
        written.setTimeLocal(LocalDateTime.of(1980, 1, 1, 0, 0));
        output.putNextEntry(written);
        try (var payload = input.getInputStream(entry)) {
          payload.transferTo(output);
        }
        output.closeEntry();
      }
    }
    return bytes.toByteArray();
  }

  /// Reading each entry to its end checks the CRC recorded by the repack.
  private static void assertReadableEntries(byte[] bytes) throws IOException {
    try (var input = new ZipInputStream(new ByteArrayInputStream(bytes))) {
      assertNotNull(input.getNextEntry(), "the repaired archive must contain entries");
      do {
        input.transferTo(OutputStream.nullOutputStream());
      } while (input.getNextEntry() != null);
    }
  }
}

package org.assemblyengine.build.vanilla;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/// The bytes of the vanilla block pack's jar do not depend on the machine that writes them: a Linux
/// agent and a developer's Mac give the same jar, under any time zone and locale, as the
/// determinism rule requires. The class is isolated because a case changes the JVM's default time
/// zone and locale.
@Isolated
class VanillaPackBytesTest {
  // The SHA-256 of the entry class the build's JDK writes. A JDK whose class-file library lays the
  // class out differently gives other bytes, which fails here before it fails the jar check.
  private static final String ENTRY_CLASS_SHA256 =
      "90573402eaec10020e387f52b0cc4a344d530748ed20c0a4ac8a1344fe231c82";
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();

  @TempDir Path temp;

  @Test
  void theEntryClassIsTheSameBytesOnEveryRun() {
    byte[] bytes = VanillaPack.entryClass();

    assertEquals(ENTRY_CLASS_SHA256, sha256(bytes));
    // Class file version 65.0, set by the generator rather than the runtime's default version.
    assertEquals(0, bytes[4] | bytes[5]);
    assertEquals(65, ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff));
  }

  @Test
  void theZipFileIsStoredDatedAndLaidOutInAFixedOrder() throws IOException {
    byte[] jar = VanillaPack.jar(VanillaPack.parse(read(VanillaPack.SOURCE)).blocks(), snowed());
    Path file = Files.write(temp.resolve("pack.jar"), jar);

    var names = new ArrayList<String>();
    try (var zip = new ZipFile(file.toFile())) {
      zip.stream()
          .forEach(entry -> {
            names.add(entry.getName());
            assertEquals(ZipEntry.STORED, entry.getMethod(), entry.getName());
            assertEquals(
                LocalDateTime.of(1980, 1, 1, 0, 0, 2), entry.getTimeLocal(), entry.getName());
            assertNull(entry.getExtra(), entry.getName());
            assertNull(entry.getComment(), entry.getName());
          });
    }

    assertEquals(List.of("component.json", "vanilla/v1_20_1/Entry.class", "families.json"), names);
  }

  @Test
  void theJarIsTheSameUnderAnotherTimeZoneAndLocale() throws IOException {
    var blocks = VanillaPack.parse(read(VanillaPack.SOURCE)).blocks();
    var snowed = snowed();
    byte[] here = VanillaPack.jar(blocks, snowed);
    TimeZone zone = TimeZone.getDefault();
    Locale locale = Locale.getDefault();
    try {
      for (String id : List.of("Pacific/Kiritimati", "America/Adak", "UTC")) {
        for (Locale other :
            List.of(Locale.forLanguageTag("tr-TR"), Locale.forLanguageTag("ar-EG"), Locale.ROOT)) {
          TimeZone.setDefault(TimeZone.getTimeZone(id));
          Locale.setDefault(other);
          assertArrayEquals(here, VanillaPack.jar(blocks, snowed), id + " " + other);
        }
      }
    } finally {
      TimeZone.setDefault(zone);
      Locale.setDefault(locale);
    }

    assertArrayEquals(Files.readAllBytes(REPOSITORY.resolve(VanillaPack.JAR)), here);
  }

  private static String read(String path) throws IOException {
    return Files.readString(REPOSITORY.resolve(path), StandardCharsets.UTF_8);
  }

  private static Set<String> snowed() throws IOException {
    return VanillaPack.snowed(Files.readAllBytes(REPOSITORY.resolve(VanillaPack.REGISTRY)));
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every Java platform has SHA-256", e);
    }
  }
}

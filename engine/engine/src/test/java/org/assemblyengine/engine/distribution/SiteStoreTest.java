package org.assemblyengine.engine.distribution;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.registry.SiteLock;
import org.assemblyengine.engine.store.FileDurability;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the files `ae component add` reads and writes besides the registry's: when the site holds a
/// jar, when `ae.lock` is the lock the run read, and that a stored file is whole, replaces what was
/// in its place and leaves no temporary file.
class SiteStoreTest {
  private static final byte[] JAR = "a jar".getBytes(StandardCharsets.UTF_8);
  private static final Fingerprint FINGERPRINT = Fingerprint.of(JAR);

  @TempDir Path site;

  private Path jarFile() {
    return site.resolve(SiteStore.jarPath(FINGERPRINT));
  }

  // A lock the run read, with the bytes it read.
  private static SiteLock.Present read(byte[] bytes) {
    return new SiteLock.Present(
        new TreeMap<>(CodePointOrder.INSTANCE),
        new TreeMap<>(CodePointOrder.INSTANCE),
        Optional.of(bytes));
  }

  // The lock of a site that had none.
  private static SiteLock.Present readNone() {
    return new SiteLock.Present(
        new TreeMap<>(CodePointOrder.INSTANCE),
        new TreeMap<>(CodePointOrder.INSTANCE),
        Optional.empty());
  }

  @Test
  void aJarIsAtTheDigestOfItsFingerprintUnderTheComponentsDirectory() {
    assertEquals(".ae/components/" + FINGERPRINT.digits() + ".jar", SiteStore.jarPath(FINGERPRINT));
  }

  @Test
  void theSiteHoldsAJarOnlyWhenItsFileHasTheFingerprint() throws IOException {
    assertFalse(SiteStore.holds(site, FINGERPRINT));

    Files.createDirectories(jarFile().getParent());
    Files.write(jarFile(), "another jar".getBytes(StandardCharsets.UTF_8));
    assertFalse(SiteStore.holds(site, FINGERPRINT));

    Files.write(jarFile(), JAR);
    assertTrue(SiteStore.holds(site, FINGERPRINT));
  }

  // A directory in the jar's place is no jar the site holds, and is not read.
  @Test
  void aDirectoryInTheJarsPlaceIsNotAJar() throws IOException {
    Files.createDirectories(jarFile());

    assertFalse(SiteStore.holds(site, FINGERPRINT));
  }

  // A lock the run read and a lock found now are the same when their bytes are, and when neither
  // exists. Each of the four pairings of present and absent is a case of its own.
  @Test
  void theLockIsUnchangedWhenItsBytesAreTheOnesTheRunRead() throws IOException {
    byte[] lock = "{}".getBytes(StandardCharsets.UTF_8);

    assertTrue(SiteStore.unchanged(site, readNone()));

    Files.write(site.resolve("ae.lock"), lock);
    assertTrue(SiteStore.unchanged(site, read(lock)));
    assertFalse(SiteStore.unchanged(site, readNone()));
    assertFalse(SiteStore.unchanged(site, read("[]".getBytes(StandardCharsets.UTF_8))));

    Files.delete(site.resolve("ae.lock"));
    assertFalse(SiteStore.unchanged(site, read(lock)));
  }

  @Test
  void aStoredJarIsWholeAndCreatesTheDirectoryOfTheJars() throws IOException {
    SiteStore.storeJar(site, FINGERPRINT, JAR, FileDurability.SYSTEM);

    assertArrayEquals(JAR, Files.readAllBytes(jarFile()));
    assertNoTemporaryFile();
  }

  @Test
  void aFileInTheJarsPlaceWithOtherBytesIsReplaced() throws IOException {
    Files.createDirectories(jarFile().getParent());
    Files.write(jarFile(), "damaged".getBytes(StandardCharsets.UTF_8));

    SiteStore.storeJar(site, FINGERPRINT, JAR, FileDurability.SYSTEM);

    assertArrayEquals(JAR, Files.readAllBytes(jarFile()));
    assertNoTemporaryFile();
  }

  @Test
  void theLockIsWrittenWholeInPlaceOfTheOneThatWasThere() throws IOException {
    Files.createDirectories(site.resolve(".ae"));
    Files.writeString(site.resolve("ae.lock"), "old");

    SiteStore.writeLock(site, "new lock\n".getBytes(StandardCharsets.UTF_8), FileDurability.SYSTEM);

    assertEquals("new lock\n", Files.readString(site.resolve("ae.lock")));
    assertNoTemporaryFile();
  }

  private void assertNoTemporaryFile() throws IOException {
    try (Stream<Path> walk = Files.walk(site)) {
      List<String> temporary =
          walk.map(path -> path.getFileName().toString()).filter(n -> n.endsWith(".tmp")).toList();
      assertEquals(List.of(), temporary);
    }
  }
}

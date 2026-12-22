package org.assemblyengine.engine.distribution;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.registry.CarriedLibrary;
import org.assemblyengine.engine.registry.LockedLibraries;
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

  private static CarriedLibrary library() throws IOException {
    var jar = new ByteArrayOutputStream();
    try (var out = new ZipOutputStream(jar)) {
      for (String path : List.of("kits/posts.ae", "library.json")) {
        out.putNextEntry(new ZipEntry("META-INF/assembly/library/" + path));
        out.write(path.getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
      }
    }
    return CarriedLibrary.of(jar.toByteArray()).orElseThrow();
  }

  /// Forces as the system does, and gives each write to a function first.
  private static FileDurability beforeEachWrite(Write before) {
    return new FileDurability() {
      @Override
      public void force(Path path, FileChannel channel) throws IOException {
        FileDurability.SYSTEM.force(path, channel);
      }

      @Override
      public void write(Path path, byte[] bytes, StandardOpenOption... options) throws IOException {
        before.accept(path);
        FileDurability.SYSTEM.write(path, bytes, options);
      }
    };
  }

  /// What a test does before a write, which it can fail.
  @FunctionalInterface
  private interface Write {
    void accept(Path path) throws IOException;
  }

  // A path too long for the system must fail the run that stores the library, so no file is written
  // at a shorter path than the one it is later read at.
  @Test
  void aLibraryIsWrittenAtPathsNoShorterThanTheOnesItIsReadAt() throws IOException {
    CarriedLibrary library = library();
    var written = new ArrayList<Path>();

    SiteStore.storeLibrary(site, library, beforeEachWrite(written::add));

    Path directory = site.resolve(LockedLibraries.path(library.fingerprint()));
    var places = library.files().keySet().stream().map(directory::resolve).toList();
    assertEquals(places.size(), written.size());
    for (int i = 0; i < places.size(); i++) {
      assertTrue(
          written.get(i).toString().length() >= places.get(i).toString().length(),
          written.get(i) + " is shorter than " + places.get(i));
    }
  }

  // The second file fails, once the first and the directory that holds it are written.
  @Test
  void aLibraryThatCannotBeWrittenLeavesNoDirectory() throws IOException {
    CarriedLibrary library = library();
    var writes = new AtomicInteger();
    FileDurability failing =
        beforeEachWrite(_ -> {
          if (writes.incrementAndGet() == 2) {
            throw new IOException("no space left");
          }
        });

    assertThrows(EngineIoException.class, () -> SiteStore.storeLibrary(site, library, failing));

    try (Stream<Path> kept = Files.list(site.resolve(".ae/libraries"))) {
      assertEquals(List.of(), kept.toList());
    }
  }

  private void assertNoTemporaryFile() throws IOException {
    try (Stream<Path> walk = Files.walk(site)) {
      List<String> temporary =
          walk.map(path -> path.getFileName().toString()).filter(n -> n.endsWith(".tmp")).toList();
      assertEquals(List.of(), temporary);
    }
  }
}

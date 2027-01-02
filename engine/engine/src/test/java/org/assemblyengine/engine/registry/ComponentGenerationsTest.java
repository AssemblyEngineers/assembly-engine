package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.ComponentCompatibility;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.CapturedRegistration;
import org.assemblyengine.engine.solve.Guarded;
import org.assemblyengine.engine.store.RegistryFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the generation cache with actual component archives and executable loads.
class ComponentGenerationsTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "components", "fresh-load");

  @TempDir Path site;
  @TempDir Path external;

  @Test
  void archiveChecksCannotReturnAVerdictForAReplacedLock() throws Exception {
    lay();
    var files = RegistryFiles.original(site);
    Path lock = site.resolve(files.lock());
    var expected = Fingerprint.of(Files.readAllBytes(lock));
    var original = ComponentRegistry.latch;
    try {
      ComponentRegistry.latch =
          new ComponentRegistry.Latch() {
            @Override
            public void captured() {
              try {
                Files.writeString(lock, " ", StandardOpenOption.APPEND);
              } catch (IOException failure) {
                throw new AssertionError(failure);
              }
            }
          };
      assertEquals(
          new ComponentCompatibility.Changed(), ComponentRegistry.compatibility(files, expected));
    } finally {
      ComponentRegistry.latch = original;
    }
    assertEquals(
        new ComponentCompatibility.Compatible(List.of()),
        ComponentRegistry.compatibility(files, Fingerprint.of(Files.readAllBytes(lock))));
  }

  @Test
  void disappearingArchiveBlocksOnlyItsComponentAndStillChecksTheLock() throws Exception {
    Path jar = lay();
    var files = RegistryFiles.original(site);
    Path lock = site.resolve(files.lock());
    var expected = Fingerprint.of(Files.readAllBytes(lock));
    byte[] bytes = Files.readAllBytes(jar);
    var original = ComponentRegistry.latch;
    try {
      ComponentRegistry.latch = removeArchive(lock, false);
      var missing =
          (ComponentCompatibility.Compatible) ComponentRegistry.compatibility(files, expected);
      assertEquals(1, missing.blocked().size());
      assertEquals(Cause.MISSING, missing.blocked().getFirst().finding().cause());
      Files.write(jar, bytes);
      ComponentRegistry.latch = removeArchive(lock, true);
      assertEquals(
          new ComponentCompatibility.Changed(), ComponentRegistry.compatibility(files, expected));
    } finally {
      ComponentRegistry.latch = original;
    }
  }

  /// Remove the file only once the read has passed its regular file check.
  private static ComponentRegistry.Latch removeArchive(Path lock, boolean changeLock) {
    return new ComponentRegistry.Latch() {
      @Override
      public void readingArchive(Path path) {
        try {
          Files.delete(path);
          if (changeLock) {
            Files.writeString(lock, " ", StandardOpenOption.APPEND);
          }
        } catch (IOException failure) {
          throw new AssertionError(failure);
        }
      }
    };
  }

  @Test
  void anArchiveLookupFailureIsNotEvidenceOfAbsence() throws Exception {
    Path jar = lay();
    var files = RegistryFiles.original(site);
    var expected = Fingerprint.of(Files.readAllBytes(site.resolve(files.lock())));
    Files.delete(jar);
    Files.createSymbolicLink(jar, jar.getFileName());
    assertThrows(EngineIoException.class, () -> ComponentRegistry.compatibility(files, expected));
  }

  @Test
  void captureReusesOnlyTheSameLockAndJarInputs() throws Exception {
    Path jar = lay();
    var session = new ComponentRegistry.Session();
    try (var first = session.inspect(site)) {
      Object original = generation(first);
      Files.writeString(site.resolve("unrelated.txt"), "changed");
      try (var same = session.inspect(site)) {
        assertSame(original, generation(same));
        assertNotSame(
            ((Outcome.Done<Loaded>) first.outcome()).value().registrations().getFirst(),
            ((Outcome.Done<Loaded>) same.outcome()).value().registrations().getFirst());
      }

      Files.writeString(site.resolve("ae.lock"), " ", StandardOpenOption.APPEND);
      Object lockGeneration;
      try (var changedLock = session.inspect(site)) {
        lockGeneration = generation(changedLock);
        assertNotSame(original, lockGeneration);
        assertTrue(changedLock.outcome() instanceof Outcome.Done<?>);
      }
      Files.write(jar, new byte[] {1});
      try (var changed = session.inspect(site)) {
        Object changedGeneration = generation(changed);
        assertNotSame(original, changedGeneration);
        assertNotSame(lockGeneration, changedGeneration);
        assertTrue(changed.outcome() instanceof Outcome.Refused<?>);
        Files.delete(jar);
        try (var missing = session.inspect(site)) {
          assertTrue(missing.outcome() instanceof Outcome.Refused<?>);
          assertNotSame(changedGeneration, generation(missing));
        }
      }
      Files.writeString(site.resolve("ae.lock"), "{");
      try (var invalidLock = session.inspect(site)) {
        assertTrue(invalidLock.outcome() instanceof Outcome.Refused<?>);
        assertNotSame(original, generation(invalidLock));
      }
      Files.delete(site.resolve("ae.lock"));
      try (var missingLock = session.inspect(site)) {
        assertNotSame(original, generation(missingLock));
        assertTrue(missingLock.outcome() instanceof Outcome.Done<?>);
      }
    }
  }

  @Test
  void externalJarIdentityIncludesItsNormalizedTarget() throws Exception {
    Path jar = lay();
    byte[] bytes = Files.readAllBytes(jar);
    Path first = Files.write(external.resolve("first.jar"), bytes);
    Path second = Files.write(external.resolve("second.jar"), bytes);
    Files.createDirectory(external.resolve("nested"));
    Files.delete(jar);
    Files.createSymbolicLink(jar, external.resolve("nested/../first.jar"));

    var session = new ComponentRegistry.Session();
    try (var firstCapture = session.inspect(site)) {
      assertTrue(firstCapture.jarBytes().containsKey(first.toRealPath().toUri().toString()));
      Files.delete(jar);
      Files.createSymbolicLink(jar, second);
      try (var secondCapture = session.inspect(site)) {
        assertTrue(secondCapture.jarBytes().containsKey(second.toRealPath().toUri().toString()));
        assertNotSame(generation(firstCapture), generation(secondCapture));
      }
    }
  }

  @Test
  void finalCheckRefusesAnExternalLinkRedirectedToAnotherLockedArchive() throws Exception {
    var links = linkedArchives();
    var result = compile();
    Engine.guardedBinding(result);
    Engine.verifyGuardedComponents(site, result);
    Files.delete(links.first());
    Files.createSymbolicLink(links.first(), links.second().toRealPath());
    assertThrows(
        IllegalArgumentException.class, () -> Engine.verifyGuardedComponents(site, result));
  }

  @Test
  void finalCheckRefusesSwappedExternalLinksEvenWithTheSameTargets() throws Exception {
    var links = linkedArchives();
    var result = compile();
    Engine.guardedBinding(result);
    Engine.verifyGuardedComponents(site, result);
    Path first = links.first().toRealPath();
    Path second = links.second().toRealPath();
    Files.delete(links.first());
    Files.delete(links.second());
    Files.createSymbolicLink(links.first(), second);
    Files.createSymbolicLink(links.second(), first);
    assertThrows(
        IllegalArgumentException.class, () -> Engine.verifyGuardedComponents(site, result));
  }

  /// Two distinct locked archives, each reached through its own external link.
  private record Links(Path first, Path second) {}

  /// Capture both external targets even though the design uses only the first component.
  private Links linkedArchives() throws IOException {
    Path first = lay();
    Path other = FIXTURE.resolveSibling("shapes-optional-choice");
    var components =
        new TreeMap<>(Engine.capturedComponents(Files.readAllBytes(site.resolve("ae.lock"))));
    components.putAll(Engine.capturedComponents(Files.readAllBytes(other.resolve("ae.lock"))));
    Files.writeString(
        site.resolve("ae.lock"),
        """
        {"components":{"fixture.fresh":"%s","fixture.declared":"%s"},"libraries":{}}
        """
            .formatted(components.get("fixture.fresh"), components.get("fixture.declared")));
    String path = Jar.path(new Fingerprint(components.get("fixture.declared")));
    Path second = site.resolve(path);
    Path firstTarget = Files.move(first, external.resolve("first.jar"));
    Path secondTarget = Files.copy(other.resolve(path), external.resolve("second.jar"));
    return new Links(
        Files.createSymbolicLink(first, firstTarget),
        Files.createSymbolicLink(second, secondTarget));
  }

  @Test
  void capturedRegistrationAndPartsShareOneFreshLoader() throws Exception {
    Path jar = lay();
    EditorResult.RegisteredLoad capture;
    try (var inspection = new ComponentRegistry.Session().inspect(site)) {
      Loaded loaded = ((Outcome.Done<Loaded>) inspection.outcome()).value();
      var fingerprints = new TreeMap<String, String>();
      loaded
          .fingerprints()
          .orElseThrow()
          .forEach((id, fingerprint) -> fingerprints.put(id, fingerprint.text()));
      var jars = new TreeMap<String, EditorResult.Source>();
      inspection
          .jarBytes()
          .forEach((path, bytes) -> jars.put(path, new EditorResult.Source(bytes)));
      capture =
          new EditorResult.RegisteredLoad(
              fingerprints,
              List.of(),
              inspection.lockBytes(),
              Optional.of(jars),
              Optional.of(Map.of()));
    }
    Files.write(jar, new byte[] {0});
    var first = ComponentRegistry.capturedGeneration(capture, Map.of()).orElseThrow();
    var second = ComponentRegistry.capturedGeneration(capture, Map.of()).orElseThrow();
    var registration =
        first.loaded().registrations().stream()
            .filter(candidate -> candidate.name().equals("pile"))
            .findFirst()
            .orElseThrow();
    var lowerer = ((Lowers.Forms) registration.lowers()).lowerer();
    Field target = Guarded.class.getDeclaredField("target");
    target.setAccessible(true);
    Object componentLowerer = lowerer;
    while (Proxy.isProxyClass(componentLowerer.getClass())) {
      componentLowerer = target.get(Proxy.getInvocationHandler(componentLowerer));
    }
    assertSame(first.parts().getFirst().engine(), componentLowerer.getClass().getClassLoader());
    assertNotSame(first.parts().getFirst().engine(), second.parts().getFirst().engine());
    assertTrue(
        ComponentRegistry.capturedGeneration(
                new EditorResult.RegisteredLoad(
                    capture.fingerprints(),
                    List.of(),
                    capture.lockBytes(),
                    Optional.of(Map.of()),
                    Optional.of(Map.of())),
                Map.of())
            .isEmpty());
  }

  @Test
  void oneReviewChecksIdenticalArchivesOnceAndRunsFreshRegistrations() throws Exception {
    lay();
    var first = compile();
    var second = compile();
    var checks = new AtomicInteger();
    var registrations = new AtomicInteger();
    var original = ComponentRegistry.latch;
    ComponentRegistry.latch =
        new ComponentRegistry.Latch() {
          @Override
          public void verifying() {
            checks.incrementAndGet();
          }

          @Override
          public void registering() {
            registrations.incrementAndGet();
          }
        };
    try {
      Engine.sharingPhysicalReplay(() -> {
        var a = generation(first);
        var b = generation(second);
        assertNotSame(a.parts().getFirst().engine(), b.parts().getFirst().engine());
        Engine.guardedBinding(second);
        assertEquals(1, checks.get());
        assertEquals(3, registrations.get());
        return null;
      });
      Engine.sharingPhysicalReplay(() -> generation(first));
      assertEquals(2, checks.get());
      assertEquals(4, registrations.get());
    } finally {
      ComponentRegistry.latch = original;
    }
  }

  @Test
  void replacementDuringFinalRegistrationRefusesTheReviewEvenWithSameSizeAndTime()
      throws Exception {
    Path jar = lay();
    var first = compile();
    var last = compile();
    var bytes = Files.readAllBytes(jar);
    var changed = bytes.clone();
    changed[0] ^= 1;
    FileTime modified = Files.getLastModifiedTime(jar);
    var original = ComponentRegistry.latch;
    try {
      Engine.sharingPhysicalReplay(() -> {
        Engine.guardedBinding(first);
        ComponentRegistry.latch =
            new ComponentRegistry.Latch() {
              @Override
              public void registering() {
                try {
                  Files.write(jar, changed);
                  Files.setLastModifiedTime(jar, modified);
                } catch (IOException failure) {
                  throw new AssertionError(failure);
                }
              }
            };
        Engine.guardedBinding(last);
        assertEquals(bytes.length, Files.size(jar));
        assertEquals(modified, Files.getLastModifiedTime(jar));
        var refusal =
            assertThrows(
                IllegalArgumentException.class, () -> Engine.verifyGuardedComponents(site, last));
        assertEquals("changed components during solve review", refusal.getMessage());
        return null;
      });
    } finally {
      ComponentRegistry.latch = original;
    }
    Files.write(jar, bytes);
    Engine.verifyGuardedComponents(site, last);
  }

  /// Capture a new copy of the component inputs each time.
  private EditorResult compile() throws IOException {
    Files.writeString(
        site.resolve("site.ae"),
        """
        site yard {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, -8, 0] max = [47, 15, 15] }
          uses = ["fixture.fresh"]
        }
        """);
    return new Engine(site).compileForEditor(EditorInputs.NONE, Map.of());
  }

  private static ComponentRegistry.CapturedGeneration generation(EditorResult result)
      throws EngineIoException {
    var load = result.bound().orElseThrow().registeredLoad().orElseThrow();
    return CapturedRegistration.generation(load, result.metadata().orElseThrow()).orElseThrow();
  }

  @Test
  void interruptionDoesNotReleaseAnActiveCapture() throws Exception {
    Path jar = lay();
    var session = new ComponentRegistry.Session();
    var acquired = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    var inspection = new AtomicReference<ComponentRegistry.Inspection>();
    var failure = new AtomicReference<EngineIoException>();
    Thread worker =
        Thread.ofPlatform()
            .start(() -> {
              try (var active = session.inspect(site)) {
                inspection.set(active);
                acquired.countDown();
                while (true) {
                  try {
                    finish.await();
                    break;
                  } catch (InterruptedException ignored) {
                    // The work owns its inputs until it exits despite an interrupt request.
                  }
                }
              } catch (EngineIoException error) {
                failure.set(error);
                acquired.countDown();
              }
            });

    try {
      assertTrue(acquired.await(10, TimeUnit.SECONDS));
      assertNull(failure.get());
      Object original = generation(inspection.get());
      Files.write(jar, new byte[] {1});
      try (var newer = session.inspect(site)) {
        assertNotSame(original, generation(newer));
        worker.interrupt();
        assertTrue(generations(session).containsValue(original));
      }
    } finally {
      finish.countDown();
      worker.join(10_000);
    }
    assertFalse(worker.isAlive());
    assertNull(failure.get());
    assertEquals(1, generations(session).size());
  }

  /// Copies a real locked component and returns its archive path.
  private Path lay() throws IOException {
    Files.copy(FIXTURE.resolve("ae.lock"), site.resolve("ae.lock"));
    Path components = site.resolve(".ae/components");
    Files.createDirectories(components);
    try (Stream<Path> jars = Files.list(FIXTURE.resolve(".ae/components"))) {
      Path source = jars.findFirst().orElseThrow();
      return Files.copy(source, components.resolve(source.getFileName()));
    }
  }

  private static Object generation(ComponentRegistry.Inspection inspection) throws Exception {
    Field field = ComponentRegistry.Inspection.class.getDeclaredField("generation");
    field.setAccessible(true);
    return field.get(inspection);
  }

  private static Map<?, ?> generations(ComponentRegistry.Session session) throws Exception {
    Field field = ComponentRegistry.Session.class.getDeclaredField("generations");
    field.setAccessible(true);
    return (Map<?, ?>) field.get(session);
  }
}

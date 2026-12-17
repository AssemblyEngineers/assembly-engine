package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the generation cache with actual component archives and executable loads.
class ComponentGenerationsTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "components", "fresh-load");

  @TempDir Path site;
  @TempDir Path external;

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

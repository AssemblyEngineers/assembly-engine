package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionEffectsTest {
  @TempDir Path site;

  @Test
  void rejectsMissingAndUnknownEffectSignatures() throws Exception {
    var expected = List.of("open(Ljava/lang/String;)V");
    SessionEffects.requireTargets("target", expected, expected);

    var missing =
        assertThrows(
            java.io.IOException.class,
            () -> SessionEffects.requireTargets("target", expected, List.of()));
    assertTrue(missing.getMessage().contains("effect target is unavailable"));
    var unknown =
        assertThrows(
            java.io.IOException.class,
            () ->
                SessionEffects.requireTargets(
                    "target", expected, List.of("open(Ljava/lang/String;)V", "open(I)V")));
    assertTrue(unknown.getMessage().contains("unsupported effect target"));
  }

  @Test
  void rejectsUnresolvedPathsAndAnUnavailableRuntime() throws Exception {
    Files.createSymbolicLink(site.resolve("loop"), Path.of("loop"));
    var effects = new SessionEffects(site);

    assertThrows(
        java.io.IOException.class, () -> effects.forbiddenRead(Path.of("loop/servers.json")));
    assertThrows(java.io.IOException.class, () -> effects.forbiddenWrite(Path.of("loop/output")));
    assertThrows(java.io.IOException.class, () -> SessionEffects.requireRuntime(List.of()));
  }

  @Test
  void rejectsTruncatedObservedPathBytes() {
    var bytes =
        (com.sun.jdi.ArrayReference)
            java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {com.sun.jdi.ArrayReference.class},
                (_, method, _) ->
                    switch (method.getName()) {
                      case "length" -> 1;
                      case "getValue" -> null;
                      default -> throw new AssertionError(method.getName());
                    });

    var failure = assertThrows(java.io.IOException.class, () -> SessionEffects.bytes(bytes));
    assertTrue(failure.getMessage().contains("non-byte element"));
  }

  @Test
  void refusesAnEffectEntryWhoseFrameIsLostToATargetDisconnect() throws Exception {
    var type = stub(com.sun.jdi.ReferenceType.class, "name", "java.io.FileOutputStream");
    var method = stub(com.sun.jdi.Method.class, "name", "open");
    var location = stub(com.sun.jdi.Location.class, "declaringType", type, "method", method);
    var thread =
        (com.sun.jdi.ThreadReference)
            java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {com.sun.jdi.ThreadReference.class},
                (_, called, _) -> {
                  if (called.getName().equals("frame")) {
                    throw new com.sun.jdi.VMDisconnectedException();
                  }
                  throw new AssertionError(called.getName());
                });
    var event =
        stub(com.sun.jdi.event.BreakpointEvent.class, "location", location, "thread", thread);

    var failure =
        assertThrows(java.io.IOException.class, () -> new SessionEffects(site).observe(event, 1));

    assertEquals("cannot classify effect entry", failure.getMessage());
    assertTrue(failure.getCause() instanceof com.sun.jdi.VMDisconnectedException);
  }

  /// Answers each named no-argument method with its paired value and refuses every other call.
  private <T> T stub(Class<T> type, Object... answers) {
    return type.cast(
        java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {type},
            (_, called, _) -> {
              for (int index = 0; index < answers.length; index += 2) {
                if (called.getName().equals(answers[index])) {
                  return answers[index + 1];
                }
              }
              throw new AssertionError(called.getName());
            }));
  }

  @Test
  void resolvesRelativePathsLinksAndAllowedBoundaries() throws Exception {
    Files.createDirectories(site.resolve(".ae/jobs"));
    Files.createDirectories(site.resolve(".ae/scene"));
    Files.writeString(site.resolve("servers.json"), "private");
    Files.createSymbolicLink(site.resolve("alias"), Path.of("."));
    Files.createSymbolicLink(site.resolve(".ae/jobs/escape"), Path.of("../.."));
    Files.createLink(site.resolve("hard-link"), site.resolve("servers.json"));
    var effects = new SessionEffects(site);

    assertTrue(effects.forbiddenRead(Path.of("alias/servers.json")));
    assertTrue(effects.forbiddenRead(Path.of("hard-link")));
    assertTrue(effects.forbiddenWrite(Path.of(".ae/jobs/escape/temporary")));
    assertTrue(effects.forbiddenWrite(Path.of("alias/temporary")));
    assertFalse(effects.forbiddenWrite(Path.of(".ae/jobs/new/result")));
    assertFalse(effects.forbiddenWrite(Path.of(".ae/scene/new/result")));
    assertTrue(effects.forbiddenWrite(Path.of(".ae/jobs-sibling/result")));
  }

  @Test
  void recordsRealTransientFrontEffectsAndASeparateConnection() throws Exception {
    Files.writeString(site.resolve("servers.json"), "private");
    Files.createSymbolicLink(site.resolve("alias"), Path.of("."));
    Files.createDirectories(site.resolve(".ae/jobs"));
    Files.createDirectories(site.resolve(".ae/scene"));
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(EffectTarget.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    try (var endpoint = new ServerSocket(0)) {
      endpoint.setSoTimeout(30000);
      var command =
          List.of(
              java,
              "-cp",
              classes,
              EffectTarget.class.getName(),
              Integer.toString(endpoint.getLocalPort()),
              site.getParent().toString());
      try (var observer =
          new LspOperationObserver(command, site, Duration.ofSeconds(30), null, true)) {
        try (var connected = endpoint.accept()) {
          assertEquals(7, connected.getInputStream().read());
        }
        assertTrue(observer.process().waitFor(30, TimeUnit.SECONDS));
        assertTrue(observer.process().exitValue() == 0);
        List<String> effects = observer.entries();
        assertTrue(
            effects.stream()
                .anyMatch(value ->
                    value.contains("front: servers read") && value.contains("servers.json")));
        assertTrue(
            effects.stream()
                .anyMatch(
                    value -> value.contains("front: site write") && value.contains("temporary")));
        assertTrue(
            effects.stream()
                .anyMatch(
                    value -> value.contains("front: site write") && value.contains("renamed")));
        assertTrue(
            effects.stream()
                .anyMatch(
                    value -> value.contains("site write rename") && value.contains("site-link")));
        assertTrue(
            effects.stream()
                .anyMatch(value ->
                    value.contains("site write unlink") && value.contains("renamed-link")));
        assertTrue(effects.stream().anyMatch(value -> value.contains("front: network connection")));
        assertFalse(
            effects.stream()
                .anyMatch(value -> value.contains("site write") && value.contains(".ae/jobs")));
        assertFalse(
            effects.stream()
                .anyMatch(value -> value.contains("site write") && value.contains(".ae/scene")));
        assertFalse(Files.exists(site.resolve("temporary")));
        assertFalse(Files.exists(site.resolve("renamed")));
      }
    }
  }

  @Test
  void attributesRealForbiddenEffectsToTheLaunchedChild() throws Exception {
    Files.writeString(site.resolve("servers.json"), "private");
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(EffectChild.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    var childCommand =
        List.of(
            java, "-cp", classes, EffectChild.class.getName(), site.resolve("entry-0").toString());
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            LspOperationObserverTest.Front.class.getName() + "#main",
            EffectChild.class.getName(),
            List.of(childCommand));
    var front =
        List.of(
            java,
            "-cp",
            classes,
            LspOperationObserverTest.Front.class.getName(),
            site.toString(),
            "1",
            EffectChild.class.getName(),
            "normal");
    try (var observer =
        new LspOperationObserver(front, site, Duration.ofSeconds(30), descendants, true)) {
      var child = observer.awaitChild();
      child.release();
      assertTrue(observer.process().waitFor(30, TimeUnit.SECONDS));
      assertEquals(0, observer.process().exitValue());
      List<String> effects = observer.entries();
      assertTrue(
          effects.stream()
              .anyMatch(value ->
                  value.contains("child: servers read") && value.contains("servers.json")));
      assertTrue(
          effects.stream()
              .anyMatch(value -> value.contains("child: site write") && value.contains("entry-0")));
      assertFalse(Files.exists(site.resolve("entry-0")));
    }
  }

  @Test
  void rejectsSuccessfulFrontAfterRealForbiddenChildEffects() throws Exception {
    Files.writeString(site.resolve("servers.json"), "private");
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(EffectChild.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    var child =
        List.of(
            java, "-cp", classes, EffectChild.class.getName(), site.resolve("entry-0").toString());
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            QuietFront.class.getName() + "#main", EffectChild.class.getName(), List.of(child));
    var front =
        List.of(
            java, "-cp", classes, QuietFront.class.getName(), site.resolve("entry-0").toString());
    try (var process =
        new LspRuntimeProcess(
            front,
            site,
            Duration.ofSeconds(30),
            LspRuntimeProcess.Observation.ISOLATED,
            descendants)) {
      List<String> recorded = process.compileControl().entries();
      assertTrue(recorded.stream().anyMatch(value -> value.contains("child: servers read")));
      assertTrue(recorded.stream().anyMatch(value -> value.contains("child: site write")));
      var failure = assertThrows(java.io.IOException.class, () -> process.requireExit(0));
      assertTrue(failure.getMessage().contains("child: servers read"), failure.toString());
      assertTrue(failure.getMessage().contains("child: site write"), failure.toString());
      assertFalse(Files.exists(site.resolve("entry-0")));
    }
  }

  @Test
  void rejectsAProcessLaunchedByAnObservedChild() throws Exception {
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(Spawner.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    var child =
        List.of(java, "-cp", classes, Spawner.class.getName(), site.resolve("entry-0").toString());
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            LspOperationObserverTest.Front.class.getName() + "#main",
            Spawner.class.getName(),
            List.of(child));
    var front =
        List.of(
            java,
            "-cp",
            classes,
            LspOperationObserverTest.Front.class.getName(),
            site.toString(),
            "1",
            Spawner.class.getName(),
            "normal");
    try (var observer =
        new LspOperationObserver(front, site, Duration.ofSeconds(30), descendants, true)) {
      var observedChild = observer.awaitChild();
      observedChild.release();
      var failure = assertThrows(java.io.IOException.class, observedChild::entries);
      assertTrue(failure.getCause().getMessage().contains("unobserved process launch"));
    }
  }

  @Test
  void rejectsExplicitNonzeroChildExit() throws Exception {
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(ExitChild.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    var child =
        List.of(
            java, "-cp", classes, ExitChild.class.getName(), site.resolve("entry-0").toString());
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            LspOperationObserverTest.Front.class.getName() + "#main",
            ExitChild.class.getName(),
            List.of(child));
    var front =
        List.of(
            java,
            "-cp",
            classes,
            LspOperationObserverTest.Front.class.getName(),
            site.toString(),
            "1",
            ExitChild.class.getName(),
            "normal");
    try (var observer =
        new LspOperationObserver(front, site, Duration.ofSeconds(30), descendants, true)) {
      var observedChild = observer.awaitChild();
      observedChild.release();
      var failure = assertThrows(java.io.IOException.class, observedChild::entries);
      assertTrue(failure.getCause().getMessage().contains("abnormal exit: 7"));
    }
  }

  @Test
  void attributesASeparateConnectionToTheChild() throws Exception {
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(NetworkChild.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    var child =
        List.of(
            java, "-cp", classes, NetworkChild.class.getName(), site.resolve("entry-0").toString());
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            LspOperationObserverTest.Front.class.getName() + "#main",
            NetworkChild.class.getName(),
            List.of(child));
    var front =
        List.of(
            java,
            "-cp",
            classes,
            LspOperationObserverTest.Front.class.getName(),
            site.toString(),
            "1",
            NetworkChild.class.getName(),
            "normal");
    try (var endpoint = new ServerSocket(0)) {
      endpoint.setSoTimeout(30000);
      Files.writeString(site.resolve("port"), Integer.toString(endpoint.getLocalPort()));
      try (var observer =
          new LspOperationObserver(front, site, Duration.ofSeconds(30), descendants, true)) {
        observer.awaitChild().release();
        try (var connected = endpoint.accept()) {
          assertEquals(7, connected.getInputStream().read());
        }
        assertTrue(observer.process().waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, observer.process().exitValue());
        assertTrue(
            observer.entries().stream()
                .anyMatch(value -> value.contains("child: network connection")));
      }
    }
  }

  @Test
  void rejectsAnUnresolvableDescriptorBeforeARealRelativeRead() throws Exception {
    Files.writeString(site.resolve("servers.json"), "private");
    boolean supported;
    try (var stream = Files.newDirectoryStream(site)) {
      supported = stream instanceof SecureDirectoryStream<?>;
    }
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(SecureTarget.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    var command = List.of(java, "-cp", classes, SecureTarget.class.getName());
    try (var observer =
        new LspOperationObserver(command, site, Duration.ofSeconds(30), null, true)) {
      if (!supported) {
        assertTrue(observer.process().waitFor(30, TimeUnit.SECONDS));
        assertTrue(observer.process().exitValue() != 0);
        assertFalse(Files.exists(site.resolve("read-completed")));
      } else if (System.getProperty("os.name").startsWith("Mac")) {
        var failure =
            org.junit.jupiter.api.Assertions.assertThrows(
                java.io.IOException.class, observer::entries);
        assertTrue(failure.getCause() instanceof java.nio.file.NoSuchFileException);
        assertTrue(failure.getCause().getMessage().contains("/proc/"));
        assertFalse(Files.exists(site.resolve("read-completed")));
      } else {
        assertTrue(observer.process().waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, observer.process().exitValue());
        assertTrue(
            observer.entries().stream()
                .anyMatch(
                    value -> value.contains("servers read") && value.contains("servers.json")));
        assertTrue(Files.exists(site.resolve("read-completed")));
      }
    }
  }

  public static final class EffectTarget {
    public static void main(String[] args) throws Exception {
      Files.readString(Path.of("alias/servers.json"));
      try (var input = new java.io.FileInputStream("servers.json")) {
        input.read();
      }
      Files.writeString(Path.of("temporary"), "effect");
      Files.move(Path.of("temporary"), Path.of("renamed"));
      Files.delete(Path.of("renamed"));
      Files.createSymbolicLink(Path.of("site-link"), Path.of(args[1]));
      Files.move(Path.of("site-link"), Path.of("renamed-link"));
      Files.delete(Path.of("renamed-link"));
      Files.writeString(Path.of(".ae/jobs/allowed"), "allowed");
      Files.writeString(Path.of(".ae/scene/allowed"), "allowed");
      try (var socket = new Socket("127.0.0.1", Integer.parseInt(args[0]))) {
        socket.getOutputStream().write(7);
      }
    }
  }

  public static final class EffectChild {
    public static void main(String[] args) throws Exception {
      Files.readString(Path.of("servers.json"));
      Files.writeString(Path.of(args[0]), "effect");
      Files.delete(Path.of(args[0]));
    }
  }

  public static final class SecureTarget {
    public static void main(String[] args) throws Exception {
      try (var stream = Files.newDirectoryStream(Path.of("."))) {
        if (!(stream instanceof SecureDirectoryStream<Path> secure)) {
          throw new IllegalStateException("secure directory stream is unavailable");
        }
        try (var channel =
            secure.newByteChannel(Path.of("servers.json"), Set.of(StandardOpenOption.READ))) {
          channel.read(java.nio.ByteBuffer.allocate(1));
        }
      }
      Files.writeString(Path.of("read-completed"), "unexpected");
    }
  }

  public static final class QuietFront {
    public static void main(String[] args) throws Exception {
      String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
      var command =
          new java.util.ArrayList<>(
              List.of(
                  java,
                  "-cp",
                  System.getProperty("java.class.path"),
                  EffectChild.class.getName(),
                  args[0]));
      if (new ProcessBuilder(command).inheritIO().start().waitFor() != 0) {
        throw new IllegalStateException("child failed");
      }
    }
  }

  public static final class Spawner {
    public static void main(String[] args) throws Exception {
      new ProcessBuilder(
              Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-version")
          .start();
    }
  }

  public static final class ExitChild {
    public static void main(String[] args) {
      System.exit(7);
    }
  }

  public static final class NetworkChild {
    public static void main(String[] args) throws Exception {
      int port = Integer.parseInt(Files.readString(Path.of("port")));
      try (var socket = new Socket("127.0.0.1", port)) {
        socket.getOutputStream().write(7);
      }
    }
  }
}

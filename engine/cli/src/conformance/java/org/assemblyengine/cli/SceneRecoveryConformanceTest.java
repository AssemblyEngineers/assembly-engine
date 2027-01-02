package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongPredicate;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.render.scene.SceneStore;
import org.assemblyengine.lsp.LspProtocol;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Runs the scene recovery decisions and process scenarios from their fixtures.
class SceneRecoveryConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path RECOVERY = FIXTURES.resolve("scene-recovery");
  private static final Path GRID = FIXTURES.resolve("scene-tiles/grid-negative");
  private static final String TILE =
      "3fe6dab91889bb6f623e6a6c7fb15080cca5b5850e1b0822cc428492ff8d792d.json";
  private static final byte[] ORIGINAL = "original".getBytes(StandardCharsets.UTF_8);
  private static final byte[] STALE = "stale".getBytes(StandardCharsets.UTF_8);
  private static final long TIMEOUT = 30;

  @TempDir Path work;

  @TestFactory
  Stream<DynamicTest> everyRecoveryDecision() throws IOException {
    List<String[]> cases = rows("cases.txt");
    assertFalse(cases.isEmpty());
    return cases.stream().map(row -> dynamicTest(row[0], () -> decision(row)));
  }

  @TestFactory
  Stream<DynamicTest> everyProcessScenario() throws IOException {
    List<String[]> scenarios = rows("scenarios.txt");
    assertFalse(scenarios.isEmpty());
    return scenarios.stream().map(row -> dynamicTest(row[0], () -> scenario(row)));
  }

  /// Reads every non-comment fixture row without discarding unknown rows.
  private static List<String[]> rows(String file) throws IOException {
    try (Stream<String> lines = Files.lines(RECOVERY.resolve(file))) {
      return lines
          .filter(line -> !line.isBlank() && !line.startsWith("#"))
          .map(
              line -> Arrays.stream(line.split("\\|", -1)).map(String::trim).toArray(String[]::new))
          .toList();
    }
  }

  /// Applies the fixture's owner state and checks its path and outcome.
  private void decision(String[] row) throws Exception {
    assertEquals(6, row.length);
    Path root = Files.createDirectories(work.resolve("case-" + row[0]));
    Path scene = root.resolve(".ae/scene");
    Path control = Files.createDirectories(root.resolve("control"));
    Path outside = Files.write(root.resolve("outside"), ORIGINAL);
    if (row[2].equals("scene-link")) {
      Files.createDirectories(scene.getParent());
      Path external = Files.createDirectories(root.resolve("external"));
      Files.write(external.resolve("sentinel"), ORIGINAL);
      Files.createSymbolicLink(scene, external);
    } else {
      Files.createDirectories(scene);
    }
    Path subject = row[1].equals(".ae/scene") ? scene : scene.resolve(row[1]);
    switch (row[2]) {
      case "file", "remove-error" -> {
        Files.createDirectories(subject.getParent());
        Files.write(subject, ORIGINAL);
      }
      case "directory" -> Files.createDirectory(subject);
      case "link" -> Files.createSymbolicLink(subject, outside);
      case "list-error", "scene-link" -> {}
      default -> throw new AssertionError("unknown kind: " + row[2]);
    }
    LongPredicate owner =
        switch (row[3]) {
          case "dead" -> pid -> false;
          case "live" -> pid -> true;
          case "unknown" ->
              pid -> {
                throw new SecurityException("unknown");
              };
          default -> throw new AssertionError("unknown owner: " + row[3]);
        };
    String mode =
        switch (row[2]) {
          case "remove-error" -> "fail-delete";
          case "list-error" -> "fail-list";
          default -> "normal";
        };
    Path wrapped = RecoveryFileSystem.wrap(root, control, mode);
    var store = new SceneStore(wrapped);
    if (row[4].equals("error")) {
      EngineIoException failure = assertThrows(EngineIoException.class, () -> store.recover(owner));
      String expected = row[1].equals(".ae/scene") ? row[1] : ".ae/scene/" + row[1];
      assertEquals(expected, failure.path());
      assertSame(RecoveryFileSystem.injected(wrapped), failure.getCause());
    } else {
      store.recover(owner);
      assertEquals(row[4].equals("keep"), Files.exists(subject, LinkOption.NOFOLLOW_LINKS));
      if (row[2].equals("file") && row[4].equals("keep")) {
        assertArrayEquals(ORIGINAL, Files.readAllBytes(subject));
      }
      if (row[2].equals("link")) {
        assertTrue(Files.isSymbolicLink(subject));
        assertArrayEquals(ORIGINAL, Files.readAllBytes(outside));
      }
      if (row[2].equals("scene-link")) {
        assertTrue(Files.isSymbolicLink(scene));
        assertArrayEquals(ORIGINAL, Files.readAllBytes(scene.resolve("sentinel")));
      }
    }
  }

  @Test
  void recoveryNeedsOnlySearchPermissionOnParent() throws Exception {
    Path root = Files.createDirectories(work.resolve("search-only-site"));
    Path scene = Files.createDirectories(root.resolve(".ae/scene"));
    Path scratch = Files.write(scene.resolve("scratch-123-0-0.tmp"), ORIGINAL);
    Path control = Files.createDirectories(work.resolve("search-only-control"));

    Path parent = scene.getParent();
    // Where folders have no Unix permissions, only the wrapped file system refuses the listing.
    boolean unix = parent.getFileSystem().supportedFileAttributeViews().contains("posix");
    Set<PosixFilePermission> originalPermissions =
        unix ? Files.getPosixFilePermissions(parent) : Set.of();
    Set<PosixFilePermission> searchOnly =
        Set.of(
            PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_EXECUTE);
    try {
      if (unix) Files.setPosixFilePermissions(parent, searchOnly);
      var store = new SceneStore(RecoveryFileSystem.wrap(root, control, "search-only-parent"));
      store.recover(pid -> false);

      assertFalse(Files.exists(scratch, LinkOption.NOFOLLOW_LINKS));
    } finally {
      if (unix) Files.setPosixFilePermissions(parent, originalPermissions);
    }
  }

  @Test
  void sceneDirectorySwapDoesNotDeleteOutsideScratch() throws Exception {
    Path root = Files.createDirectories(work.resolve("swap-site"));
    Path scene = Files.createDirectories(root.resolve(".ae/scene"));
    Path control = Files.createDirectories(work.resolve("swap-control"));
    Path outside = Files.createDirectories(control.resolve("outside"));
    String name = "scratch-123-0-0.tmp";
    Files.write(scene.resolve(name), ORIGINAL);
    Files.write(outside.resolve(name), STALE);

    var store = new SceneStore(RecoveryFileSystem.wrap(root, control, "swap-scene"));
    store.recover(pid -> false);

    assertTrue(Files.isSymbolicLink(scene));
    assertArrayEquals(STALE, Files.readAllBytes(outside.resolve(name)));
    assertArrayEquals(
        ORIGINAL, Files.readAllBytes(scene.resolveSibling("scene-held").resolve(name)));
  }

  @Test
  void sceneDirectoryReplacementDoesNotDeleteEitherScratch() throws Exception {
    Path root = Files.createDirectories(work.resolve("replacement-site"));
    Path scene = Files.createDirectories(root.resolve(".ae/scene"));
    Path control = Files.createDirectories(work.resolve("replacement-control"));
    Path replacement = Files.createDirectories(control.resolve("outside"));
    String name = "scratch-123-0-0.tmp";
    Files.write(scene.resolve(name), ORIGINAL);
    Files.write(replacement.resolve(name), STALE);

    var store = new SceneStore(RecoveryFileSystem.wrap(root, control, "swap-directory-secure"));
    store.recover(pid -> false);

    assertArrayEquals(STALE, Files.readAllBytes(scene.resolve(name)));
    assertArrayEquals(
        ORIGINAL, Files.readAllBytes(scene.resolveSibling("scene-held").resolve(name)));
  }

  @Test
  void nonSecureDirectoryReplacementDeletesScratchAtReplacementPath() throws Exception {
    Path root = Files.createDirectories(work.resolve("non-secure-replacement-site"));
    Path scene = Files.createDirectories(root.resolve(".ae/scene"));
    Path control = Files.createDirectories(work.resolve("non-secure-replacement-control"));
    Path replacement = Files.createDirectories(control.resolve("outside"));
    String name = "scratch-123-0-0.tmp";
    Files.write(scene.resolve(name), ORIGINAL);
    Files.write(replacement.resolve(name), STALE);

    var store = new SceneStore(RecoveryFileSystem.wrap(root, control, "swap-directory-nonsecure"));
    store.recover(pid -> false);

    assertFalse(Files.exists(scene.resolve(name), LinkOption.NOFOLLOW_LINKS));
    assertArrayEquals(
        ORIGINAL, Files.readAllBytes(scene.resolveSibling("scene-held").resolve(name)));
  }

  @Test
  void recoveryKeepsUsingTheOpenedSceneWhenItsNameIsReplacedByALink() throws Exception {
    Path root = Files.createDirectories(work.resolve("opened-scene-site"));
    Path scene = Files.createDirectories(root.resolve(".ae/scene"));
    Path moved = root.resolve(".ae/moved");
    Path scratch = Files.writeString(scene.resolve("scratch-1-0-0.tmp"), "abandoned");
    Path outside = Files.createDirectory(root.resolve("outside"));
    Path outsideScratch = Files.writeString(outside.resolve(scratch.getFileName()), "outside");
    Path control = Files.createDirectories(work.resolve("opened-scene-control"));
    Path wrapped = RecoveryFileSystem.wrap(root, control, "secure-model");

    new SceneStore(wrapped)
        .recover(pid -> {
          try {
            Files.move(scene, moved);
            RecoveryFileSystem.directoryMoved(wrapped.resolve(".ae/scene"), moved);
            Files.createSymbolicLink(scene, outside);
          } catch (IOException failure) {
            throw new AssertionError(failure);
          }
          return false;
        });

    assertFalse(Files.exists(moved.resolve(scratch.getFileName())));
    assertEquals("outside", Files.readString(outsideScratch));
    assertTrue(Files.isSymbolicLink(scene));
  }

  @Test
  void nonSecureLinkSwapAfterOpenDeletesScratchAtLinkTarget() throws Exception {
    Path root = Files.createDirectories(work.resolve("non-secure-link-site"));
    Path scene = Files.createDirectories(root.resolve(".ae/scene"));
    Path moved = root.resolve(".ae/moved");
    Path scratch = Files.writeString(scene.resolve("scratch-1-0-0.tmp"), "abandoned");
    Path outside = Files.createDirectory(root.resolve("outside"));
    Path outsideScratch = Files.writeString(outside.resolve(scratch.getFileName()), "outside");
    Path control = Files.createDirectories(work.resolve("non-secure-link-control"));
    Path wrapped = RecoveryFileSystem.wrap(root, control, "no-secure");

    new SceneStore(wrapped)
        .recover(pid -> {
          try {
            Files.move(scene, moved);
            Files.createSymbolicLink(scene, outside);
          } catch (IOException failure) {
            throw new AssertionError(failure);
          }
          return false;
        });

    assertEquals("abandoned", Files.readString(moved.resolve(scratch.getFileName())));
    assertFalse(Files.exists(outsideScratch, LinkOption.NOFOLLOW_LINKS));
    assertTrue(Files.isSymbolicLink(scene));
  }

  @Test
  void missingSceneWorksWithoutSecureDirectoryStreams() throws Exception {
    Path root = Files.createDirectories(work.resolve("missing-site"));
    Files.createDirectories(root.resolve(".ae"));
    Path control = Files.createDirectories(work.resolve("missing-control"));

    var store = new SceneStore(RecoveryFileSystem.wrap(root, control, "no-secure"));
    store.recover(pid -> false);

    assertFalse(Files.exists(root.resolve(".ae/scene"), LinkOption.NOFOLLOW_LINKS));
  }

  @Test
  void nonSecureDirectoryStreamStillRecoversDeadOwners() throws Exception {
    Path root = Files.createDirectories(work.resolve("non-secure-site"));
    Path scene = Files.createDirectories(root.resolve(".ae/scene"));
    Path control = Files.createDirectories(work.resolve("non-secure-control"));
    Path dead = Files.write(scene.resolve("scratch-123-0-0.tmp"), ORIGINAL);
    Path live = Files.write(scene.resolve("scratch-456-0-0.tmp"), STALE);
    Path unrelated = Files.write(scene.resolve("unrelated.tmp"), ORIGINAL);

    var store = new SceneStore(RecoveryFileSystem.wrap(root, control, "no-secure"));
    store.recover(pid -> pid == 456);

    assertFalse(Files.exists(dead, LinkOption.NOFOLLOW_LINKS));
    assertArrayEquals(STALE, Files.readAllBytes(live));
    assertArrayEquals(ORIGINAL, Files.readAllBytes(unrelated));
  }

  @Test
  void nonSecureDeletionFailureKeepsPathAndOriginalCause() throws Exception {
    Path root = Files.createDirectories(work.resolve("non-secure-failure-site"));
    Path scene = Files.createDirectories(root.resolve(".ae/scene"));
    Path control = Files.createDirectories(work.resolve("non-secure-failure-control"));
    Path scratch = Files.write(scene.resolve("scratch-123-0-0.tmp"), ORIGINAL);
    Path wrapped = RecoveryFileSystem.wrap(root, control, "fail-delete-no-secure");

    EngineIoException failure =
        assertThrows(EngineIoException.class, () -> new SceneStore(wrapped).recover(pid -> false));

    assertEquals(".ae/scene/scratch-123-0-0.tmp", failure.path());
    assertSame(RecoveryFileSystem.injected(wrapped), failure.getCause());
    assertArrayEquals(ORIGINAL, Files.readAllBytes(scratch));
  }

  @Test
  void nonSecureDeletionFailureReachesCommandBoundary() throws Exception {
    try (var run = new Run("non-secure-failure")) {
      run.makeDead(STALE);
      run.server = run.child("serve", "fail-delete-no-secure");

      assertEquals("EngineIoException", run.error("error"));
      assertEquals("dead-scratch", run.error("error-path"));
      assertEquals("AccessDeniedException", run.error("cause"));
      assertArrayEquals(STALE, Files.readAllBytes(run.dead));
    }
  }

  /// Executes each operation in order and checks each named observation.
  private void scenario(String[] row) throws Exception {
    assertEquals(4, row.length);
    try (var run = new Run(row[0])) {
      for (String operation : row[1].split(";", -1)) {
        run.operation(operation);
      }
      for (String observation : row[2].split(";", -1)) {
        run.observation(observation);
      }
    }
  }

  /// Holds one site's processes and the observations captured at their checkpoints.
  private final class Run implements AutoCloseable {
    final Path root;
    final Path site;
    final Path scene;
    final Path control;
    final Path outside;
    final byte[] complete;
    final byte[] partial;
    final Map<String, String> seen = new HashMap<>();
    Process writer;
    Process server;
    Path scratch;
    Path dead;
    String failureMode = "normal";

    Run(String name) throws Exception {
      root = Files.createDirectories(work.resolve("scenario-" + name));
      site = Files.createDirectories(root.resolve("site"));
      scene = site.resolve(".ae/scene");
      control = Files.createDirectories(root.resolve("control"));
      outside = root.resolve("outside");
      complete = Files.readAllBytes(GRID.resolve("expected/.ae/scene/tiles").resolve(TILE));
      partial = Arrays.copyOf(complete, 16);
      SceneCases.lay(
          GRID,
          site,
          Set.of(
              "case.txt", "request.json", "design.txt", "findings.txt", "command.txt", "expected"));
      Path inputs = FIXTURES.resolve("scene-tiles/inputs");
      try (Stream<Path> archives = Files.list(inputs)) {
        for (Path archive : archives.filter(path -> path.toString().endsWith(".zip")).toList()) {
          Files.copy(archive, site.resolve(archive.getFileName()));
        }
      }
      Path snapshots = Files.createDirectories(site.resolve(".ae/snapshots"));
      try (Stream<Path> files = Files.list(inputs.resolve("snapshots"))) {
        for (Path file : files.toList()) {
          Files.copy(file, snapshots.resolve(file.getFileName()));
        }
      }
      String request = Files.readString(GRID.resolve("request.json"));
      request =
          request.replace(
              "\"max\":[15,15,15],\"min\":[-16,-999,-16]", "\"max\":[0,0,-1],\"min\":[0,0,-1]");
      Files.writeString(control.resolve("request.json"), request);
      if (name.equals("killed")) {
        put(scene.resolve("notes.tmp"), ORIGINAL);
        put(scene.resolve("tiles/published.json"), ORIGINAL);
      }
    }

    /// Advances the fixture script, recording observations at the prescribed instant.
    void operation(String operation) throws Exception {
      switch (operation) {
        case "start-writer:partial" -> writer = child("writer", "normal");
        case "await-scratch" -> observePausedWriter();
        case "kill-writer" -> stop(writer);
        case "resume-writer" -> {
          Files.writeString(control.resolve("resume"), "resume");
          publication();
        }
        case "await-publication" -> publication();
        case "make-dead-scratch:stale" -> makeDead(STALE);
        case "make-dead-scratch:partial" -> makeDead(partial);
        case "make-unrelated:original" -> put(scene.resolve("notes.tmp"), ORIGINAL);
        case "prepare-initialize" -> prepareInitialize();
        case "make-published:original" -> put(scene.resolve("tiles/published.json"), ORIGINAL);
        case "fail-delete:AccessDeniedException" -> failureMode = "fail-delete";
        case "fail-list:AccessDeniedException" -> failureMode = "fail-list";
        case "start-serve" -> server = child("serve", failureMode);
        case "send-initialize" -> initialize();
        case "send-no-message",
            "await-recovery:recovery-completed",
            "await-recovery:scene-recovery-completed",
            "await-recovery:scratch-recovery-completed" ->
            awaitCheckpoint(server, "first-read");
        case "observe:pre-resume" -> {
          seen.put("pre-resume-scratch", content(scratch));
          seen.put("pre-resume-dead-scratch", content(dead));
        }
        case "observe:post-publication" -> {
          seen.put("post-publication-final", content(tile()));
          seen.put("post-publication-scratch", content(scratch));
        }
        case "inspect-final" -> seen.put("before-final", content(tile()));
        case "stop-serve" -> {
          stop(server);
          Files.deleteIfExists(control.resolve("first-read"));
        }
        case "make-outside-dead-scratch:stale" -> makeOutsideScratch();
        case "make-scene-link:outside" -> {
          Files.createDirectories(scene.getParent());
          Files.createSymbolicLink(scene, outside);
        }
        case "replace-scene-with-directory" -> {
          Files.delete(scene);
          Files.createDirectory(scene);
        }
        case "make-scratch-link:outside" -> makeScratchLink();
        case "observe:scene-recovery-completed" -> observeSceneLink();
        case "observe:scratch-recovery-completed" -> observeScratchLink();
        default -> throw new AssertionError("unknown operation: " + operation);
      }
    }

    private void observePausedWriter() throws Exception {
      scratch = Path.of(Files.readString(awaitCheckpoint(writer, "scratch")));
      boolean owned =
          scratch
              .getFileName()
              .toString()
              .matches("scratch-" + writer.pid() + "-[0-9]+-[0-9]+\\.tmp");
      seen.put("writer-name", owned ? "own-pid" : "wrong");
      seen.put("before-scratch", content(scratch));
      seen.put("before-final", content(tile()));
    }

    private void makeOutsideScratch() throws Exception {
      Files.createDirectories(outside);
      put(outside.resolve("sentinel"), ORIGINAL);
      dead = outside.resolve("scratch-" + exitedPid() + "-0-0.tmp");
      put(dead, STALE);
    }

    private void makeScratchLink() throws Exception {
      Path target = Files.write(root.resolve("target"), ORIGINAL);
      scratch = scene.resolve("scratch-" + exitedPid() + "-0-0.tmp");
      Files.createSymbolicLink(scratch, target);
    }

    private void observeSceneLink() throws IOException {
      seen.put("scene-recovery-completed-link", linkState(scene, outside));
      seen.put("scene-recovery-completed-sentinel", content(outside.resolve("sentinel")));
      seen.put("scene-recovery-completed-outside-scratch", content(dead));
    }

    private void observeScratchLink() throws IOException {
      Path target = root.resolve("target");
      seen.put("scratch-recovery-completed-link", linkState(scratch, target));
      seen.put("scratch-recovery-completed-outside", content(target));
    }

    private String linkState(Path link, Path target) throws IOException {
      return Files.isSymbolicLink(link) && Files.readSymbolicLink(link).equals(target)
          ? "unchanged"
          : "changed";
    }

    /// Checks the observation captured at its checkpoint or at the end of the scenario.
    void observation(String observation) throws Exception {
      String[] pair = observation.split(":", 2);
      String actual =
          switch (pair[0]) {
            case "serve" -> server.isAlive() ? "live" : "exited";
            case "after-scratch" -> content(scratch);
            case "after-final" -> content(tile());
            case "unrelated" -> content(scene.resolve("notes.tmp"));
            case "published" -> content(scene.resolve("tiles/published.json"));
            case "before-first-input-read" ->
                Files.readString(control.resolve("first-read")).equals("absent")
                    ? "dead-scratch-absent"
                    : "dead-scratch-present";
            case "error", "error-path", "cause" -> error(pair[0]);
            case "move" -> seen.containsKey("move") ? seen.get("move") : readMove();
            default -> seen.get(pair[0]);
          };
      assertEquals(pair[1], actual, observation);
    }

    private String readMove() throws Exception {
      assertTrue(
          writer.waitFor(TIMEOUT, TimeUnit.SECONDS), "writer did not exit after publication");
      if (writer.exitValue() != 0) throw new AssertionError(processState(writer, "writer"));
      return Files.readString(control.resolve("move")).trim();
    }

    private void publication() throws Exception {
      seen.put("move", readMove());
    }

    private String error(String field) throws Exception {
      Path checkpoint = awaitCheckpoint(server, "first-read", "error");
      assertEquals(
          control.resolve("error"),
          checkpoint,
          "failure did not reach the command boundary before input");
      List<String> lines = Files.readAllLines(checkpoint);
      return switch (field) {
        case "error" ->
            lines.get(0).equals(EngineIoException.class.getName())
                ? "EngineIoException"
                : lines.get(0);
        case "cause" -> {
          assertEquals("true", lines.get(3), "the injected exception must reach the command");
          yield lines.get(2).equals(AccessDeniedException.class.getName())
              ? "AccessDeniedException"
              : lines.get(2);
        }
        case "error-path" -> {
          String expected = dead == null ? ".ae/scene" : ".ae/scene/" + dead.getFileName();
          assertEquals(expected, lines.get(1));
          yield dead == null ? "scene" : "dead-scratch";
        }
        default -> throw new AssertionError(field);
      };
    }

    private Path tile() {
      return scene.resolve("tiles").resolve(TILE);
    }

    private String content(Path path) throws IOException {
      if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return "absent";
      byte[] bytes = Files.readAllBytes(path);
      if (Arrays.equals(bytes, ORIGINAL)) return "original";
      if (Arrays.equals(bytes, STALE)) return "stale";
      if (Arrays.equals(bytes, partial)) return "partial";
      if (Arrays.equals(bytes, complete)) return "complete";
      return "unexpected";
    }

    private void makeDead(byte[] bytes) throws Exception {
      dead = scene.resolve("scratch-" + exitedPid() + "-0-0.tmp");
      put(dead, bytes);
      Files.writeString(control.resolve("dead-scratch"), dead.toString());
    }

    private void put(Path path, byte[] bytes) throws IOException {
      Files.createDirectories(path.getParent());
      Files.write(path, bytes);
    }

    private long exitedPid() throws Exception {
      Process process = child("exit", "normal");
      assertTrue(process.waitFor(TIMEOUT, TimeUnit.SECONDS));
      assertFalse(ProcessHandle.of(process.pid()).isPresent());
      return process.pid();
    }

    private Process child(String kind, String mode) throws IOException {
      String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
      return new ProcessBuilder(
              java,
              "-cp",
              System.getProperty("java.class.path"),
              SceneRecoveryChild.class.getName(),
              kind,
              site.toString(),
              control.toString(),
              mode)
          .redirectError(root.resolve(kind + "-stderr").toFile())
          .start();
    }

    private void prepareInitialize() throws IOException {
      String body =
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
              + site.toUri().toASCIIString()
              + "\",\"capabilities\":{}}}";
      byte[] frame =
          ("Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + body)
              .getBytes(StandardCharsets.UTF_8);
      Files.write(control.resolve("initialize"), frame);
    }

    private void initialize() throws Exception {
      awaitCheckpoint(server, "first-read");
      String body = new String(initializeReply(), StandardCharsets.UTF_8);
      JsonObject message = SceneCases.json(body);
      boolean answered =
          new JsonInteger(1).equals(message.members().get("id"))
              && message.members().get("result") instanceof JsonObject;
      seen.put("initialize", answered ? "answered" : body);
    }

    private byte[] initializeReply() throws Exception {
      try (var reader = Executors.newVirtualThreadPerTaskExecutor()) {
        var frame = reader.submit(() -> LspProtocol.read(server.getInputStream()));
        try {
          var reply = frame.get(TIMEOUT, TimeUnit.SECONDS);
          if (reply.isEmpty()) throw new AssertionError(processState(server, "serve"));
          return reply.orElseThrow();
        } finally {
          // A timed-out read can still be blocked on the child pipe.
          if (!frame.isDone()) stop(server);
        }
      }
    }

    private Path awaitCheckpoint(Process process, String... names) throws Exception {
      var checkpoint =
          FixtureCheckpoints.await(
              control, Duration.ofSeconds(TIMEOUT), () -> !process.isAlive(), names);
      if (checkpoint.isPresent()) return checkpoint.orElseThrow();
      String kind = process.equals(writer) ? "writer" : "serve";
      throw new AssertionError(
          "checkpoint missing: " + Arrays.toString(names) + "\n" + processState(process, kind));
    }

    private String processState(Process process, String kind) throws IOException {
      String status = process.isAlive() ? "still running" : "exit " + process.exitValue();
      return kind + " " + status + "\n" + Files.readString(root.resolve(kind + "-stderr"));
    }

    @Override
    public void close() {
      if (writer != null) writer.destroyForcibly();
      if (server != null) server.destroyForcibly();
      try {
        reap(writer, "writer");
      } finally {
        reap(server, "server");
      }
    }

    private void reap(Process process, String name) {
      if (process == null) return;
      try {
        assertTrue(process.waitFor(TIMEOUT, TimeUnit.SECONDS), name + " still running");
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new AssertionError("interrupted while stopping recovery " + name, failure);
      }
    }
  }

  private static void stop(Process process) throws Exception {
    process.destroyForcibly();
    assertTrue(process.waitFor(TIMEOUT, TimeUnit.SECONDS));
  }
}

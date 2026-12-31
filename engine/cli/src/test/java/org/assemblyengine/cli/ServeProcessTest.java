package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.serve.Launcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// `ae serve` and its children as real processes: a session given up on a client that reads nothing
/// ends the process, a compile process stuck in a lowerer ends with a front that is killed, and
/// what a child's code writes on its standard streams never reaches the pipe to the front.
class ServeProcessTest {
  private static final Path TIME_LIMITS =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-time-limits");
  // More than any session takes to give up on a client, 30 seconds, and to end after.
  private static final Duration ENDS_WITHIN = Duration.ofSeconds(90);

  @TempDir Path site;

  private final List<Process> started = new ArrayList<>();

  @AfterEach
  void endWhatIsLeft() {
    for (Process process : started) {
      process.descendants().forEach(ProcessHandle::destroyForcibly);
      process.destroyForcibly();
    }
  }

  /// Starts `ae` in a directory, with its standard error to a file and its standard output a pipe
  /// the test may leave unread.
  private Process ae(Path directory, Path error, String... arguments) throws IOException {
    var command = new ArrayList<>(java(Main.class));
    command.addAll(List.of(arguments));
    Process process =
        new ProcessBuilder(command)
            .directory(directory.toFile())
            .redirectError(ProcessBuilder.Redirect.to(error.toFile()))
            .start();
    started.add(process);
    return process;
  }

  private static List<String> java(Class<?> main) {
    return List.of(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "-cp",
        System.getProperty("java.class.path"),
        main.getName());
  }

  private static byte[] frame(String body) {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    byte[] header =
        ("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
    byte[] framed = new byte[header.length + bytes.length];
    System.arraycopy(header, 0, framed, 0, header.length);
    System.arraycopy(bytes, 0, framed, header.length, bytes.length);
    return framed;
  }

  /// Sends 80 requests whose answers each repeat an id of 1 MiB, far past the 64 MiB a client that
  /// has stopped reading may leave unread. Before `initialize` the front answers each itself.
  private static void flood(OutputStream input) throws IOException {
    String id = "x".repeat(1 << 20);
    for (int index = 0; index < 80; index++) {
      input.write(
          frame("{\"jsonrpc\":\"2.0\",\"id\":\"" + id + index + "\",\"method\":\"ae/tool/list\"}"));
    }
    input.flush();
  }

  private static boolean ended(Process process) throws InterruptedException {
    return process.waitFor(ENDS_WITHIN.toSeconds(), TimeUnit.SECONDS);
  }

  @Test
  void aSessionGivenUpOnAClientThatReadsNothingEndsTheProcess() throws Exception {
    Path open = Files.createDirectory(site.resolve("open"));
    Path exiting = Files.createDirectory(site.resolve("exit"));
    PlanHashTest.emptyWorld(open);
    PlanHashTest.emptyWorld(exiting);
    Path openError = site.resolve("open.err");
    Path exitError = site.resolve("exit.err");
    // Both clients keep their pipes open and read nothing; the second also sends `exit`, which
    // writes what waits for at most 30 seconds of no reading.
    Process stalled = ae(open, openError, "serve");
    Process exited = ae(exiting, exitError, "serve");
    flood(stalled.getOutputStream());
    flood(exited.getOutputStream());
    exited.getOutputStream().write(frame("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
    exited.getOutputStream().flush();

    assertTrue(ended(stalled), "a session that stopped reading is still running");
    assertTrue(ended(exited), "a session that exited is still running");

    assertEquals(1, stalled.exitValue());
    List<String> lines = Files.readAllLines(openError);
    assertEquals(1, lines.size(), lines.toString());
    assertTrue(lines.getFirst().contains("read nothing for 30 seconds"), lines.toString());
    assertEquals(1, exited.exitValue());
    assertEquals(List.of(), Files.readAllLines(exitError));
  }

  /// Copies a directory with its hidden files over what `to` holds, as a case's site lies over its
  /// base.
  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> paths = Files.walk(from)) {
      for (Path path : paths.toList()) {
        Path target = to.resolve(from.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(target);
        } else {
          Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
  }

  /// The live child of a process whose arguments name a role.
  private static Optional<ProcessHandle> child(Process process, String role) {
    return process
        .children()
        .filter(ProcessHandle::isAlive)
        .filter(child ->
            child
                .info()
                .arguments()
                .map(arguments -> List.of(arguments).contains(role))
                .orElse(false))
        .findFirst();
  }

  @Test
  void aCompileProcessStuckInALowererEndsWithAFrontThatIsKilled() throws Exception {
    Path spinning = site.resolve("site");
    copy(TIME_LIMITS.resolve("base").resolve("site"), spinning);
    PlanHashTest.convertBase(spinning);
    copy(TIME_LIMITS.resolve("timed-out").resolve("site"), spinning.resolve("bay"));
    Process front =
        ae(spinning, site.resolve("err"), "serve", "--snapshot", "bda5", "--registry", "505d");
    OutputStream input = front.getOutputStream();
    input.write(
        frame(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
                + spinning.toRealPath().toUri()
                + "\",\"initializationOptions\":{\"ae\":{\"worldFormat\":2,"
                + "\"world\":\"yard\",\"assembly\":\"bay\"}}}}"));
    input.write(frame("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}"));
    input.flush();

    // Starting and loading take a child a few seconds of processor time; past five, the compile
    // is spinning in its lowerer.
    ProcessHandle compile = null;
    for (int round = 0; round < 600 && compile == null; round++) {
      Thread.sleep(100);
      compile =
          child(front, "compile")
              .filter(candidate ->
                  candidate
                      .info()
                      .totalCpuDuration()
                      .map(time -> time.compareTo(Duration.ofSeconds(5)) > 0)
                      .orElse(true))
              .orElse(null);
    }
    assertTrue(compile != null, "no compile process spun");
    try {
      Thread.sleep(2000);
      assertTrue(compile.isAlive());

      front.destroyForcibly();

      assertTrue(
          compile.onExit().completeOnTimeout(null, 20, TimeUnit.SECONDS).get() != null,
          "the compile process outlived its front");
    } finally {
      // Once its front is gone the child is no descendant of this process, so the end of the test
      // would not find it; one that outlived its front is ended here.
      compile.destroyForcibly();
    }
  }

  @Test
  void aChildsStandardErrorIsThisProcessesAndNotAPipeLeftUnread() throws Exception {
    PlanHashTest.emptyWorld(site);
    Process worker = new ChildLauncher(site, EditorInputs.NONE).start(Launcher.Role.WORKER);
    started.add(worker);
    InputStream error = worker.getErrorStream();

    // A pipe would give nothing while the worker waits for its input; an inherited stream has
    // nothing to read here at all.
    int read =
        CompletableFuture.supplyAsync(
                () -> {
                  try {
                    return error.read();
                  } catch (IOException failure) {
                    throw new IllegalStateException(failure);
                  }
                })
            .get(10, TimeUnit.SECONDS);

    assertEquals(-1, read);
  }

  @Test
  void whatAChildsCodePrintsOnStandardOutputGoesToStandardErrorAndNotTheFront() throws Exception {
    PlanHashTest.emptyWorld(site);
    var command = new ArrayList<>(java(PrintingChild.class));
    command.add("worker");
    Process child = new ProcessBuilder(command).directory(site.toFile()).start();
    started.add(child);
    CompletableFuture<byte[]> pipe =
        CompletableFuture.supplyAsync(() -> all(child.getInputStream()));
    CompletableFuture<byte[]> error =
        CompletableFuture.supplyAsync(() -> all(child.getErrorStream()));

    Thread.sleep(2000);
    child.getOutputStream().close();

    assertTrue(ended(child));
    String toFront = new String(pipe.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8);
    String errors = new String(error.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8);
    assertFalse(toFront.contains(PrintingChild.PRINTED), toFront);
    assertTrue(toFront.startsWith("Ae-Frame: control\r\n"), toFront);
    assertTrue(errors.contains(PrintingChild.PRINTED), errors);
  }

  private static byte[] all(InputStream input) {
    try {
      return input.readAllBytes();
    } catch (IOException failure) {
      throw new IllegalStateException(failure);
    }
  }
}

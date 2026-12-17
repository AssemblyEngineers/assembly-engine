package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/// The line `ae serve` writes on its standard error when a child's pipe ends while the child still
/// serves the session, or when the front ends a child that broke a rule of the pipe, and the
/// silence of an end the front caused itself.
class ChildEndLinesTest {
  private static final long BOUND = 1 << 20;
  private static final String PUMP = "ae-serve-pump";

  @Test
  void aChildKilledBySignalIsNamedWithItsStatusAndSignal() throws Exception {
    var front = new RealFront("kill -9 $$");
    front.awaitPumps();

    assertEquals(
        List.of(
            "ae serve: the compile process "
                + front.pid()
                + " ended with status 137 (128 + signal 9)"),
        front.lines());
    front.router.finish();
  }

  @Test
  void aChildThatExitsIsNamedWithItsStatus() throws Exception {
    var front = new RealFront("exit 3");
    front.awaitPumps();

    assertEquals(
        List.of("ae serve: the compile process " + front.pid() + " ended with status 3"),
        front.lines());
    front.router.finish();
  }

  @Test
  void aTruncatedFrameNamesTheFailureAfterTheStatus() throws Exception {
    var front =
        new RealFront("printf 'Ae-Frame: message\\r\\nContent-Length: 10\\r\\n\\r\\nabc'; exit 0");
    front.awaitPumps();

    assertEquals(
        List.of(
            "ae serve: the compile process "
                + front.pid()
                + " ended with status 0 after its output failed: the pipe ended inside a frame"),
        front.lines());
    front.router.finish();
  }

  @Test
  void aBrokenRuleIsNamedWithItsNumbersAndTheEndOfThatChildIsSilent() throws Exception {
    Set<Thread> before = pumps();
    var front = Front.initialized(BOUND);
    var compile = front.compile();

    compile.channel().compiled(9);
    compile.channel().compiled(7);
    compile.awaitDestroyed();
    compile.exit();
    awaitPumpsAfter(before);

    assertEquals(
        List.of(
            "ae serve: ended the compile process "
                + FakeChildren.FAKE_PID
                + ", which broke a rule: compiled 7 after 9"),
        lines(front.errors));
  }

  @Test
  void aNormalShutdownWritesNothing() throws Exception {
    var front = new RealFront("cat > /dev/null");

    front.router.finish();
    front.awaitPumps();

    assertEquals(List.of(), front.lines());
  }

  @Test
  void closingTheInputEndsTheSessionWhileAChildIsSlowToExit() throws Exception {
    var child = new SlowChild(SlowChild.Output.ENDED);
    var input = new TestPipe();
    var session = serve(input, child);
    awaitLatch(child.statusWaited, "the wait for the exit status");

    input.close();

    assertEquals(1, session.get(TestWait.LIMIT.toMillis(), TimeUnit.MILLISECONDS));
    assertEquals(1, child.statusReleased.getCount(), "the session waited for the exit status");
    child.statusReleased.countDown();
  }

  @Test
  void aChildTheFrontEndsIsNotWaitedForAfterItsPipeEnds() throws Exception {
    Set<Thread> before = pumps();
    var child = new SlowChild(SlowChild.Output.OPEN_UNTIL_DESTROYED);
    var input = new TestPipe();
    var session = serve(input, child);

    input.close();

    assertEquals(1, session.get(TestWait.LIMIT.toMillis(), TimeUnit.MILLISECONDS));
    awaitPumpsAfter(before);
    assertEquals(1, child.statusWaited.getCount(), "the pump waited for an exit status");
  }

  /// Serves a session over `input` whose every child is `child`, on a thread of its own.
  private static CompletableFuture<Integer> serve(TestPipe input, SlowChild child) {
    var streams =
        new ServeServer.Streams(
            input.input(),
            OutputStream.nullOutputStream(),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            return ServeServer.run(streams, new TestProtocol(), _ -> child, BOUND);
          } catch (IOException failure) {
            throw new CompletionException(failure);
          }
        },
        Front.OWN_THREAD);
  }

  private static void awaitLatch(CountDownLatch latch, String description)
      throws InterruptedException {
    if (!latch.await(TestWait.LIMIT.toMillis(), TimeUnit.MILLISECONDS)) {
      throw new AssertionError("timed out waiting for " + description);
    }
  }

  /// A process that exits only once destroyed, and whose wait for an exit status within a time
  /// holds until the test releases it, as a process that is slow to exit does.
  private static final class SlowChild extends Process {
    /// Whether the output has ended at the start or ends once the front destroys the process.
    enum Output {
      ENDED,
      OPEN_UNTIL_DESTROYED
    }

    private final Output output;
    private final CountDownLatch destroyed = new CountDownLatch(1);
    final CountDownLatch statusWaited = new CountDownLatch(1);
    final CountDownLatch statusReleased = new CountDownLatch(1);

    SlowChild(Output output) {
      this.output = output;
    }

    @Override
    public OutputStream getOutputStream() {
      return OutputStream.nullOutputStream();
    }

    @Override
    public InputStream getInputStream() {
      return new InputStream() {
        @Override
        public int read() throws IOException {
          if (output == Output.OPEN_UNTIL_DESTROYED) {
            try {
              destroyed.await();
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
              throw new IOException(interrupted);
            }
          }
          return -1;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
          return length == 0 ? 0 : read();
        }
      };
    }

    @Override
    public InputStream getErrorStream() {
      return InputStream.nullInputStream();
    }

    @Override
    public int waitFor() throws InterruptedException {
      destroyed.await();
      return 0;
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
      statusWaited.countDown();
      statusReleased.await();
      return true;
    }

    @Override
    public int exitValue() {
      return 0;
    }

    @Override
    public void destroy() {
      destroyed.countDown();
    }

    @Override
    public Process destroyForcibly() {
      destroy();
      return this;
    }
  }

  /// A router over real child processes that each run a shell script, before the session begins.
  private static final class RealFront {
    private final Set<Thread> before = pumps();
    private final List<Process> started = new ArrayList<>();
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();
    private final Router router;

    RealFront(String script) {
      Launcher launcher = role -> start(script);
      router =
          new Router(
              new TestProtocol(),
              launcher,
              (_, _) -> {},
              new ClientQueue(),
              new PrintStream(errors, true, StandardCharsets.UTF_8),
              BOUND);
      router.start();
    }

    private synchronized Process start(String script) throws IOException {
      var process =
          new ProcessBuilder("sh", "-c", script)
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      started.add(process);
      return process;
    }

    synchronized long pid() {
      return started.getFirst().pid();
    }

    void awaitPumps() throws InterruptedException {
      awaitPumpsAfter(before);
    }

    List<String> lines() {
      return ChildEndLinesTest.lines(errors);
    }
  }

  private static List<String> lines(ByteArrayOutputStream errors) {
    return errors.toString(StandardCharsets.UTF_8).lines().toList();
  }

  /// The pumps alive now. A pump reports its child's end before it ends.
  private static Set<Thread> pumps() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(thread -> thread.getName().equals(PUMP))
        .collect(Collectors.toSet());
  }

  /// Waits for every pump started since `before`, so each end it saw has been reported.
  private static void awaitPumpsAfter(Set<Thread> before) throws InterruptedException {
    for (Thread pump : pumps()) {
      if (!before.contains(pump)) {
        pump.join(TestWait.LIMIT);
        assertFalse(pump.isAlive(), "a pump did not end");
      }
    }
  }
}

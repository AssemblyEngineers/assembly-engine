package org.assemblyengine.serve;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.assemblyengine.canonical.json.JsonObject;

/// A launcher whose children are played by the test: each start gives a process over pipes in
/// memory, and the test speaks for the child through its end of the pipe.
final class FakeChildren implements Launcher {
  private static final int EXIT_GATE_COUNT = 1;
  // The process id every fake child gives, so a line of the front's standard error is exact.
  static final long FAKE_PID = 4242;

  /// A child the front started, with the channel the test speaks for it on.
  static final class FakeChild extends Process {
    private final Role role;
    private final TestPipe toChild;
    private final TestPipe toFront = new TestPipe();
    private final ChildChannel channel;
    private final SeedRace race;
    private final CountDownLatch exitObserved = new CountDownLatch(EXIT_GATE_COUNT);
    private boolean destroyed;
    private volatile CountDownLatch exitGate;

    private FakeChild(Role role, SeedRace race) {
      this.role = role;
      this.race = race;
      if (race == null) {
        toChild = new TestPipe();
        channel = new ChildChannel(toChild.input(), toFront.output());
      } else {
        toChild = new TestPipe(256, race.full);
        var input = toChild.input();
        var gated =
            new InputStream() {
              @Override
              public int read() throws IOException {
                race.awaitDrain();
                return input.read();
              }

              @Override
              public int read(byte[] bytes, int offset, int length) throws IOException {
                race.awaitDrain();
                return input.read(bytes, offset, length);
              }

              @Override
              public void close() throws IOException {
                input.close();
              }
            };
        channel = new ChildChannel(gated, toFront.output(), race::length);
      }
    }

    Role role() {
      return role;
    }

    /// The child's end of its pipe.
    ChildChannel channel() {
      return channel;
    }

    long inputReadsStarted() {
      return toChild.readsStarted();
    }

    void awaitInputReadAfter(long previous) throws InterruptedException {
      toChild.awaitReadAfter(previous);
    }

    /// Waits for the pump to handle the frames already written. Its next read follows the router
    /// callback even when the router has detached this child and ignores the frame.
    void awaitOutputHandled() throws InterruptedException {
      toFront.awaitReadPastWrites();
    }

    /// Opens the child's endpoint with a gate on its reports, instead of the default channel.
    ChildChannel channel(UnaryOperator<OutputStream> reports) {
      return new ChildChannel(toChild.input(), reports.apply(toFront.output()));
    }

    /// Writes a message of these bytes, as a child whose writer is not the channel's might.
    void write(byte[] body) throws IOException {
      Frames.writeMessage(toFront.output(), body);
    }

    /// Writes a report without reading its response, as a child that loses an acknowledgment.
    void report(JsonObject value) throws IOException {
      new ControlTransfer.Writer(toFront.output()).write(value);
    }

    /// Whether the front ended this child.
    synchronized boolean destroyed() {
      return destroyed;
    }

    void awaitDestroyed() throws InterruptedException {
      TestWait.until(this, () -> destroyed, "the router to destroy the " + role + " process");
    }

    /// Ends the child by itself: its output ends, which the front reads as its end.
    void exit() {
      toFront.close();
    }

    void disconnectInput() {
      toChild.close();
    }

    @Override
    public OutputStream getOutputStream() {
      return toChild.output();
    }

    @Override
    public InputStream getInputStream() {
      var input = toFront.input();
      if (race == null) {
        return input;
      }
      return new InputStream() {
        @Override
        public int read() throws IOException {
          int value = input.read();
          if (value < 0) {
            race.pumpAtEof.complete(Thread.currentThread());
          }
          if (value >= 0 && race.failed.get()) {
            race.awaitPump();
          }
          return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
          if (length == 0) {
            return 0;
          }
          int value = read();
          if (value < 0) {
            return -1;
          }
          bytes[offset] = (byte) value;
          return 1;
        }

        @Override
        public void close() throws IOException {
          input.close();
        }
      };
    }

    @Override
    public InputStream getErrorStream() {
      return InputStream.nullInputStream();
    }

    @Override
    public int waitFor() throws InterruptedException {
      CountDownLatch gate = exitGate;
      if (gate != null) gate.await();
      exitObserved.countDown();
      return 0;
    }

    /// The fake process has let the exit waiter return. Router cleanup proceeds separately.
    void awaitProcessExit() throws InterruptedException {
      if (!exitObserved.await(TestWait.LIMIT.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new AssertionError("process exit did not reach its waiter");
      }
    }

    /// Holds process exit after destroy until the test releases it.
    void delayExit() {
      exitGate = new CountDownLatch(EXIT_GATE_COUNT);
    }

    /// Lets a delayed process exit complete.
    void releaseExit() {
      exitGate.countDown();
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) {
      return true;
    }

    @Override
    public int exitValue() {
      return 0;
    }

    @Override
    public long pid() {
      return FAKE_PID;
    }

    // What the child wrote before it was ended can still reach the front's pump, as with a
    // process whose output the pump had not yet read, so only the child's input ends here.
    @Override
    public synchronized void destroy() {
      destroyed = true;
      toChild.close();
      notifyAll();
    }

    @Override
    public Process destroyForcibly() {
      destroy();
      return this;
    }
  }

  private final List<FakeChild> started = new ArrayList<>();
  private boolean refuseCompile;
  private SeedRace nextRace;

  /// Holds the feeder until the checked failure and gates the subsequent raw drain.
  static final class SeedRace {
    final CountDownLatch full = new CountDownLatch(1);
    final CountDownLatch drain = new CountDownLatch(1);
    final CountDownLatch draining = new CountDownLatch(1);
    final CountDownLatch pump = new CountDownLatch(1);
    final CountDownLatch pumping = new CountDownLatch(1);
    final CompletableFuture<Thread> pumpAtEof = new CompletableFuture<>();
    final AtomicBoolean failed = new AtomicBoolean();
    final AtomicInteger checks = new AtomicInteger();

    int length(int current) {
      if (checks.incrementAndGet() != 2) {
        return current;
      }
      try {
        if (!full.await(5, TimeUnit.SECONDS)) {
          throw new IllegalStateException("feeder did not fill pipe");
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(interrupted);
      }
      failed.set(true);
      return Integer.MAX_VALUE;
    }

    void awaitDrain() throws IOException {
      if (failed.get()) {
        draining.countDown();
        try {
          if (!drain.await(5, TimeUnit.SECONDS)) {
            throw new IOException("drain was not released");
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IOException(interrupted);
        }
      }
    }

    void awaitPump() throws IOException {
      pumping.countDown();
      try {
        if (!pump.await(5, TimeUnit.SECONDS)) {
          throw new IOException("pump was not released");
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException(interrupted);
      }
    }
  }

  synchronized void raceNextCompile(SeedRace race) {
    nextRace = race;
  }

  synchronized void refuseNextCompile() {
    refuseCompile = true;
  }

  @Override
  public synchronized Process start(Role role) throws IOException {
    if (role == Role.COMPILE && refuseCompile) {
      refuseCompile = false;
      throw new IOException("compile could not start");
    }
    var race = role == Role.COMPILE ? nextRace : null;
    if (role == Role.COMPILE) {
      nextRace = null;
    }
    var child = new FakeChild(role, race);
    started.add(child);
    notifyAll();
    return child;
  }

  /// The children of a role the front started, first to last.
  synchronized List<FakeChild> of(Role role) {
    return started.stream().filter(child -> child.role() == role).toList();
  }

  /// The child of a role the front started last.
  synchronized FakeChild last(Role role) {
    return of(role).getLast();
  }

  synchronized FakeChild awaitFirst(Role role) throws InterruptedException {
    TestWait.until(this, () -> !of(role).isEmpty(), "the first " + role + " process");
    return of(role).getFirst();
  }

  synchronized FakeChild awaitReplacement(FakeChild previous) throws InterruptedException {
    Role role = previous.role();
    TestWait.until(this, () -> last(role) != previous, "a replacement " + role + " process");
    return last(role);
  }
}

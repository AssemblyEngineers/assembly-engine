package org.assemblyengine.serve;

import static org.assemblyengine.serve.Front.move;
import static org.assemblyengine.serve.Front.notification;
import static org.assemblyengine.serve.Front.request;
import static org.assemblyengine.serve.Front.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A session of the front with its reader, its writer and its pumps running: the deadlock of a
/// shared queue that per-destination queues remove, what `exit` writes, and the failure of the
/// client's stream.
class ServeServerTest {
  private static final int CHILD_EXIT_POLL_MILLIS = 10;
  @TempDir Path site;
  private static final long BOUND = 10_000;
  private static final TestProtocol PROTOCOL = new TestProtocol();

  private final TestPipe input = new TestPipe();
  private final OutputStream client = input.output();
  private final FakeChildren children = new FakeChildren();

  private void send(String message) throws IOException {
    PROTOCOL.write(client, message.getBytes(StandardCharsets.UTF_8));
  }

  private CompletableFuture<Integer> serve(OutputStream output) {
    var streams =
        new ServeServer.Streams(
            input.input(),
            output,
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            return ServeServer.run(streams, PROTOCOL, children, BOUND);
          } catch (IOException failure) {
            throw new CompletionException(failure);
          }
        },
        Front.OWN_THREAD);
  }

  private static List<String> readAll(InputStream output) throws IOException {
    var messages = new ArrayList<String>();
    for (var frame = PROTOCOL.read(output); frame.isPresent(); frame = PROTOCOL.read(output)) {
      messages.add(new String(frame.orElseThrow(), StandardCharsets.UTF_8));
    }
    return messages;
  }

  /// Reads the client's output while the session ends, then the end of the output, which the test
  /// closes once the session has returned, as the process's end closes standard output.
  private static List<String> readUntilEnd(TestPipe output, CompletableFuture<Integer> status)
      throws Exception {
    CompletableFuture<List<String>> reading =
        CompletableFuture.supplyAsync(
            () -> {
              try {
                return readAll(output.input());
              } catch (IOException failure) {
                throw new CompletionException(failure);
              }
            },
            Front.OWN_THREAD);
    Front.within(status::get);
    output.close();
    return Front.within(reading::get);
  }

  private String take(FakeChildren.FakeChild child) throws Exception {
    return Front.within(() -> {
      var delivery = child.channel().take().orElseThrow();
      return delivery instanceof Delivery.Message message
          ? new String(message.body(), StandardCharsets.UTF_8)
          : delivery.getClass().getSimpleName();
    });
  }

  private FakeChildren.FakeChild await(Launcher.Role role) throws Exception {
    return Front.within(() -> {
      while (children.of(role).isEmpty()) {
        Thread.sleep(10);
      }
      return children.last(role);
    });
  }

  @Test
  void anErrorOfTheFrontsOwnThreadIsRaisedBeforeTheChildrenAreWaitedFor() {
    var error = new OutOfMemoryError("unable to create native thread");
    Launcher failing =
        _ -> {
          throw error;
        };
    var streams =
        new ServeServer.Streams(
            InputStream.nullInputStream(),
            new ByteArrayOutputStream(),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    var raised = new ArrayList<Throwable>();
    Thread thread = Thread.currentThread();
    var before = thread.getUncaughtExceptionHandler();
    thread.setUncaughtExceptionHandler((_, thrown) -> raised.add(thrown));
    try {
      var thrown =
          assertThrows(
              OutOfMemoryError.class, () -> ServeServer.run(streams, PROTOCOL, failing, site));

      assertEquals(error, thrown);
      assertEquals(List.of(error), raised);
    } finally {
      thread.setUncaughtExceptionHandler(before);
    }
  }

  @Test
  void anErrorOfATimedTaskIsRaised() throws Exception {
    var error = new StackOverflowError("in a timer");
    var raised = new LinkedBlockingQueue<Throwable>();
    var before = Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler((_, thrown) -> raised.add(thrown));
    var scheduler = Executors.newSingleThreadScheduledExecutor();
    try {
      Timers.on(scheduler)
          .after(
              Duration.ZERO,
              () -> {
                throw error;
              });

      assertEquals(error, raised.poll(10, TimeUnit.SECONDS));
    } finally {
      scheduler.shutdownNow();
      Thread.setDefaultUncaughtExceptionHandler(before);
    }
  }

  @Test
  void recoveryFinishesBeforeTheFirstClientRead() throws Exception {
    Path scene = site.resolve(".ae/scene");
    Files.createDirectories(scene);
    Path scratch = Files.writeString(scene.resolve("scratch-0-0-0.tmp"), "partial");
    var read = new CompletableFuture<Boolean>();
    InputStream clientInput =
        new InputStream() {
          @Override
          public int read() {
            read.complete(Files.notExists(scratch));
            return -1;
          }

          @Override
          public int read(byte[] bytes, int offset, int length) {
            if (length == 0) {
              return 0;
            }
            return read();
          }
        };
    var streams =
        new ServeServer.Streams(
            clientInput,
            new ByteArrayOutputStream(),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

    ServeServer.run(streams, PROTOCOL, children, site);

    boolean recoveredBeforeRead = Front.within(read::get);
    assertTrue(recoveredBeforeRead);
  }

  @Test
  void sessionHoldsItsLedgerUntilTheFrontEnds() throws Exception {
    var streams =
        new ServeServer.Streams(
            input.input(),
            new ByteArrayOutputStream(),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    var status =
        CompletableFuture.supplyAsync(
            () -> {
              try {
                return ServeServer.run(streams, PROTOCOL, children, site);
              } catch (IOException failure) {
                throw new CompletionException(failure);
              }
            },
            Front.OWN_THREAD);
    var compile = await(Launcher.Role.COMPILE);
    compile.delayExit();
    Path ledger = site.resolve(".ae/jobs/serve-1");
    assertTrue(Files.exists(ledger));
    input.close();
    Front.within(() -> {
      while (!compile.destroyed()) Thread.sleep(CHILD_EXIT_POLL_MILLIS);
      return null;
    });
    assertTrue(Files.exists(ledger));
    assertFalse(status.isDone());
    compile.releaseExit();
    Front.within(status::get);
    assertTrue(Files.notExists(ledger));
  }

  @Test
  void aCancelAndShutdownAreReadWhileTheWorkerStreamsPreviewsToAClientThatReadsNothing()
      throws Exception {
    var output = new TestPipe(64);
    CompletableFuture<Integer> status = serve(output.output());
    send(request("0", "initialize", "{\"rootUri\":\"file:///site\"}"));
    send(request("1", "ae/tool/begin", "{}"));
    var worker = await(Launcher.Role.WORKER);
    take(worker);
    take(worker);
    worker.channel().send(json(result("1", "{\"session\":\"1\"}")));

    for (int preview = 0; preview < 200; preview++) {
      worker
          .channel()
          .send(json(notification("ae/tool/preview", "{\"session\":\"1\",\"n\":" + preview + "}")));
    }
    String large =
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/tool/insert\",\"params\":{\"pad\":\""
            + "x".repeat(5000)
            + "\"}}";
    send(large);
    send(notification("$/cancelRequest", "{\"id\":2}"));
    send(move("1", "corner", 0));
    send(request("4", "ae/tool/list", ""));
    send(request("3", "shutdown", ""));

    // The reader takes the client's messages in order on its own thread; give it the moment it
    // needs, which the client's stalled output must not lengthen.
    Thread.sleep(1000);
    assertEquals(move("1", "corner", 0), take(worker));
    assertEquals(request("4", "ae/tool/list", ""), take(worker));
    send(notification("exit", ""));
    List<String> read = readUntilEnd(output, status);
    assertEquals(0, status.get());
    assertTrue(
        read.contains(
            "{\"error\":{\"code\":-32800,\"message\":\"Request cancelled\"},\"id\":2,\"jsonrpc\":\"2.0\"}"),
        read.toString());
    assertTrue(read.contains("{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":null}"), read.toString());
    List<String> previews =
        read.stream().filter(message -> message.contains("ae/tool/preview")).toList();
    // The writer may hold one preview when the client stops reading; every later one takes the
    // place of the unsent one before it, so at most one more waits, and it is the newest.
    assertTrue(previews.size() <= 2, read.toString());
    assertTrue(previews.getLast().contains("\"n\":199"), read.toString());
  }

  @Test
  void exitWritesEverythingThatWaitsForTheClientBeforeTheSessionEnds() throws Exception {
    var output = new TestPipe(16);
    CompletableFuture<Integer> status = serve(output.output());
    send(request("0", "initialize", "{\"rootUri\":\"file:///site\"}"));
    var compile = await(Launcher.Role.COMPILE);
    take(compile);
    for (int message = 0; message < 20; message++) {
      compile.channel().send(json(notification("ae/resync", "{\"n\":" + message + "}")));
    }
    // What a child wrote reaches the client queue once its pump has read it, and `exit` writes what
    // the queue holds then.
    Thread.sleep(500);
    send(request("1", "shutdown", ""));

    send(notification("exit", ""));
    List<String> read = readUntilEnd(output, status);

    assertEquals(0, status.get());
    assertEquals(22, read.size());
    assertTrue(compile.destroyed());
  }

  @Test
  void exitStillDetectsAStallAfterTheClientReadsOneMorePart() throws Exception {
    var exitRead = new CompletableFuture<Void>();
    var timers = new ConcurrentLinkedQueue<Runnable>();
    var output = new GatedOutput();
    var streams =
        new ServeServer.Streams(
            observeEof(exitRead), output, new PrintStream(OutputStream.nullOutputStream()));
    var status =
        CompletableFuture.supplyAsync(
            () -> {
              try {
                return ServeServer.run(
                    streams, PROTOCOL, children, site, (_, task) -> timers.add(task));
              } catch (IOException failure) {
                throw new CompletionException(failure);
              }
            },
            Front.OWN_THREAD);
    Path ledger = site.resolve(".ae/jobs/serve-1");
    try {
      send(request("0", "initialize", "{\"rootUri\":\"file:///site\"}"));
      Front.within(output.headerStarted::get);
      send(request("1", "shutdown", ""));
      send(notification("exit", ""));
      input.close();
      Front.within(exitRead::get);
      assertTrue(Files.exists(ledger));

      output.releaseHeader.countDown();
      Front.within(output.bodyStarted::get);
      // The header's timer sees progress. Only a timer armed during the drain can detect this
      // stall.
      timers.remove().run();
      assertEquals(1, timers.size(), "the blocked body needs its own stall timer after exit");
      timers.remove().run();

      int result = Front.within(status::get);
      assertEquals(0, result);
      assertTrue(children.last(Launcher.Role.COMPILE).destroyed());
      assertTrue(Files.notExists(ledger));
      output.releaseBody.countDown();
      Front.within(output.flushStarted::get);
      assertTrue(timers.isEmpty(), "a writer that resumes after teardown must not arm a timer");
    } finally {
      input.close();
      output.releaseHeader.countDown();
      output.releaseBody.countDown();
      Front.within(status::get);
      children.last(Launcher.Role.COMPILE).exit();
    }
  }

  /// EOF is read after the router has handled the last complete client frame.
  private InputStream observeEof(CompletableFuture<Void> eof) {
    return new FilterInputStream(input.input()) {
      @Override
      public int read() throws IOException {
        int value = super.read();
        if (value < 0) eof.complete(null);
        return value;
      }

      @Override
      public int read(byte[] bytes, int offset, int length) throws IOException {
        int count = super.read(bytes, offset, length);
        if (count < 0) eof.complete(null);
        return count;
      }
    };
  }

  /// Allows one frame header to finish while holding the next part of the same frame.
  private static final class GatedOutput extends OutputStream {
    private final CompletableFuture<Void> headerStarted = new CompletableFuture<>();
    private final CompletableFuture<Void> bodyStarted = new CompletableFuture<>();
    private final CompletableFuture<Void> flushStarted = new CompletableFuture<>();
    private final CountDownLatch releaseHeader = new CountDownLatch(1);
    private final CountDownLatch releaseBody = new CountDownLatch(1);

    @Override
    public void write(int value) {
      throw new AssertionError("the test protocol writes whole parts");
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
      if (headerStarted.complete(null)) {
        awaitRelease(releaseHeader);
      } else if (bodyStarted.complete(null)) {
        awaitRelease(releaseBody);
      }
    }

    @Override
    public void flush() {
      flushStarted.complete(null);
    }

    private static void awaitRelease(CountDownLatch release) throws IOException {
      try {
        if (!release.await(30, TimeUnit.SECONDS)) throw new IOException("output was not released");
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IOException(failure);
      }
    }
  }

  @Test
  void aClientStreamThatFailsEndsTheSessionWithTheFailure() throws Exception {
    OutputStream failing =
        new OutputStream() {
          @Override
          public void write(int value) throws IOException {
            throw new IOException("the client's stream is closed");
          }
        };
    CompletableFuture<Integer> status = serve(failing);

    send(request("0", "initialize", "{\"rootUri\":\"file:///site\"}"));

    var failure = assertThrows(AssertionError.class, () -> Front.within(status::get));
    assertInstanceOf(IOException.class, rootCause(failure));
  }

  private static Throwable rootCause(Throwable thrown) {
    Throwable cause = thrown;
    while (cause.getCause() != null) {
      cause = cause.getCause();
    }
    return cause;
  }

  private static JsonObject json(String message) {
    var read =
        (ReadResult.Accepted) CanonicalJson.readValue(message.getBytes(StandardCharsets.UTF_8));
    return (JsonObject) read.value();
  }
}

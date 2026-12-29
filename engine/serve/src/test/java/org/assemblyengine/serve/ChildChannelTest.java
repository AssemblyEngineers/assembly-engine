package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.junit.jupiter.api.Test;

/// A child's end of the pipe: it asks for an input only when it has none it asked for, the retained
/// snapshot takes no turn of its own, and the end of the pipe ends its inputs.
class ChildChannelTest {
  private static final int JOB_ID_LENGTH = 64;
  private static final int REGISTRATION_WAIT_SECONDS = 5;

  @Test
  void jobRegistrationWaitsForMatchingAcknowledgment() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    String job = "a".repeat(JOB_ID_LENGTH);
    var registration =
        CompletableFuture.runAsync(
            () -> {
              try {
                channel.registerJob(new JsonString("1"), job);
              } catch (IOException failure) {
                throw new RuntimeException(failure);
              }
            },
            Front.OWN_THREAD);
    try {
      var frame = (Frames.Control) Frames.read(output.input(), Long.MAX_VALUE).orElseThrow();
      assertEquals(
          new Controls.JobRegister(new JsonString("1"), job), Controls.report(frame.value()));
      assertFalse(registration.isDone());
      Frames.writeControl(input.output(), Controls.jobAck(job));
      Front.within(registration::get);
      channel.jobEnded(job, new JsonObject(Map.of()));
      var ended = (Frames.Control) Frames.read(output.input(), Long.MAX_VALUE).orElseThrow();
      assertEquals(
          new Controls.JobEnded(job, new JsonObject(Map.of())), Controls.report(ended.value()));
    } finally {
      channel.close();
    }
  }

  @Test
  void wrongJobAcknowledgmentFailsRegistration() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    var registration =
        CompletableFuture.runAsync(
            () -> {
              try {
                channel.registerJob(new JsonString("1"), "a".repeat(JOB_ID_LENGTH));
              } catch (IOException failure) {
                throw new RuntimeException(failure);
              }
            },
            Front.OWN_THREAD);
    try {
      Frames.read(output.input(), Long.MAX_VALUE);
      Frames.writeControl(input.output(), Controls.jobAck("b".repeat(JOB_ID_LENGTH)));
      assertThrows(
          ExecutionException.class,
          () -> registration.get(REGISTRATION_WAIT_SECONDS, TimeUnit.SECONDS));
    } finally {
      channel.close();
    }
  }

  @Test
  void seedScalarFailureReportsWithoutAnotherTake() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var checks = new AtomicInteger();
    var channel =
        new ChildChannel(
            input.input(),
            output.output(),
            length -> checks.incrementAndGet() == 2 ? Integer.MAX_VALUE : length);
    var taken =
        CompletableFuture.supplyAsync(() -> {
          try {
            return channel.take();
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    Frames.read(output.input(), Long.MAX_VALUE);
    Frames.writeControl(input.output(), new JsonObject(Map.of("x", new JsonString("y"))));
    var report =
        CompletableFuture.supplyAsync(() -> {
          try {
            return Frames.read(output.input(), Long.MAX_VALUE);
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    try {
      boolean reportObserved = false;
      try {
        var frame = report.get(2, TimeUnit.SECONDS);
        if (frame.isPresent() && frame.get() instanceof Frames.Control control) {
          reportObserved = Controls.report(control.value()) instanceof Controls.InputResourceFailed;
        }
      } catch (java.util.concurrent.TimeoutException | ExecutionException | IOException failure) {
        reportObserved = false;
      }
      assertTrue(reportObserved, "scalar representability report flushed");
      assertFalse(taken.isDone());
      Frames.writeMessage(input.output(), "{}".getBytes(StandardCharsets.UTF_8));
      input.output().close();
      var failure = assertThrows(ExecutionException.class, () -> taken.get(5, TimeUnit.SECONDS));
      assertInstanceOf(ControlTransfer.ScalarTooLarge.class, failure.getCause().getCause());
    } finally {
      channel.close();
    }
  }

  @Test
  void invalidIncompleteAndBrokenInputAreNotResourceReports() throws Exception {
    var broken =
        new InputStream() {
          @Override
          public int read() throws IOException {
            throw new IOException("input failed");
          }

          @Override
          public int read(byte[] bytes, int offset, int length) throws IOException {
            throw new IOException("input failed");
          }
        };
    for (InputStream input :
        List.of(
            new ByteArrayInputStream("bad\r\n".getBytes(StandardCharsets.UTF_8)),
            new ByteArrayInputStream("Ae-Frame: control\r\n".getBytes(StandardCharsets.UTF_8)),
            broken)) {
      var output = new ByteArrayOutputStream();
      var channel = new ChildChannel(input, output, length -> Integer.MAX_VALUE);
      assertThrows(IOException.class, channel::take);
      var reports = new ByteArrayInputStream(output.toByteArray());
      var take = (Frames.Control) Frames.read(reports, Long.MAX_VALUE).orElseThrow();
      assertInstanceOf(Controls.Take.class, Controls.report(take.value()));
      assertTrue(Frames.read(reports, Long.MAX_VALUE).isEmpty());
    }
  }

  @Test
  void resourceReportOutputFailureTerminatesTake() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var checks = new AtomicInteger();
    var inputWritten = new CountDownLatch(1);
    var destination = output.output();
    var failingOutput =
        new OutputStream() {
          @Override
          public void write(int value) throws IOException {
            if (checks.get() == 2) {
              // The reader can report the overflow before the writer sends the completion marker.
              // Let the writer finish before the failed report closes the input pipe.
              try {
                assertTrue(inputWritten.await(5, TimeUnit.SECONDS));
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
              }
              throw new IOException("report write failed");
            }
            destination.write(value);
          }

          @Override
          public void close() throws IOException {
            destination.close();
          }
        };
    var channel =
        new ChildChannel(
            input.input(),
            failingOutput,
            length -> checks.incrementAndGet() == 2 ? Integer.MAX_VALUE : length);
    var taken =
        CompletableFuture.supplyAsync(() -> {
          try {
            return channel.take();
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    try {
      Frames.read(output.input(), Long.MAX_VALUE);
      Frames.writeControl(input.output(), new JsonObject(Map.of("x", new JsonString("y"))));
      inputWritten.countDown();
      var failure = assertThrows(ExecutionException.class, () -> taken.get(5, TimeUnit.SECONDS));
      var cause = assertInstanceOf(IOException.class, failure.getCause().getCause());
      assertEquals("report write failed", cause.getMessage());
      assertTrue(Frames.read(output.input(), Long.MAX_VALUE).isEmpty());
    } finally {
      channel.close();
    }
  }

  @Test
  void resourceFailureIsAControlAndRejectsMalformedValues() throws Exception {
    var output = new TestPipe();
    var channel = new ChildChannel(new TestPipe().input(), output.output());
    channel.resourceFailed(2, "B", Map.of("a.ae", -1));
    var frame = (Frames.Control) Frames.read(output.input(), Long.MAX_VALUE).orElseThrow();
    var report = assertInstanceOf(Controls.ResourceFailed.class, Controls.report(frame.value()));
    assertEquals(2, report.compile());
    assertEquals("B", report.snapshot());
    assertEquals(new JsonObject(Map.of("a.ae", new JsonInteger(-1))), report.versions());

    var members = new java.util.LinkedHashMap<>(frame.value().members());
    members.put("versions", new JsonObject(Map.of("a.ae", new JsonString("bad"))));
    assertThrows(IOException.class, () -> Controls.report(new JsonObject(members)));
    members.put("versions", new JsonObject(Map.of("a.ae", new JsonInteger(2147483648L))));
    assertThrows(IOException.class, () -> Controls.report(new JsonObject(members)));
    members.remove("versions");
    assertThrows(IOException.class, () -> Controls.report(new JsonObject(members)));
    channel.close();
  }

  @Test
  void closeWakesAWriterWaitingBehindABlockedWrite() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var output =
        new OutputStream() {
          @Override
          public void write(int value) throws IOException {
            entered.countDown();
            try {
              release.await();
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
              throw new IOException(interrupted);
            }
          }
        };
    var channel = new ChildChannel(new TestPipe().input(), output);
    var first =
        CompletableFuture.runAsync(() -> {
          try {
            channel.bound(1, "A", new JsonObject(Map.of()));
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    var second =
        CompletableFuture.runAsync(() -> {
          try {
            channel.send(new JsonObject(Map.of()));
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    try {
      channel.close();
      assertThrows(ExecutionException.class, () -> second.get(5, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      assertThrows(ExecutionException.class, () -> first.get(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void aFlushedResponseSucceedsWhenInputEndsBeforeTheWriterReturns() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var responseFlushed = new CountDownLatch(1);
    var releaseFlush = new CountDownLatch(1);
    var writer = new AtomicReference<Thread>();
    var stream =
        new FilterOutputStream(output.output()) {
          @Override
          public void flush() throws IOException {
            super.flush();
            if (Thread.currentThread().equals(writer.get())) {
              responseFlushed.countDown();
              try {
                assertTrue(releaseFlush.await(5, TimeUnit.SECONDS));
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
              }
            }
          }
        };
    var channel = new ChildChannel(input.input(), stream);

    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      try {
        var take = threads.submit(channel::take);
        assertInstanceOf(
            Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
        var send =
            threads.submit(() -> {
              writer.set(Thread.currentThread());
              channel.send(new JsonObject(Map.of()));
              return null;
            });
        assertTrue(responseFlushed.await(5, TimeUnit.SECONDS));
        assertInstanceOf(
            Frames.Message.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
        input.close();
        assertEquals(Optional.empty(), take.get(5, TimeUnit.SECONDS));

        releaseFlush.countDown();
        send.get(5, TimeUnit.SECONDS);
        assertThrows(IOException.class, () -> channel.send(new JsonObject(Map.of())));
      } finally {
        releaseFlush.countDown();
        channel.close();
      }
    }
  }

  @Test
  void outputFailureEndsTheChannel() throws Exception {
    var output =
        new OutputStream() {
          @Override
          public void write(int value) throws IOException {
            throw new IOException("write failed");
          }
        };
    var channel = new ChildChannel(new TestPipe().input(), output);

    assertThrows(IOException.class, () -> channel.bound(1, "A", new JsonObject(Map.of())));
    assertThrows(IOException.class, channel::take);
    assertThrows(IOException.class, () -> channel.prepareBound(2, "B", new JsonObject(Map.of())));
  }

  @Test
  void closeWakesBothBlockedTakeAndPreparation() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    var taken =
        CompletableFuture.supplyAsync(() -> {
          try {
            return channel.take();
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
    var prepared =
        CompletableFuture.runAsync(() -> {
          try {
            channel.prepareBound(2, "B", new JsonObject(Map.of()));
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());

    channel.close();
    assertThrows(ExecutionException.class, () -> taken.get(5, TimeUnit.SECONDS));
    assertThrows(ExecutionException.class, () -> prepared.get(5, TimeUnit.SECONDS));
  }

  @Test
  void rawBoundDoesNotWaitForAnAcknowledgmentBeforeTake() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    channel.bound(1, "A", new JsonObject(Map.of()));
    var report = (Frames.Control) Frames.read(output.input(), Long.MAX_VALUE).orElseThrow();
    assertInstanceOf(Controls.Bound.class, Controls.report(report.value()));
    var taken =
        CompletableFuture.supplyAsync(() -> {
          try {
            return channel.take();
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
    Frames.writeMessage(input.output(), "{}".getBytes(StandardCharsets.UTF_8));
    assertInstanceOf(Delivery.Message.class, taken.get(5, TimeUnit.SECONDS).orElseThrow());
    channel.close();
  }

  @Test
  void retainedAndInputWaitInOrderWhileAcknowledgmentPassesThem() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    var prepared =
        CompletableFuture.runAsync(() -> {
          try {
            channel.prepareBound(2, "B", new JsonObject(Map.of()));
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
    var checkpoint = new JsonObject(Map.of("source", new JsonString("captured".repeat(20_000))));
    var retained =
        new Delivery.Retained(
            Optional.of("A"),
            true,
            Optional.of(
                new Delivery.Load(
                    Map.of("fixture.used", "sha256:123"),
                    List.of("fixture.used"),
                    java.util.List.of(),
                    Optional.of(checkpoint))));
    Frames.writeControl(input.output(), Controls.retained(retained));
    Frames.writeMessage(input.output(), "{}".getBytes(StandardCharsets.UTF_8));
    Frames.writeControl(input.output(), Controls.boundAck(2, "B"));
    prepared.get(5, TimeUnit.SECONDS);

    assertEquals(retained, channel.take().orElseThrow());
    assertInstanceOf(Delivery.Message.class, channel.take().orElseThrow());
    input.close();
    assertEquals(Optional.empty(), channel.take());
    channel.close();
  }

  @Test
  void concurrentPreparationIsRejectedWithoutDisturbingTheFirst() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    var prepared =
        CompletableFuture.runAsync(() -> {
          try {
            channel.prepareBound(2, "B", new JsonObject(Map.of()));
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());

    assertThrows(IOException.class, () -> channel.prepareBound(3, "C", new JsonObject(Map.of())));
    Frames.writeControl(input.output(), Controls.boundAck(2, "B"));
    prepared.get(5, TimeUnit.SECONDS);
    channel.close();
  }

  @Test
  void interruptionEndsPreparationAndWakesTake() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    var taken =
        CompletableFuture.supplyAsync(() -> {
          try {
            return channel.take();
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
    var result = new CompletableFuture<IOException>();
    var publisher =
        Thread.ofPlatform()
            .start(() -> {
              try {
                channel.prepareBound(2, "B", new JsonObject(Map.of()));
                result.completeExceptionally(new AssertionError("preparation returned"));
              } catch (IOException failure) {
                result.complete(failure);
              }
            });
    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());

    publisher.interrupt();
    assertTrue(result.get(5, TimeUnit.SECONDS).getMessage().contains("interrupted"));
    assertThrows(ExecutionException.class, () -> taken.get(5, TimeUnit.SECONDS));
    publisher.join(5000);
    assertFalse(publisher.isAlive());
  }

  @Test
  void wrongSnapshotAndStaleAcknowledgmentEndPreparation() throws Exception {
    for (var ack : List.of(Controls.boundAck(2, "A"), Controls.boundAck(1, "A"))) {
      var input = new TestPipe();
      var output = new TestPipe();
      var channel = new ChildChannel(input.input(), output.output());
      var prepared =
          CompletableFuture.runAsync(() -> {
            try {
              channel.prepareBound(2, "B", new JsonObject(Map.of()));
            } catch (IOException failure) {
              throw new RuntimeException(failure);
            }
          });
      assertInstanceOf(
          Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
      Frames.writeControl(input.output(), ack);
      assertThrows(ExecutionException.class, () -> prepared.get(5, TimeUnit.SECONDS));
      assertThrows(IOException.class, channel::take);
    }
  }

  @Test
  void duplicateAcknowledgmentCannotReleaseTheNextPreparation() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    var first =
        CompletableFuture.runAsync(() -> {
          try {
            channel.prepareBound(2, "B", new JsonObject(Map.of()));
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
    Frames.writeControl(input.output(), Controls.boundAck(2, "B"));
    first.get(5, TimeUnit.SECONDS);
    var second =
        CompletableFuture.runAsync(() -> {
          try {
            channel.prepareBound(3, "C", new JsonObject(Map.of()));
          } catch (IOException failure) {
            throw new RuntimeException(failure);
          }
        });
    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
    Frames.writeControl(input.output(), Controls.boundAck(2, "B"));
    assertThrows(ExecutionException.class, () -> second.get(5, TimeUnit.SECONDS));
    assertThrows(IOException.class, channel::take);
  }

  @Test
  void preparationWaitsForTheMatchingAcknowledgmentWithoutATake() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    var prepared =
        CompletableFuture.runAsync(() -> {
          try {
            channel.prepareBound(2, "B", new JsonObject(Map.of()));
          } catch (Exception failure) {
            throw new RuntimeException(failure);
          }
        });

    Frames.Control report =
        (Frames.Control) Frames.read(output.input(), Long.MAX_VALUE).orElseThrow();
    assertInstanceOf(Controls.PrepareBound.class, Controls.report(report.value()));
    assertFalse(prepared.isDone());
    Frames.writeControl(input.output(), Controls.boundAck(2, "B"));
    prepared.get(5, TimeUnit.SECONDS);
    assertTrue(prepared.isDone());
    channel.close();
  }

  @Test
  void wrongAcknowledgmentEndsTheWaitingPreparation() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    var prepared =
        CompletableFuture.runAsync(() -> {
          try {
            channel.prepareBound(2, "B", new JsonObject(Map.of()));
          } catch (Exception failure) {
            throw new RuntimeException(failure);
          }
        });

    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
    Frames.writeControl(input.output(), Controls.boundAck(1, "B"));
    assertThrows(ExecutionException.class, () -> prepared.get(5, TimeUnit.SECONDS));
    assertThrows(java.io.IOException.class, () -> channel.send(new JsonObject(Map.of())));
  }

  @Test
  void endOfInputWakesTheWaitingPreparation() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    var prepared =
        CompletableFuture.runAsync(() -> {
          try {
            channel.prepareBound(2, "B", new JsonObject(Map.of()));
          } catch (Exception failure) {
            throw new RuntimeException(failure);
          }
        });

    assertInstanceOf(
        Frames.Control.class, Frames.read(output.input(), Long.MAX_VALUE).orElseThrow());
    input.close();
    assertThrows(ExecutionException.class, () -> prepared.get(5, TimeUnit.SECONDS));
    assertThrows(java.io.IOException.class, () -> channel.send(new JsonObject(Map.of())));
  }

  @Test
  void theRetainedSnapshotAnswersNoAskAndEachOtherInputAnswersOne() throws Exception {
    var front = new ByteArrayOutputStream();
    Frames.writeControl(
        front,
        Controls.retained(new Delivery.Retained(Optional.of("abc"), true, Optional.empty())));
    Frames.writeMessage(front, "{}".getBytes(StandardCharsets.UTF_8));
    Frames.writeControl(front, Controls.unreadable());
    Frames.writeControl(front, Controls.activate());
    var asks = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(front.toByteArray()), asks);

    var taken = new ArrayList<Delivery>();
    for (Optional<Delivery> next = channel.take(); next.isPresent(); next = channel.take()) {
      taken.add(next.orElseThrow());
    }

    assertEquals(new Delivery.Retained(Optional.of("abc"), true, Optional.empty()), taken.get(0));
    assertInstanceOf(Delivery.Message.class, taken.get(1));
    assertEquals(new Delivery.Unreadable(), taken.get(2));
    assertEquals(new Delivery.Activate(), taken.get(3));
    // One ask for the retained snapshot and the message it came before, one for the unreadable
    // body and one for the end of the pipe.
    assertEquals(4, frames(asks.toByteArray()).size());
  }

  @Test
  void activationIsNotAChildReport() {
    assertThrows(IOException.class, () -> Controls.report(Controls.activate()));
  }

  @Test
  void aTakenResynchronizationReportsWhetherDocumentsWait() throws Exception {
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(InputStream.nullInputStream(), output);

    channel.resynchronizationTakenWaiting();
    channel.resynchronizationTakenDone();

    List<Frames.Frame> frames = frames(output.toByteArray());
    assertEquals(
        new Controls.ResynchronizationTaken(true),
        Controls.report(((Frames.Control) frames.get(0)).value()));
    assertEquals(
        new Controls.ResynchronizationTaken(false),
        Controls.report(((Frames.Control) frames.get(1)).value()));
  }

  private static List<Frames.Frame> frames(byte[] bytes) throws Exception {
    var input = new ByteArrayInputStream(bytes);
    var frames = new ArrayList<Frames.Frame>();
    for (var frame = Frames.read(input, Long.MAX_VALUE);
        frame.isPresent();
        frame = Frames.read(input, Long.MAX_VALUE)) {
      frames.add(frame.orElseThrow());
    }
    return frames;
  }
}

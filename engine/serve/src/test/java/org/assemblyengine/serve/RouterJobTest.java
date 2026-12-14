package org.assemblyengine.serve;

import static org.assemblyengine.serve.Front.request;
import static org.assemblyengine.serve.Front.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Registration and worker-stop cleanup at the session boundary.
class RouterJobTest {
  private static final int JOB_ID_LENGTH = 64;
  private static final int REQUEST_BUFFER_BYTES = 1000;
  private static final int REGISTERED_JOB_NUMBER = 1;
  private static final int POLL_INTERVAL_MILLIS = 10;
  private static final int OPERATION_TIMEOUT_SECONDS = 10;
  private static final int ACK_TIMEOUT_MILLIS = 200;
  private static final int EXPECTED_ONE_WORKER = 1;
  private static final int EXPECTED_TWO_WORKERS = 2;
  private static final int EXPECTED_ONE_MESSAGE = 1;
  private static final int EXPECTED_THREE_MESSAGES = 3;
  private static final int EXPECTED_FOUR_MESSAGES = 4;
  private static final int REQUEST_PADDING_LENGTH = 1000;
  private static final int LATCH_COUNT = 1;
  @TempDir Path site;

  @Test
  void completedRecordSurvivesWorkerReplacementUntilDiscarded() throws Exception {
    String job = "9".repeat(JOB_ID_LENGTH);
    var record = new JsonObject(Map.of("outcome", new JsonString("stopped")));
    try (var ledger = JobLedger.open(site)) {
      var front = Front.initialized(REQUEST_BUFFER_BYTES, ledger);
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      Front.within(() -> {
        worker.channel().registerJob(new JsonInteger(REGISTERED_JOB_NUMBER), job);
        return null;
      });
      worker.channel().jobEnded(job, record);
      front.reply(worker, result("1", "null"));
      front.read();
      worker.exit();
      Front.within(() -> {
        while (!worker.destroyed()) Thread.sleep(POLL_INTERVAL_MILLIS);
        return null;
      });
      front.read();
      front.send(request("2", "ae/job/discard", "{\"job\":\"" + job + "\"}"));
      var replacement = front.worker();
      front.delivery(replacement);
      var retained = (Delivery.Completed) front.delivery(replacement);
      assertEquals(record, retained.jobs().members().get(job));
      front.take(replacement);
      Front.within(() -> {
        replacement.channel().beginJobDiscard(job);
        return null;
      });
      replacement.channel().jobDiscarded(job);
      front.reply(replacement, result("2", "null"));
      front.read();
      front.send(request("3", "ae/job/result", "{}"));
      front.delivery(replacement);
      var updated = (Delivery.Completed) front.delivery(replacement);
      assertTrue(updated.jobs().members().isEmpty());
      front.take(replacement);
      front.router.finish();
    }
  }

  @Test
  void cleansAnAcknowledgedDiscardAfterExitWhenTheWorkerDidNotUnlink() throws Exception {
    String job = "9".repeat(JOB_ID_LENGTH);
    String params = "{\"job\":\"" + job + "\"}";
    try (var ledger = JobLedger.open(site)) {
      var front = Front.initialized(REQUEST_BUFFER_BYTES, ledger);
      try {
        front.send(request("1", "ae/job/start", "{}"));
        var worker = front.worker();
        front.take(worker);
        front.take(worker);
        Front.within(() -> {
          worker.channel().registerJob(new JsonInteger(REGISTERED_JOB_NUMBER), job);
          return null;
        });
        Path directory = Files.createDirectory(site.resolve(".ae/jobs").resolve(job));
        Files.writeString(directory.resolve("solution"), "staged bytes");
        worker.channel().jobEnded(job, new JsonObject(Map.of("outcome", new JsonString("done"))));
        front.reply(worker, result("1", "null"));
        front.read();

        String discard = request("2", "ae/job/discard", params);
        front.send(discard);
        front.take(worker);
        front.take(worker);
        assertEquals(discard, front.take(worker));
        Front.within(() -> {
          worker.channel().beginJobDiscard(job);
          return null;
        });
        worker.delayExit();
        String lookup = request("3", "ae/job/result", params);
        try {
          worker.exit();
          assertTrue(front.read().contains("Worker stopped"));
          front.send(lookup);
          assertEquals(EXPECTED_ONE_WORKER, front.children.of(Launcher.Role.WORKER).size());
          assertTrue(Files.exists(directory.resolve("solution")));
        } finally {
          worker.releaseExit();
        }
        assertTrue(front.read().contains("\"jobs\":[]"));
        assertFalse(Files.exists(directory));
        FakeChildren.FakeChild replacement;
        synchronized (front.router) {
          replacement = front.worker();
        }
        front.take(replacement);
        assertEquals(lookup, front.take(replacement));
      } finally {
        front.router.finish();
      }
    }
  }

  @Test
  void registrationNamesTheOutstandingStartAfterAnotherRequestIsTaken() throws Exception {
    try (var ledger = JobLedger.open(site)) {
      var front = Front.initialized(REQUEST_BUFFER_BYTES, ledger);
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      front.send(request("2", "ae/job/list", ""));
      front.take(worker);
      Front.within(() -> {
        worker
            .channel()
            .registerJob(new JsonInteger(REGISTERED_JOB_NUMBER), "b".repeat(JOB_ID_LENGTH));
        return null;
      });
      assertEquals(
          "b".repeat(JOB_ID_LENGTH) + "\n", Files.readString(site.resolve(".ae/jobs/serve-1")));
      front.router.finish();
    }
  }

  @Test
  void pendingAppendDoesNotBlockTheFrontAndFencesRetiredWorker() throws Exception {
    String job = "b".repeat(JOB_ID_LENGTH);
    var entered = new CountDownLatch(LATCH_COUNT);
    var release = new CountDownLatch(LATCH_COUNT);
    try (var ledger = JobLedger.open(site)) {
      var front =
          Front.initialized(
              REQUEST_BUFFER_BYTES,
              ledger,
              (owner, id) -> {
                entered.countDown();
                try {
                  if (!release.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    throw new IOException("append timed out");
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IOException(failure);
                }
                owner.register(id);
              });
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      var acknowledged =
          CompletableFuture.runAsync(
              () -> {
                try {
                  worker.channel().registerJob(new JsonInteger(REGISTERED_JOB_NUMBER), job);
                } catch (IOException failure) {
                  throw new CompletionException(failure);
                }
              },
              Front.OWN_THREAD);
      assertTrue(entered.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      org.junit.jupiter.api.Assertions.assertThrows(
          TimeoutException.class,
          () -> acknowledged.get(ACK_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
      front.send("[]");
      assertTrue(front.read().contains("Invalid Request"));
      worker.delayExit();
      worker.exit();
      Front.within(() -> {
        while (!worker.destroyed()) Thread.sleep(POLL_INTERVAL_MILLIS);
        return null;
      });
      front.send(request("3", "ae/job/list", ""));
      assertEquals(EXPECTED_ONE_WORKER, front.children.of(Launcher.Role.WORKER).size());
      CompletableFuture<Void> finished = front.router.finishAsync();
      worker.releaseExit();
      assertFalse(finished.isDone());
      release.countDown();
      finished.get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      org.junit.jupiter.api.Assertions.assertThrows(
          ExecutionException.class,
          () -> acknowledged.get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      assertEquals(job + "\n", Files.readString(site.resolve(".ae/jobs/serve-1")));
      assertFalse(Files.exists(site.resolve(".ae/jobs").resolve(job)));
    } finally {
      release.countDown();
    }
  }

  @Test
  void appendFailureEndsSessionWithoutAcknowledgment() throws Exception {
    try (var ledger = JobLedger.open(site)) {
      var front =
          Front.initialized(
              REQUEST_BUFFER_BYTES,
              ledger,
              (_, _) -> {
                throw new IOException("append failed");
              });
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      worker.report(
          Controls.jobRegister(new JsonInteger(REGISTERED_JOB_NUMBER), "c".repeat(JOB_ID_LENGTH)));
      assertTrue(
          org.junit.jupiter.api.Assertions.assertThrows(
                      ExecutionException.class,
                      () -> front.router.end().get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                  .getCause()
              instanceof IOException);
      front
          .router
          .finishAsync()
          .handle((_, _) -> null)
          .get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      assertEquals("", Files.readString(site.resolve(".ae/jobs/serve-1")));
    }
  }

  @Test
  void duplicateRegistrationRetiresTheWorkerWhileAppendIsPending() throws Exception {
    var entered = new CountDownLatch(LATCH_COUNT);
    var release = new CountDownLatch(LATCH_COUNT);
    try (var ledger = JobLedger.open(site)) {
      var front =
          Front.initialized(
              REQUEST_BUFFER_BYTES,
              ledger,
              (owner, id) -> {
                entered.countDown();
                try {
                  if (!release.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    throw new IOException("append timed out");
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IOException(failure);
                }
                owner.register(id);
              });
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      worker.report(
          Controls.jobRegister(new JsonInteger(REGISTERED_JOB_NUMBER), "d".repeat(JOB_ID_LENGTH)));
      assertTrue(entered.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      worker.report(
          Controls.jobRegister(new JsonInteger(REGISTERED_JOB_NUMBER), "d".repeat(JOB_ID_LENGTH)));
      Front.within(() -> {
        while (!worker.destroyed()) Thread.sleep(POLL_INTERVAL_MILLIS);
        return null;
      });
      release.countDown();
      front.router.finishAsync().get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } finally {
      release.countDown();
    }
  }

  @Test
  void replacementWaitsForAppendAndActualExit() throws Exception {
    var entered = new CountDownLatch(LATCH_COUNT);
    var release = new CountDownLatch(LATCH_COUNT);
    try (var ledger = JobLedger.open(site)) {
      var front =
          Front.initialized(
              REQUEST_BUFFER_BYTES,
              ledger,
              (owner, id) -> {
                entered.countDown();
                try {
                  if (!release.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    throw new IOException("append timed out");
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IOException(failure);
                }
                owner.register(id);
              });
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      worker.report(
          Controls.jobRegister(new JsonInteger(REGISTERED_JOB_NUMBER), "e".repeat(JOB_ID_LENGTH)));
      assertTrue(entered.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      worker.delayExit();
      worker.exit();
      Front.within(() -> {
        while (!worker.destroyed()) Thread.sleep(POLL_INTERVAL_MILLIS);
        return null;
      });
      front.send(request("2", "ae/job/list", ""));
      release.countDown();
      Front.within(() -> {
        while (Files.size(site.resolve(".ae/jobs/serve-1")) == 0)
          Thread.sleep(POLL_INTERVAL_MILLIS);
        return null;
      });
      assertEquals(EXPECTED_ONE_WORKER, front.children.of(Launcher.Role.WORKER).size());
      worker.releaseExit();
      Front.within(() -> {
        while (front.children.of(Launcher.Role.WORKER).size() != EXPECTED_TWO_WORKERS)
          Thread.sleep(POLL_INTERVAL_MILLIS);
        return null;
      });
      front.router.finish();
    } finally {
      release.countDown();
    }
  }

  @Test
  void replacementWaitsForAppendAfterWorkerExit() throws Exception {
    var entered = new CountDownLatch(LATCH_COUNT);
    var release = new CountDownLatch(LATCH_COUNT);
    try (var ledger = JobLedger.open(site)) {
      var front =
          Front.initialized(
              REQUEST_BUFFER_BYTES,
              ledger,
              (owner, id) -> {
                entered.countDown();
                try {
                  if (!release.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    throw new IOException("append timed out");
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IOException(failure);
                }
                owner.register(id);
              });
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      worker.report(
          Controls.jobRegister(new JsonInteger(REGISTERED_JOB_NUMBER), "f".repeat(JOB_ID_LENGTH)));
      assertTrue(entered.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      worker.exit();
      Front.within(() -> {
        while (!worker.destroyed()) Thread.sleep(POLL_INTERVAL_MILLIS);
        return null;
      });
      front.send(request("2", "ae/job/list", ""));
      Front.settle();
      assertEquals(EXPECTED_ONE_WORKER, front.children.of(Launcher.Role.WORKER).size());
      release.countDown();
      Front.within(() -> {
        while (front.children.of(Launcher.Role.WORKER).size() != EXPECTED_TWO_WORKERS)
          Thread.sleep(POLL_INTERVAL_MILLIS);
        return null;
      });
      front.router.finish();
    } finally {
      release.countDown();
    }
  }

  @Test
  void answeredStartCannotReceiveALateRegistrationAcknowledgment() throws Exception {
    var entered = new CountDownLatch(LATCH_COUNT);
    var release = new CountDownLatch(LATCH_COUNT);
    try (var ledger = JobLedger.open(site)) {
      var front =
          Front.initialized(
              REQUEST_BUFFER_BYTES,
              ledger,
              (owner, id) -> {
                entered.countDown();
                try {
                  if (!release.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    throw new IOException("append timed out");
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IOException(failure);
                }
                owner.register(id);
              });
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      worker.report(
          Controls.jobRegister(new JsonInteger(REGISTERED_JOB_NUMBER), "a".repeat(JOB_ID_LENGTH)));
      assertTrue(entered.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      front.reply(worker, result("1", "null"));
      front.read();
      release.countDown();
      Front.settle();
      front.send(request("3", "ae/tool/list", ""));
      Front.settle();
      assertFalse(
          front.waiting().stream()
              .anyMatch(
                  message -> message.contains("\"job\":\"" + "a".repeat(JOB_ID_LENGTH) + "\"")),
          front.waiting().toString());
      Front.within(() -> {
        while (!worker.destroyed()) Thread.sleep(POLL_INTERVAL_MILLIS);
        return null;
      });
      String stopped = front.read();
      assertTrue(stopped.contains("\"jobs\":[]"), stopped);
      front.send(request("2", "ae/job/start", "{}"));
      var replacement = front.worker();
      assertTrue(replacement != worker);
      front.take(replacement);
      assertEquals(request("3", "ae/tool/list", ""), front.take(replacement));
      assertEquals(request("2", "ae/job/start", "{}"), front.take(replacement));
      front.reply(replacement, result("2", "null"));
      assertTrue(front.read().contains("\"id\":2"));
      front.router.finish();
    } finally {
      release.countDown();
    }
  }

  @Test
  void aStartReusingAnAnsweredIdCannotReceiveItsRegistrationAcknowledgment() throws Exception {
    var entered = new CountDownLatch(LATCH_COUNT);
    var release = new CountDownLatch(LATCH_COUNT);
    String job = "a".repeat(JOB_ID_LENGTH);
    String start = request("1", "ae/job/start", "{}");
    try (var ledger = JobLedger.open(site)) {
      var front =
          Front.initialized(
              REQUEST_BUFFER_BYTES,
              ledger,
              (owner, id) -> {
                entered.countDown();
                try {
                  if (!release.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    throw new IOException("append timed out");
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                  throw new IOException(failure);
                }
                owner.register(id);
              });
      front.send(start);
      var worker = front.worker();
      front.take(worker);
      assertEquals(start, front.take(worker));
      var acknowledged =
          CompletableFuture.runAsync(
              () -> {
                try {
                  worker.channel().registerJob(new JsonInteger(REGISTERED_JOB_NUMBER), job);
                } catch (IOException failure) {
                  throw new CompletionException(failure);
                }
              },
              Front.OWN_THREAD);
      assertTrue(entered.await(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      front.reply(worker, result("1", "null"));
      assertEquals(result("1", "null"), front.read());
      front.send(start);
      assertEquals(start, front.take(worker));

      release.countDown();

      org.junit.jupiter.api.Assertions.assertThrows(
          ExecutionException.class,
          () -> acknowledged.get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      assertTrue(front.read().contains("Worker stopped"));
      assertTrue(front.read().contains("\"jobs\":[]"));
      assertEquals(job + "\n", Files.readString(site.resolve(".ae/jobs/serve-1")));
      front.router.finish();
    } finally {
      release.countDown();
    }
  }

  @Test
  void finishReportsJobCleanupFailureAfterTheClientExits() throws Exception {
    String job = "a".repeat(JOB_ID_LENGTH);
    var failure = new IOException("cannot remove stopped job");
    try (var ledger = JobLedger.open(site)) {
      var storage =
          new Router.JobStorage() {
            @Override
            public void append(JobLedger owner, String id) throws IOException {
              owner.register(id);
            }

            @Override
            public void remove(JobLedger owner, String id) throws IOException {
              assertEquals(job, id);
              throw failure;
            }
          };
      var front = Front.initialized(REQUEST_BUFFER_BYTES, ledger, storage);
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      Front.within(() -> {
        worker.channel().registerJob(new JsonInteger(REGISTERED_JOB_NUMBER), job);
        return null;
      });
      worker.delayExit();
      try {
        worker.exit();
        assertTrue(front.read().contains("Worker stopped"));
        front.router.clientEnded();
        var finished = front.router.finishAsync();
        assertFalse(finished.isDone());
        worker.releaseExit();
        var reported =
            assertThrows(
                ExecutionException.class,
                () -> finished.get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertSame(failure, reported.getCause());
      } finally {
        worker.releaseExit();
      }
    }
  }

  @Test
  void registersBeforeAcknowledgmentAndRemovesRunningJobOnTimeout() throws Exception {
    String job = "a".repeat(JOB_ID_LENGTH);
    try (var ledger = JobLedger.open(site)) {
      var front = Front.initialized(REQUEST_BUFFER_BYTES, ledger);
      front.send(request("1", "ae/job/start", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      Front.within(() -> {
        worker.channel().registerJob(new JsonInteger(REGISTERED_JOB_NUMBER), job);
        return null;
      });
      Path jobs = site.resolve(".ae/jobs");
      assertEquals(job + "\n", Files.readString(jobs.resolve("serve-1")));
      Files.createDirectory(jobs.resolve(job));
      front.reply(worker, result("1", "{\"job\":\"" + job + "\"}"));
      front.read();

      front.send(request("2", "ae/tool/begin", "{}"));
      assertTrue(front.read().contains("\"job\":\"" + job + "\""));
      front.send(request("3", "ae/job/cancel", "{\"job\":\"" + job + "\"}"));
      assertEquals(request("3", "ae/job/cancel", "{\"job\":\"" + job + "\"}"), front.take(worker));
      worker.delayExit();
      front.fire(Duration.ofSeconds(OPERATION_TIMEOUT_SECONDS));
      assertTrue(worker.destroyed());
      assertTrue(Files.exists(jobs.resolve(job)));
      assertEquals(EXPECTED_ONE_MESSAGE, front.await(EXPECTED_ONE_MESSAGE).size());
      front.send(request("4", "ae/job/list", ""));
      assertEquals(EXPECTED_ONE_WORKER, front.children.of(Launcher.Role.WORKER).size());
      front.send(
          request("5", "ae/job/list", "{\"pad\":\"" + "x".repeat(REQUEST_PADDING_LENGTH) + "\"}"));
      assertEquals(EXPECTED_THREE_MESSAGES, front.await(EXPECTED_THREE_MESSAGES).size());
      front.send(request("6", "ae/job/list", ""));
      worker.releaseExit();
      assertTrue(
          front.await(EXPECTED_FOUR_MESSAGES).getLast().contains("\"jobs\":[\"" + job + "\"]"));
      assertFalse(Files.exists(jobs.resolve(job)));
      Front.within(() -> {
        while (front.children.of(Launcher.Role.WORKER).size() < EXPECTED_TWO_WORKERS)
          Thread.sleep(POLL_INTERVAL_MILLIS);
        return null;
      });
      front.router.finish();
    }
  }
}

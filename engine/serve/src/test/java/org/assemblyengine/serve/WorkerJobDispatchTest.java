package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.junit.jupiter.api.Test;

/// The worker routes job operations to its supplied handler while retaining list dispatch.
class WorkerJobDispatchTest {
  private static final int LATCH_COUNT = 1;
  private static final int WAIT_SECONDS = 10;
  private static final int PREPARATION_TIMEOUT_MILLIS = 200;
  private static final int SUCCESS_STATUS = 0;

  @Test
  void toolTakenBeforeStartFinishesBeforeJobPreparation() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var entered = new CountDownLatch(LATCH_COUNT);
    var release = new CountDownLatch(LATCH_COUNT);
    var prepared = new CompletableFuture<Boolean>();
    try (var authoring = Executors.newSingleThreadExecutor()) {
      var status =
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  return Worker.run(
                      new ChildChannel(input.input(), output.output()),
                      (_, _) -> new JsonArray(List.of()),
                      (_, _, _) -> {
                        entered.countDown();
                        try {
                          if (!release.await(WAIT_SECONDS, TimeUnit.SECONDS))
                            throw new IOException("tool timed out");
                        } catch (InterruptedException failure) {
                          Thread.currentThread().interrupt();
                          throw new IOException(failure);
                        }
                      },
                      (_, _, _) -> authoring.execute(() -> prepared.complete(true)),
                      authoring);
                } catch (IOException failure) {
                  throw new IllegalStateException(failure);
                }
              },
              Front.OWN_THREAD);
      try {
        Frames.writeMessage(
            input.output(),
            Front.request("1", "ae/tool/begin", "{}").getBytes(StandardCharsets.UTF_8));
        org.junit.jupiter.api.Assertions.assertTrue(entered.await(WAIT_SECONDS, TimeUnit.SECONDS));
        Frames.writeMessage(
            input.output(),
            Front.request("2", "ae/job/start", "{}").getBytes(StandardCharsets.UTF_8));
        org.junit.jupiter.api.Assertions.assertThrows(
            TimeoutException.class,
            () -> prepared.get(PREPARATION_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
        release.countDown();
        assertEquals(true, Front.within(prepared::get));
      } finally {
        release.countDown();
        input.close();
        assertEquals(Integer.valueOf(SUCCESS_STATUS), Front.within(status::get));
      }
    }
  }

  @Test
  void dispatchesJobOperationsOnTheWorkerChannel() throws Exception {
    var input = new TestPipe();
    var output = new TestPipe();
    var handled = new CompletableFuture<String>();
    var status =
        CompletableFuture.supplyAsync(
            () -> {
              try {
                return Worker.run(
                    new ChildChannel(input.input(), output.output()),
                    (_, _) -> new JsonArray(List.of()),
                    (_, _, _) -> {},
                    (_, message, _) ->
                        handled.complete(((JsonString) message.members().get("method")).value()));
              } catch (IOException failure) {
                throw new IllegalStateException(failure);
              }
            },
            Front.OWN_THREAD);
    try {
      Frames.writeMessage(
          input.output(),
          Front.request("1", "ae/job/start", "{}").getBytes(StandardCharsets.UTF_8));
      assertEquals("ae/job/start", Front.within(handled::get));
    } finally {
      input.close();
      assertEquals(Integer.valueOf(SUCCESS_STATUS), Front.within(status::get));
    }
  }
}

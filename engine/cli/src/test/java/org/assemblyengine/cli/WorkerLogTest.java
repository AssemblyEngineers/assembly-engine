package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Authoring output changes destination during a solver call and has a hard payload bound.
class WorkerLogTest {
  @TempDir Path site;

  @Test
  void keepsOnlyTheBoundedPrefixAndOneCutLineThenRestoresStandardError() throws Exception {
    var error = new ByteArrayOutputStream();
    var log = new WorkerLog(error);
    log.write("before\n".getBytes(StandardCharsets.US_ASCII));
    log.begin(site);
    byte[] chunk = new byte[8192];
    Arrays.fill(chunk, (byte) 'x');
    for (int index = 0; index < 2048; index++) log.write(chunk);
    log.write("discarded\n".getBytes(StandardCharsets.US_ASCII));
    log.write('z');
    log.end();
    log.write("after\n".getBytes(StandardCharsets.US_ASCII));
    log.close();

    byte[] bytes = Files.readAllBytes(site.resolve("worker.log"));
    byte[] cut = "output cut at 16777216 bytes\n".getBytes(StandardCharsets.US_ASCII);
    assertEquals(16777216 + cut.length, bytes.length);
    byte[] prefix = new byte[16777216];
    Arrays.fill(prefix, (byte) 'x');
    assertArrayEquals(prefix, Arrays.copyOf(bytes, prefix.length));
    assertArrayEquals(cut, Arrays.copyOfRange(bytes, prefix.length, bytes.length));
    assertEquals("before\nafter\n", error.toString(StandardCharsets.US_ASCII));
  }

  @Test
  void sendsWhatAThreadApartFromTheJobsAndItsThreadsWriteToStandardError() throws Exception {
    var error = new ByteArrayOutputStream();
    var log = new WorkerLog(error);
    log.begin(site);
    var apart =
        Thread.ofPlatform()
            .start(() -> {
              log.keepApart();
              print(log, "apart\n");
              join(Thread.ofPlatform().start(() -> print(log, "its platform thread\n")));
              join(Thread.ofVirtual().start(() -> print(log, "its virtual thread\n")));
            });
    join(apart);
    join(
        Thread.ofPlatform()
            .start(() -> join(Thread.ofPlatform().start(() -> print(log, "solver\n")))));
    print(log, "job\n");
    log.close();

    assertEquals(
        "apart\nits platform thread\nits virtual thread\n",
        error.toString(StandardCharsets.US_ASCII));
    assertEquals("solver\njob\n", Files.readString(site.resolve("worker.log")));
  }

  private static void print(WorkerLog log, String line) {
    try {
      log.write(line.getBytes(StandardCharsets.US_ASCII));
      log.flush();
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static void join(Thread thread) {
    try {
      thread.join();
    } catch (InterruptedException failure) {
      throw new IllegalStateException(failure);
    }
  }

  @Test
  void outputFromAnEarlierRequestCannotEnterANewLog() throws Exception {
    var error = new ByteArrayOutputStream();
    var log = new WorkerLog(error);
    var release = new CountDownLatch(1);
    log.isolate();
    log.begin(site);
    var old =
        Thread.ofPlatform()
            .start(() -> {
              try {
                release.await();
              } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
              }
              print(log, "late\n");
              try {
                log.close();
              } catch (IOException failure) {
                throw new UncheckedIOException(failure);
              }
            });
    log.end();
    log.isolate();
    log.begin(site);
    try {
      release.countDown();
      join(old);
      join(Thread.ofPlatform().start(() -> print(log, "current\n")));
    } finally {
      release.countDown();
      log.close();
    }
    assertEquals("late\n", error.toString(StandardCharsets.US_ASCII));
    assertEquals("current\n", Files.readString(site.resolve("worker.log")));
  }

  @Test
  void startsEachJobWithAFreshIndependentLog() throws Exception {
    var error = new ByteArrayOutputStream();
    var log = new WorkerLog(error);
    log.begin(site);
    log.write("first".getBytes(StandardCharsets.US_ASCII));
    log.close();
    log.begin(site);
    log.write("second".getBytes(StandardCharsets.US_ASCII));
    log.flush();
    log.close();

    assertEquals("second", Files.readString(site.resolve("worker.log")));
    assertEquals("", error.toString(StandardCharsets.US_ASCII));
  }
}

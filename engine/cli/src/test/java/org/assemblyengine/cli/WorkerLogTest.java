package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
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

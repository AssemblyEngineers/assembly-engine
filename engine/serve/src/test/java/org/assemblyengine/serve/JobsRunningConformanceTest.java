package org.assemblyengine.serve;

import static org.assemblyengine.serve.Front.request;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Checks the front's job-running refusal against the tool fixture.
class JobsRunningConformanceTest {
  private static final int KEEP_TRAILING_EMPTY_FIELDS = -1;
  private static final int REQUEST_BUFFER_BYTES = 1000;

  @Test
  void runningJobPrecedesMissingCapture() throws Exception {
    String[] fixture =
        Files.readString(
                Path.of(
                    System.getProperty("assembly.fixtureRoot"),
                    "jobs",
                    "tool-running-first",
                    "case.txt"))
            .trim()
            .split("\\|", KEEP_TRAILING_EMPTY_FIELDS);
    assertEquals(List.of("tool", "begin", "running", "missing", "job_running"), List.of(fixture));
    var front = Front.initialized(REQUEST_BUFFER_BYTES);
    String start = request("1", "ae/job/start", "{}");

    front.send(start);
    front.send(request("2", "ae/tool/begin", "{}"));

    assertEquals(
        List.of(
            "{\"error\":{\"code\":-32803,\"data\":{\"start\":1},\"message\":\"Job running\"},\"id\":2,\"jsonrpc\":\"2.0\"}"),
        front.waiting());
    var worker = front.worker();
    front.take(worker);
    assertEquals(start, front.take(worker));
  }
}

package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/// Observe the actual requests and compare their results with complete transfers on the same site.
class StaleCaptureConformanceTest {
  @TempDir Path temp;

  @Test
  void unchangedCaptureIsSentOnlyForListing() throws Exception {
    compare(12, false, List.of(true, false, false, false));
  }

  @Test
  void editingTheDesignReplacesTheCapture() throws Exception {
    compare(9, false, List.of(true, false, true, false));
  }

  @Test
  void replacementWorkerReceivesTheCompleteCaptureBeforeTheSecondJob() throws Exception {
    compare(12, true, List.of(true, false, true, false));
  }

  /// Keep paths and inputs identical so every URI, staged file and accepted byte can be compared.
  private void compare(int mode, boolean replace, List<Boolean> transfers) throws Exception {
    var site = temp.resolve("site");
    var full = run(site, mode, false, true);
    CaseFiles.delete(site);
    var reused = run(site, mode, replace, false);
    assertEquals(full.events(), reused.events());
    CaseFiles.assertSameFiles(full.files(), reused.files());
    assertEquals(transfers, reused.transfers());
    assertEquals(replace ? 2 : 1, reused.workers());
  }

  /// The three jobs stage an answer and store, try to mutate them, then check both again.
  private record Run(
      CaseFiles.Run events, Map<String, byte[]> files, List<Boolean> transfers, int workers) {}

  /// Execute a run, independently check and accept the offers, then check the settled site.
  private static Run run(Path path, int mode, boolean replace, boolean full) throws Exception {
    var site = WorkerReuseConformanceTest.install(path, "batch");
    Files.writeString(
        site.resolve("bay/items.ae"),
        """
        item a { mode = %d }
        item b { mode = 10 source = a }
        item c { mode = 11 source = a }
        """
            .formatted(mode));
    var starts = new ArrayList<Observed>();
    var command =
        new SolveCommand((root, inputs) -> {
          var child = new ChildLauncher(root, inputs).startStandalone();
          var observed = new Observed(child, replace && starts.isEmpty(), full);
          starts.add(observed);
          return observed;
        });
    command.stale = true;
    command.assembly = "bay";
    var inputs = StaleRun.inputs(site);
    command.snapshot = inputs.snapshot().orElseThrow();
    command.registry = inputs.registry().orElseThrow();
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var sink =
        new EventSink(
            Rendering.JSON,
            InputStream.nullInputStream(),
            new PrintStream(out),
            new PrintStream(err));
    var exit = command.run(site, sink);
    var events =
        new CaseFiles.Run(
            exit.status(),
            out.toString(StandardCharsets.UTF_8),
            err.toString(StandardCharsets.UTF_8));
    assertEquals(ExitCode.FINISHED, exit, events.printed());
    var terminal = new ObjectMapper().readTree(events.out().lines().toList().getLast());
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (var result : terminal.path("review")) {
      offers.add(new StaleAcceptance.Offer(List.of("a", "b", "c").get(offers.size()), result));
    }
    assertEquals(3, offers.size());
    StaleAcceptance.WorldReview.read(site, offers).commit();
    var current = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(ExitCode.FINISHED, current.exit(), current.out());
    assertFalse(current.out().contains("\"event\":\"job\""));
    // Compare the entire plan, including the manifest, on the same engine build and site path.
    assertEquals("clear", SolveStaleConformanceTest.planned(site).getFirst());
    var transfers = starts.stream().flatMap(child -> child.transfers.stream()).toList();
    return new Run(events, CaseFiles.read(site), transfers, starts.size());
  }

  /// Substitute full captures only on the comparison run, without changing the command or worker.
  private static final class Observed extends StaleRun.EndingProcess {
    private final List<Boolean> transfers = new ArrayList<>();
    private final boolean replace;
    private final boolean full;
    private JsonObject checkpoint = new JsonObject(Map.of());
    private int serial;

    Observed(Process child, boolean replace, boolean full) {
      super(child, -1);
      this.replace = replace;
      this.full = full;
    }

    @Override
    public boolean isAlive() {
      if (replace && transfers.size() == 2) {
        destroyForcibly();
        onExit().join();
      }
      return super.isAlive();
    }

    @Override
    public OutputStream getOutputStream() {
      return new FilterOutputStream(super.getOutputStream()) {
        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
          var parsed =
              CanonicalJson.read(java.util.Arrays.copyOfRange(bytes, offset, offset + length));
          var message = (JsonObject) ((ReadResult.Accepted) parsed).value();
          if (!message.members().containsKey("capture")) {
            out.write(bytes, offset, length);
            return;
          }
          var request = new LinkedHashMap<>(message.members());
          transfers.add(request.containsKey("checkpoint"));
          if (request.get("checkpoint") instanceof JsonObject supplied) checkpoint = supplied;
          assertEquals(
              reference(transfers.stream().filter(Boolean::booleanValue).count(), checkpoint),
              request.get("capture"));
          if (full) {
            request.put("checkpoint", checkpoint);
            request.put("capture", reference(++serial, checkpoint));
          }
          out.write(CanonicalJson.write(new JsonObject(request)));
        }
      };
    }
  }

  /// Independently compute the digest of the complete payload supplied to the child.
  private static JsonObject reference(long serial, JsonObject checkpoint) {
    return new JsonObject(
        Map.of(
            "serial", new JsonInteger(serial),
            "digest", new JsonString(Fingerprint.of(checkpoint).text())));
  }

  @Test
  void refusesWrongMissingAndExpiredReferencesBeforeReady() throws Exception {
    var site = WorkerReuseConformanceTest.install(temp.resolve("site"), "batch");
    var checkpoint = WorkerListFixtures.checkpoint(site, StaleRun.inputs(site));
    var wrong =
        WorkerListFixtures.checkpoint(
            WorkerReuseConformanceTest.install(temp.resolve("other"), "two"),
            StaleRun.inputs(site));
    var first = reference(1, checkpoint);
    var listing =
        new JsonObject(Map.of("list", JsonNull.NULL, "capture", first, "checkpoint", checkpoint));
    var job = new LinkedHashMap<String, JsonValue>();
    job.put("stale", JsonBoolean.TRUE);
    job.put("component", new JsonString("fixture.reuse"));
    job.put("solver", new JsonString("check"));
    job.put("element", new JsonString("bay.a"));
    job.put("capture", first);
    var request = new JsonObject(job);
    var captures = new StaleCapture();
    assertTrue(captures.read(site, request).isEmpty());
    assertTrue(captures.read(site, listing).isPresent());
    assertTrue(captures.read(site.resolveSibling("other"), request).isEmpty());
    assertTrue(captures.read(site, request).isEmpty());
    var next =
        new JsonObject(
            Map.of(
                "list",
                JsonNull.NULL,
                "capture",
                reference(2, checkpoint),
                "checkpoint",
                checkpoint));
    assertTrue(captures.read(site, next).isPresent());
    assertTrue(captures.read(site, request).isEmpty());
    job.put("capture", reference(3, checkpoint));
    job.put("checkpoint", wrong);
    assertTrue(captures.read(site, new JsonObject(job)).isEmpty());
    job.put("capture", reference(3, wrong));
    job.remove("checkpoint");
    assertTrue(captures.read(site, new JsonObject(job)).isEmpty());
    assertFalse(Files.exists(site.resolve(".ae-world/jobs")));
  }
}

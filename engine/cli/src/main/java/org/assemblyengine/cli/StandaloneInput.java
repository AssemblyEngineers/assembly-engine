package org.assemblyengine.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import org.assemblyengine.authoring.SolveJob;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.jspecify.annotations.Nullable;

/// One reader owns standard input for the life of the child. An ordinary frame belongs to the next
/// step of the protocol. Only a cancellation, or losing the owner, ends the current solve.
final class StandaloneInput {
  private final BlockingQueue<Frame> frames = new LinkedBlockingQueue<>();
  private volatile @Nullable SolveJob current;
  private volatile boolean ended;

  /// A request, an orderly end, or a failed read.
  private sealed interface Frame {
    /// A command or an acknowledgement.
    record Request(JsonObject message) implements Frame {}

    /// Cancellation or end of input.
    record End() implements Frame {}

    /// The reader could not take a complete frame.
    record Failed(IOException failure) implements Frame {}
  }

  StandaloneInput(InputStream input) {
    Thread.ofPlatform().daemon().start(() -> receive(input));
  }

  /// Reads the next request or the job id that acknowledges a ready worker.
  Optional<JsonObject> next() throws IOException {
    try {
      return switch (frames.take()) {
        case Frame.Request(var message) -> Optional.of(message);
        case Frame.End _ -> Optional.empty();
        case Frame.Failed(var failure) -> throw failure;
      };
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException("standalone worker interrupted", interrupted);
    }
  }

  /// A cancel can arrive between the acknowledgement and the first callback.
  void begin(SolveJob job) {
    current = job;
    if (ended) job.cancel();
  }

  void end() {
    current = null;
  }

  /// Keep reading while a solver runs so a cancellation can reach its callback.
  private void receive(InputStream input) {
    var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
    try {
      String line;
      while ((line = reader.readLine()) != null) {
        var parsed = CanonicalJson.read(line.getBytes(StandardCharsets.UTF_8));
        if (!(parsed instanceof ReadResult.Accepted accepted)
            || !(accepted.value() instanceof JsonObject object)
            || object.members().containsKey("cancel")) break;
        frames.add(new Frame.Request(object));
      }
      frames.add(new Frame.End());
    } catch (IOException failure) {
      frames.add(new Frame.Failed(failure));
    } finally {
      ended = true;
      var job = current;
      if (job != null) job.cancel();
    }
  }
}

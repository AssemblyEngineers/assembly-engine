package org.assemblyengine.serve;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// Gives CLI worker tests the front's framing and control codec.
public final class WorkerTestWire {
  private WorkerTestWire() {}

  /// In-memory endpoints without the writer-thread lifetime restriction of a JDK pipe.
  public record Pipe(InputStream input, OutputStream output) {}

  /// Opens a pipe whose writer may be called by either the worker reader or authoring thread.
  public static Pipe pipe() {
    var pipe = new TestPipe();
    return new Pipe(pipe.input(), pipe.output());
  }

  /// The client request and job identity the worker sent to the front.
  public record Registration(JsonValue request, String job) {}

  /// Observes the worker asking for input before a test lets an authoring failure occur.
  public static void readTake(InputStream input) throws IOException {
    var frame = Frames.read(input, Long.MAX_VALUE);
    if (frame.isEmpty()
        || !(frame.orElseThrow() instanceof Frames.Control control)
        || !(Controls.report(control.value()) instanceof Controls.Take)) {
      throw new IOException("expected a take from the worker, received " + frame);
    }
  }

  /// Waits for a complete registration transfer, skipping other reports and client messages.
  public static Registration readRegistration(InputStream input) throws IOException {
    while (true) {
      var frame =
          Frames.read(input, Long.MAX_VALUE)
              .orElseThrow(() -> new EOFException("worker output ended before job registration"));
      if (frame instanceof Frames.Control control
          && Controls.report(control.value()) instanceof Controls.JobRegister registered) {
        return new Registration(registered.request(), registered.job());
      }
    }
  }

  /// Counts complete registration reports through a reply already observed by the client.
  public static List<String> registrationsBeforeReply(byte[] transcript, long id)
      throws IOException {
    var input = new ByteArrayInputStream(transcript);
    var registrations = new ArrayList<String>();
    while (true) {
      var frame =
          Frames.read(input, Long.MAX_VALUE)
              .orElseThrow(() -> new EOFException("worker transcript ended before reply " + id));
      if (frame instanceof Frames.Control control
          && Controls.report(control.value()) instanceof Controls.JobRegister registered) {
        registrations.add(registered.job());
      } else if (frame instanceof Frames.Message message
          && CanonicalJson.readValue(message.body())
              instanceof ReadResult.Accepted(JsonObject reply)
          && new JsonInteger(id).equals(reply.members().get("id"))) {
        return List.copyOf(registrations);
      }
    }
  }

  /// Acknowledges the registration before the worker can allocate the job's directory.
  public static void acknowledge(OutputStream output, String job) throws IOException {
    Frames.writeControl(output, Controls.jobAck(job));
  }

  /// Waits for a complete discard request before allowing its directory to be removed.
  public static String readDiscard(InputStream input) throws IOException {
    while (true) {
      var frame =
          Frames.read(input, Long.MAX_VALUE)
              .orElseThrow(() -> new EOFException("worker output ended before discard"));
      if (frame instanceof Frames.Control control
          && Controls.report(control.value()) instanceof Controls.JobDiscard discard) {
        return discard.job();
      }
    }
  }

  /// Plays the front's acknowledgment for an isolated worker test.
  public static void acknowledgeDiscard(OutputStream output, String job) throws IOException {
    Frames.writeControl(output, Controls.jobDiscardAck(job));
  }

  /// Records the transcript and grants discard only after the worker has reported it in full.
  public static ByteArrayOutputStream acknowledgeDiscards(OutputStream front) {
    return new ByteArrayOutputStream() {
      private int observed;

      @Override
      public synchronized void flush() throws IOException {
        var pending = new ByteArrayInputStream(buf, observed, count - observed);
        Frames.Frame frame;
        try {
          frame = Frames.read(pending, Long.MAX_VALUE).orElse(null);
        } catch (EOFException incomplete) {
          // A control transfer is flushed in pieces.
          return;
        }
        observed = count;
        if (frame instanceof Frames.Control control
            && Controls.report(control.value()) instanceof Controls.JobDiscard discard) {
          acknowledgeDiscard(front, discard.job());
        }
      }
    };
  }

  /// Transfers the front's checkpoint and session state to a worker process.
  public static void retained(OutputStream output, Delivery.Retained retained) throws IOException {
    Frames.writeControl(output, Controls.retained(retained));
  }

  /// The retained state delivered for this particular result request, including open documents.
  public static Delivery.Retained retainedAt(byte[] transcript, int id) throws IOException {
    var input = new ByteArrayInputStream(transcript);
    Delivery.Retained retained = null;
    while (true) {
      var frame = Frames.read(input, Long.MAX_VALUE).orElseThrow();
      if (frame instanceof Frames.Control control
          && Controls.jobAckValue(control.value()).isEmpty()
          && Controls.delivery(control.value()) instanceof Delivery.Retained current) {
        retained = current;
      } else if (frame instanceof Frames.Message message
          && CanonicalJson.readValue(message.body())
              instanceof ReadResult.Accepted(JsonObject request)
          && new JsonInteger(id).equals(request.members().get("id"))) {
        return java.util.Objects.requireNonNull(retained);
      }
    }
  }

  /// Forwards a client request or notification byte for byte.
  public static void message(OutputStream output, String json) throws IOException {
    Frames.writeMessage(output, json.getBytes(StandardCharsets.UTF_8));
  }
}

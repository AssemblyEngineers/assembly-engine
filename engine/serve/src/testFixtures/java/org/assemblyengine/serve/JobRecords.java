package org.assemblyengine.serve;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// Reads completed values with the front's production frame and control readers.
public final class JobRecords {
  private JobRecords() {}

  /// Reconstructs ended records with the production frame and control readers.
  public static JsonObject read(byte[] bytes) throws IOException {
    var input = new ByteArrayInputStream(bytes);
    var jobs = new LinkedHashMap<String, JsonValue>();
    while (true) {
      var frame = Frames.read(input, Long.MAX_VALUE);
      if (frame.isEmpty()) return new JsonObject(jobs);
      if (frame.orElseThrow() instanceof Frames.Control control
          && Controls.report(control.value()) instanceof Controls.JobEnded ended) {
        jobs.put(ended.job(), ended.record());
      }
    }
  }

  /// Reads the job identities registered by the worker's control frames.
  public static List<String> registered(byte[] bytes) throws IOException {
    var input = new ByteArrayInputStream(bytes);
    var jobs = new ArrayList<String>();
    while (true) {
      var frame = Frames.read(input, Long.MAX_VALUE);
      if (frame.isEmpty()) return List.copyOf(jobs);
      if (frame.orElseThrow() instanceof Frames.Control control
          && Controls.report(control.value()) instanceof Controls.JobRegister registered) {
        jobs.add(registered.job());
      }
    }
  }

  /// Reads one client result from the worker's actual message frames.
  public static JsonObject response(byte[] bytes, long id) throws IOException {
    return (JsonObject) Objects.requireNonNull(message(bytes, id).members().get("result"));
  }

  /// Reads one complete client message from the worker's actual frames.
  public static JsonObject message(byte[] bytes, long id) throws IOException {
    var input = new ByteArrayInputStream(bytes);
    while (true) {
      var frame = Frames.read(input, Long.MAX_VALUE);
      if (frame.isEmpty()) throw new AssertionError("missing response " + id);
      if (frame.orElseThrow() instanceof Frames.Message message) {
        var accepted = (ReadResult.Accepted) CanonicalJson.readValue(message.body());
        var object = (JsonObject) accepted.value();
        if (new JsonInteger(id).equals(object.members().get("id"))) return object;
      }
    }
  }
}

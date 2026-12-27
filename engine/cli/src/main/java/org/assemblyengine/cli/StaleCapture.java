package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.jspecify.annotations.Nullable;

/// The standalone worker keeps at most one checked input for the active stale command.
final class StaleCapture {
  /// The one checked input that a job on this pipe can name.
  private record Held(Path site, JsonObject reference, WorkerSolve.Prepared prepared) {}

  private @Nullable Held current;
  private long lastSerial;

  void clear() {
    current = null;
  }

  /// Consume the previous state before checking the request. A failed request cannot leave it
  /// available, and a full capture always replaces it even when its bytes are identical.
  Optional<WorkerSolve.Capture> read(Path site, JsonObject request) throws IOException {
    var previous = current;
    clear();
    var fields = request.members();
    if (!fields.containsKey("list") && !fields.containsKey("stale")) {
      if (fields.containsKey("capture") || !(fields.get("checkpoint") instanceof JsonObject full))
        return Optional.empty();
      return WorkerSolve.validate(full);
    }
    var resolved = resolve(site, request, previous);
    if (resolved.isEmpty()) return Optional.empty();
    var checked = resolved.orElseThrow();
    var fresh = checked.prepared().fresh();
    if (fresh.isPresent()) current = checked;
    return fresh;
  }

  /// A listing must supply a full capture. Only a job can name a previously checked one.
  private Optional<Held> resolve(Path site, JsonObject request, @Nullable Held previous)
      throws IOException {
    var fields = request.members();
    boolean listing = JsonNull.NULL.equals(fields.get("list"));
    boolean job = JsonBoolean.TRUE.equals(fields.get("stale"));
    if (listing == job
        || fields.containsKey("list") == fields.containsKey("stale")
        || !(fields.get("capture") instanceof JsonObject reference)) return Optional.empty();
    if (previous != null && !site.equals(previous.site())) return Optional.empty();

    if (fields.containsKey("checkpoint")) {
      if (!(fields.get("checkpoint") instanceof JsonObject full)) return Optional.empty();
      return check(site, reference, full);
    }
    if (listing || previous == null || !reference.equals(previous.reference()))
      return Optional.empty();
    return Optional.of(previous);
  }

  /// A serial belongs to one transfer on this pipe. It prevents a reference from an earlier command
  /// or an earlier edit from matching even when both checkpoints have the same digest.
  private Optional<Held> check(Path site, JsonObject reference, JsonObject full)
      throws IOException {
    var fields = reference.members();
    if (fields.size() != 2
        || !(fields.get("serial") instanceof JsonInteger(long serial))
        || serial <= lastSerial
        || !(fields.get("digest") instanceof JsonString digest)
        || !Fingerprint.of(full).text().equals(digest.value())) return Optional.empty();
    lastSerial = serial;
    return WorkerSolve.prepare(full).map(prepared -> new Held(site, reference, prepared));
  }
}

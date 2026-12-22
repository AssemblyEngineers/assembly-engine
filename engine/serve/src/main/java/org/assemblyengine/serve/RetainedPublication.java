package org.assemblyengine.serve;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.workspace.CheckpointCodec;
import org.jspecify.annotations.Nullable;

/// The compile state that outlives either child. Router applies reports and takes projections under
/// its monitor. The compile number is a high-water mark, while the last bound checkpoint can be
/// older. The checkpoint bytes, identity and registration are installed together before a
/// preparation is acknowledged, so either child can be replaced even if the acknowledgment is lost.
final class RetainedPublication {
  /// A preparation must reserve a number before the child publishes it.
  enum CheckpointKind {
    BOUND,
    PREPARED
  }

  /// Registration facts captured with the binding, for a worker that may have to load them later.
  private record Registration(
      Map<String, String> fingerprints, List<String> uses, List<Delivery.Kind> kinds) {}

  /// The bytes and projections of one binding, independent of later unbound compiles.
  private record Checkpoint(
      int compile, String snapshot, JsonObject value, Optional<Registration> registration) {
    /// Checks the decoded identity and number before deriving the worker's registration.
    static Checkpoint read(int compile, String snapshot, JsonObject value, CheckpointKind kind) {
      var decoded = CheckpointCodec.read(value);
      var generation = decoded.compile();
      if (!decoded.id().equals(snapshot)
          || generation.filter(number -> number != compile).isPresent()
          || (kind == CheckpointKind.PREPARED && generation.isEmpty())) {
        throw new IllegalArgumentException("bound checkpoint does not match its report");
      }
      var registration =
          decoded
              .registeredLoad()
              .map(load -> {
                var metadata =
                    decoded
                        .metadata()
                        .orElseThrow(() ->
                            new IllegalArgumentException("registered load has no kind metadata"));
                return new Registration(
                    load.fingerprints(),
                    load.uses(),
                    metadata.kinds().stream().map(Delivery.Kind::of).toList());
              });
      return new Checkpoint(compile, snapshot, value, registration);
    }
  }

  private final SortedMap<String, Controls.Buffer> buffers = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedSet<String> awaiting = new TreeSet<>(CodePointOrder.INSTANCE);
  private final SortedSet<String> published = new TreeSet<>(CodePointOrder.INSTANCE);
  private final SortedSet<String> syntax = new TreeSet<>(CodePointOrder.INSTANCE);
  private int compile;
  private @Nullable Checkpoint checkpoint;
  private @Nullable JsonObject context;
  private @Nullable String blocked;
  private boolean waiting;
  // Every change visible in a worker projection advances this stamp.
  private long revision;

  /// The highest compile number handed to the client or bound, which a later one must not pass
  /// under.
  int compile() {
    return compile;
  }

  /// A preparation or an encoding failure must name a compile whose number is still available.
  boolean canPrepare(int number) {
    return number > compile;
  }

  /// A prepared compile can report the number it already reserved before outputting its status.
  boolean compiled(int number) {
    if (number <= 0 || number < compile) return false;
    compile = number;
    return true;
  }

  /// Legacy bound reports can lag the high-water mark but cannot replace a newer binding.
  void retain(int number, String snapshot, JsonObject value, CheckpointKind kind) {
    Checkpoint previous = checkpoint;
    if (number <= 0
        || (kind == CheckpointKind.PREPARED && !canPrepare(number))
        || (previous != null && number < previous.compile())
        || (previous != null
            && number == previous.compile()
            && !snapshot.equals(previous.snapshot()))) {
      throw new IllegalArgumentException("bound checkpoint does not match its report");
    }
    checkpoint = Checkpoint.read(number, snapshot, value, kind);
    compile = Math.max(compile, number);
    revision++;
  }

  /// Only an accepted full buffer or close can settle the wait for that path across a restart.
  void accepted(Controls.Buffer buffer) {
    buffers.put(buffer.path(), buffer);
    acceptText(buffer.path());
  }

  void closed(String path) {
    buffers.remove(path);
    acceptText(path);
  }

  private void acceptText(String path) {
    if (awaiting.remove(path) && awaiting.isEmpty()) waiting = false;
    revision++;
  }

  void selected(JsonObject value) {
    context = value;
  }

  /// A replacement compiler clears published paths and a worker checks current syntax findings.
  void diagnostics(Controls.Published report) {
    if (report.diagnostics()) published.add(report.path());
    else published.remove(report.path());
    if (report.syntax()) syntax.add(report.path());
    else syntax.remove(report.path());
    revision++;
  }

  /// Starts a fresh text obligation for the buffers open at the time of the report.
  void resynchronization(Controls.Waiting state) {
    waiting = state == Controls.Waiting.YES;
    awaiting.clear();
    if (waiting) awaiting.addAll(buffers.keySet());
  }

  boolean waitingForText() {
    return waiting;
  }

  void block(@Nullable String identity) {
    blocked = identity;
    revision++;
  }

  void unblock() {
    block(null);
  }

  boolean blocked() {
    return blocked != null;
  }

  long revision() {
    return revision;
  }

  /// Changes to site uses or text can be delivered without replacing a registration.
  boolean registrationChanged(@Nullable Map<String, String> assigned) {
    return assigned != null
        && checkpoint != null
        && checkpoint
            .registration()
            .filter(reg -> !assigned.equals(reg.fingerprints()))
            .isPresent();
  }

  /// Captures the worker's binding and current editor inputs for one delivery.
  Delivery.Retained forWorker(JsonValue initialization, long toolSessions, long jobSession) {
    Checkpoint bound = checkpoint;
    if (bound == null) {
      return new Delivery.Retained(Optional.empty(), blocked(), Optional.empty());
    }
    Optional<Delivery.Load> load =
        bound
            .registration()
            .map(reg ->
                new Delivery.Load(
                    reg.fingerprints(),
                    reg.uses(),
                    reg.kinds(),
                    Optional.of(bound.value()),
                    toolSessions,
                    new Delivery.Current(
                        initialization,
                        buffers.values().stream().map(Controls.Buffer::value).toList(),
                        List.copyOf(syntax)),
                    jobSession));
    return new Delivery.Retained(Optional.of(bound.snapshot()), blocked(), load);
  }

  /// The versions of the open documents a compile reads, which leaves kits out as the versions of a
  /// compile do. A kit's text is still retained for [#seed].
  JsonObject bufferVersions() {
    var versions = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    buffers.forEach((path, buffer) -> {
      if (!Engine.isKit(path)) versions.put(path, new JsonInteger(buffer.version()));
    });
    return new JsonObject(versions);
  }

  /// Captures a replacement compiler's state before queued inputs are replayed.
  JsonObject seed() {
    return new JsonObject(
        Map.of(
            "awaiting",
            paths(awaiting),
            "blocked",
            blocked == null ? JsonNull.NULL : new JsonString(blocked),
            "buffers",
            new JsonArray(
                buffers.values().stream().<JsonValue>map(Controls.Buffer::value).toList()),
            "compile",
            new JsonInteger(compile),
            "context",
            context == null ? JsonNull.NULL : context,
            "published",
            paths(published),
            "retained",
            checkpoint == null ? JsonNull.NULL : checkpoint.value()));
  }

  private static JsonArray paths(Set<String> values) {
    return new JsonArray(values.stream().<JsonValue>map(JsonString::new).toList());
  }
}

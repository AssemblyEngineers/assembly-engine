package org.assemblyengine.serve;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// The control frames of the pipe between the front and a child: each is an object whose `kind`
/// names what it says, with the members that kind has.
///
/// What a compile process reports of its buffers, its context and its retained snapshot the front
/// holds as the process wrote it and hands back in the seed of the next process; of a buffer it
/// reads only the path and the version.
final class Controls {
  private Controls() {}

  /// What a control frame says.
  enum Kind {
    /// From a child: it is ready for its next input.
    TAKE,
    /// From a compile process: a compile started, with its run number, buffer versions and the
    /// identity of its inputs or null when they could not be read.
    STARTED,
    /// From a compile process: the compile of a run number ended.
    ENDED,
    /// From a compile process: the compile with this number was handed to the client.
    COMPILED,
    /// From a compile process: a compile publishes the diagnostics of a path, some or none.
    PUBLISHED,
    /// From a compile process: a compile bound, with its number, its snapshot identity and the
    /// snapshot it retains.
    BOUND,
    /// From a compile process: a checkpoint to commit before publication.
    PREPARE_BOUND,
    /// From a compile process: checkpoint encoding could not be represented.
    RESOURCE_FAILED,
    /// From a child: an input scalar cannot be represented.
    INPUT_RESOURCE_FAILED,
    /// From a worker: a session opened or ended.
    TOOL_SESSION,
    /// From a worker: a tool callback or proposal failed.
    TOOL_FAILED,
    /// From a worker: a taken tool request is beginning its call.
    TOOL_CALLING,
    /// From a worker: register a job before its directory is created.
    JOB_REGISTER,
    /// From a worker: a registered job ended.
    JOB_ENDED,
    /// From a worker: invalidate a result before deleting its directory.
    JOB_DISCARD,
    /// From a worker: a discarded job's directory was removed.
    JOB_DISCARDED,
    /// From the front: a job was recorded in the session ledger.
    JOB_ACK,
    /// From the front: a result was invalidated and its directory may be removed.
    JOB_DISCARD_ACK,
    /// From the front: a checkpoint was committed.
    BOUND_ACK,
    /// From a compile process: an open or a change of a document was accepted, with its buffer.
    BUFFER,
    /// From a compile process: a document was closed.
    CLOSED,
    /// From a compile process: a context was accepted.
    CONTEXT,
    /// From a compile process: the inputs are no longer of the blocked identity.
    UNBLOCKED,
    /// From a compile process: the open documents wait for their text, or no longer do.
    RESYNCHRONIZATION,
    /// From a compile process: the state after taking a resynchronization instruction.
    RESYNCHRONIZATION_TAKEN,
    /// To a compile process: the session begins, with what an ended process left when it takes the
    /// place of one.
    BEGIN,
    /// To a compile process: the client sent a body that is not JSON.
    UNREADABLE,
    /// To a compile process: replay has finished.
    ACTIVATE,
    /// To a worker: the snapshot the compile process retains, and whether a compile is blocked.
    RETAINED,
    /// To a worker: completed job values retained by the front.
    COMPLETED_JOBS;

    String word() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /// What a child reports to the front.
  sealed interface Report
      permits Take,
          Started,
          Ended,
          Compiled,
          Published,
          Bound,
          PrepareBound,
          ResourceFailed,
          InputResourceFailed,
          ToolSession,
          ToolFailed,
          ToolCalling,
          JobRegister,
          JobEnded,
          JobDiscard,
          JobDiscarded,
          Buffer,
          Closed,
          Context,
          Unblocked,
          Resynchronization,
          ResynchronizationTaken {}

  /// The child is ready for its next input.
  record Take() implements Report {}

  /// An input scalar cannot be represented.
  record InputResourceFailed() implements Report {}

  /// The session currently open, or none after it ends.
  record ToolSession(Optional<String> session) implements Report {}

  /// A tool callback or proposal failed and the worker must end.
  record ToolFailed() implements Report {}

  /// A taken tool request is beginning its call.
  record ToolCalling(JsonValue request) implements Report {}

  /// A job that needs to be recorded before it starts.
  record JobRegister(JsonValue request, String job) implements Report {}

  /// A job that no longer runs.
  record JobEnded(String job, JsonObject record) implements Report {}

  /// A completed job whose result must be invalidated before unlinking.
  record JobDiscard(String job) implements Report {}

  /// A discarded job whose directory was removed.
  record JobDiscarded(String job) implements Report {}

  /// The exact job and operation authorized by the front.
  record JobAck(Kind kind, String job) {}

  /// A compile of buffers at these versions started, of inputs of this identity when they could be
  /// read.
  record Started(int run, JsonObject versions, Optional<String> identity) implements Report {}

  /// The compile of this run ended.
  record Ended(int run) implements Report {}

  /// The compile with this number was handed to the client.
  record Compiled(int compile) implements Report {}

  /// A compile publishes the diagnostics of a path, which are some or none.
  record Published(String path, boolean diagnostics, boolean syntax) implements Report {}

  /// The compile with this number bound, retaining a snapshot of this identity, as `retained` holds
  /// it.
  record Bound(int compile, String snapshot, JsonObject retained) implements Report {}

  /// A checkpoint to commit before publishing its compile.
  record PrepareBound(int compile, String snapshot, JsonObject retained) implements Report {}

  /// The captured checkpoint whose encoding could not be represented.
  record ResourceFailed(int compile, String snapshot, JsonObject versions) implements Report {}

  /// The identity of a checkpoint committed by the front.
  record BoundAck(int compile, String snapshot) {}

  /// An open buffer was accepted at this version, as `value` holds it.
  record Buffer(String path, int version, JsonObject value) implements Report {}

  /// The document at this path was closed.
  record Closed(String path) implements Report {}

  /// A context was accepted, as `value` holds it.
  record Context(JsonObject value) implements Report {}

  /// The inputs are no longer of the blocked identity.
  record Unblocked() implements Report {}

  /// Whether the open documents wait for their text.
  record Resynchronization(boolean waiting) implements Report {}

  /// The state after a resynchronization instruction was taken.
  record ResynchronizationTaken(boolean waiting) implements Report {}

  /// A child is ready for its next input.
  static JsonObject take() {
    return of(Kind.TAKE, Map.of());
  }

  /// A compile of buffers at these versions started, of inputs that could not be read.
  static JsonObject started(int run, Map<String, Integer> versions) {
    return started(run, versions, JsonNull.NULL);
  }

  /// A compile of buffers at these versions started, of inputs of this identity.
  static JsonObject started(int run, Map<String, Integer> versions, String identity) {
    return started(run, versions, new JsonString(identity));
  }

  /// A start whose identity is a string, or null for inputs that could not be read.
  private static JsonObject started(int run, Map<String, Integer> versions, JsonValue identity) {
    var sorted = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    versions.forEach((path, version) -> sorted.put(path, new JsonInteger(version)));
    return of(
        Kind.STARTED,
        Map.of(
            "identity", identity, "run", new JsonInteger(run), "versions", new JsonObject(sorted)));
  }

  /// The compile of this run ended.
  static JsonObject ended(int run) {
    return of(Kind.ENDED, Map.of("run", new JsonInteger(run)));
  }

  /// The compile with this number was handed to the client.
  static JsonObject compiled(int compile) {
    return of(Kind.COMPILED, Map.of("compile", new JsonInteger(compile)));
  }

  /// A compile publishes some diagnostics of a path.
  static JsonObject published(String path) {
    return of(
        Kind.PUBLISHED,
        Map.of(
            "diagnostics",
            JsonBoolean.TRUE,
            "syntax",
            JsonBoolean.FALSE,
            "path",
            new JsonString(path)));
  }

  /// A compile publishes a syntax finding of a path.
  static JsonObject syntaxPublished(String path) {
    return of(
        Kind.PUBLISHED,
        Map.of(
            "diagnostics",
            JsonBoolean.TRUE,
            "syntax",
            JsonBoolean.TRUE,
            "path",
            new JsonString(path)));
  }

  /// A compile publishes no diagnostics of a path, which clears those published before.
  static JsonObject cleared(String path) {
    return of(
        Kind.PUBLISHED,
        Map.of(
            "diagnostics",
            JsonBoolean.FALSE,
            "syntax",
            JsonBoolean.FALSE,
            "path",
            new JsonString(path)));
  }

  /// The compile with this number bound, retaining this snapshot under this identity.
  static JsonObject bound(int compile, String snapshot, JsonObject retained) {
    return bound(Kind.BOUND, compile, snapshot, retained);
  }

  static JsonObject prepareBound(int compile, String snapshot, JsonObject retained) {
    return bound(Kind.PREPARE_BOUND, compile, snapshot, retained);
  }

  /// A checkpoint encoding failure with the versions it captured.
  static JsonObject resourceFailed(int compile, String snapshot, Map<String, Integer> versions) {
    var sorted = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    versions.forEach((path, version) -> sorted.put(path, new JsonInteger(version)));
    return of(
        Kind.RESOURCE_FAILED,
        Map.of(
            "compile", new JsonInteger(compile),
            "snapshot", new JsonString(snapshot),
            "versions", new JsonObject(sorted)));
  }

  /// A bound report of either kind.
  private static JsonObject bound(Kind kind, int compile, String snapshot, JsonObject retained) {
    var members =
        Map.<String, JsonValue>of(
            "compile",
            new JsonInteger(compile),
            "retained",
            retained,
            "snapshot",
            new JsonString(snapshot));
    return of(kind, members);
  }

  static JsonObject boundAck(int compile, String snapshot) {
    return of(
        Kind.BOUND_ACK,
        Map.of("compile", new JsonInteger(compile), "snapshot", new JsonString(snapshot)));
  }

  /// Reads an acknowledgment, or returns empty for another control.
  static Optional<BoundAck> boundAck(JsonObject control) throws IOException {
    if (kind(control) != Kind.BOUND_ACK) {
      return Optional.empty();
    }
    return Optional.of(new BoundAck(integer(control, "compile"), string(control, "snapshot")));
  }

  /// An open buffer was accepted, as the compile process writes one: with its `path` and `version`.
  static JsonObject buffer(JsonObject buffer) {
    return of(Kind.BUFFER, Map.of("buffer", buffer));
  }

  /// The document at this path was closed.
  static JsonObject closed(String path) {
    return of(Kind.CLOSED, Map.of("path", new JsonString(path)));
  }

  /// A context was accepted.
  static JsonObject context(JsonObject context) {
    return of(Kind.CONTEXT, Map.of("context", context));
  }

  /// The inputs are no longer of the blocked identity.
  static JsonObject unblocked() {
    return of(Kind.UNBLOCKED, Map.of());
  }

  /// Whether the open documents wait for their text.
  static JsonObject resynchronization(Waiting waiting) {
    JsonValue value = waiting == Waiting.YES ? JsonBoolean.TRUE : JsonBoolean.FALSE;
    return of(Kind.RESYNCHRONIZATION, Map.of("waiting", value));
  }

  /// The state after a resynchronization instruction was taken.
  static JsonObject resynchronizationTaken(Waiting waiting) {
    JsonValue value = waiting == Waiting.YES ? JsonBoolean.TRUE : JsonBoolean.FALSE;
    return of(Kind.RESYNCHRONIZATION_TAKEN, Map.of("waiting", value));
  }

  /// The session of a compile process begins.
  static JsonObject begin(Delivery.Begin begin) {
    return of(
        Kind.BEGIN,
        Map.of(
            "initialized", begin.initialized() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            "params", begin.params(),
            "seed", begin.seed()));
  }

  /// The client sent a body that is not JSON.
  static JsonObject unreadable() {
    return of(Kind.UNREADABLE, Map.of());
  }

  static JsonObject activate() {
    return of(Kind.ACTIVATE, Map.of());
  }

  /// The snapshot the compile process retains, and whether a compile is blocked, for a worker.
  static JsonObject retained(Delivery.Retained retained) {
    JsonValue value = retained.snapshot().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL);
    JsonValue blocked = retained.blocked() ? JsonBoolean.TRUE : JsonBoolean.FALSE;
    JsonValue load = retained.load().<JsonValue>map(Controls::load).orElse(JsonNull.NULL);
    return of(Kind.RETAINED, Map.of("blocked", blocked, "snapshot", value, "load", load));
  }

  static JsonObject completedJobs(JsonObject jobs) {
    return of(Kind.COMPLETED_JOBS, Map.of("jobs", jobs));
  }

  static JsonObject toolSession(JsonValue session) {
    return of(Kind.TOOL_SESSION, Map.of("session", session));
  }

  static JsonObject toolFailed() {
    return of(Kind.TOOL_FAILED, Map.of());
  }

  static JsonObject toolCalling(JsonValue request) {
    return of(Kind.TOOL_CALLING, Map.of("request", request));
  }

  static JsonObject jobRegister(JsonValue request, String job) {
    return of(Kind.JOB_REGISTER, Map.of("request", request, "job", new JsonString(job)));
  }

  static JsonObject jobEnded(String job, JsonObject record) {
    return of(Kind.JOB_ENDED, Map.of("job", new JsonString(job), "record", record));
  }

  static JsonObject jobDiscard(String job) {
    return of(Kind.JOB_DISCARD, Map.of("job", new JsonString(job)));
  }

  static JsonObject jobDiscarded(String job) {
    return of(Kind.JOB_DISCARDED, Map.of("job", new JsonString(job)));
  }

  static JsonObject jobAck(String job) {
    return of(Kind.JOB_ACK, Map.of("job", new JsonString(job)));
  }

  static JsonObject jobDiscardAck(String job) {
    return of(Kind.JOB_DISCARD_ACK, Map.of("job", new JsonString(job)));
  }

  /// Identifies job acknowledgments before the channel dispatches ordinary deliveries.
  static Optional<JobAck> jobAckValue(JsonObject control) throws IOException {
    Kind kind = kind(control);
    if (kind != Kind.JOB_ACK && kind != Kind.JOB_DISCARD_ACK) return Optional.empty();
    return Optional.of(new JobAck(kind, string(control, "job")));
  }

  /// Writes the captured registered load for a worker.
  private static JsonObject load(Delivery.Load load) {
    var fingerprints = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    load.fingerprints()
        .forEach((id, fingerprint) -> fingerprints.put(id, new JsonString(fingerprint)));
    return new JsonObject(
        Map.of(
            "fingerprints",
            new JsonObject(fingerprints),
            "uses",
            new JsonArray(load.uses().stream().<JsonValue>map(JsonString::new).toList()),
            "kinds",
            new JsonArray(load.kinds().stream().<JsonValue>map(Controls::kind).toList()),
            "checkpoint",
            load.checkpoint().<JsonValue>map(value -> value).orElse(JsonNull.NULL),
            "sessions",
            new JsonInteger(load.sessions()),
            "serve",
            new JsonInteger(load.serve()),
            "current",
            new JsonObject(
                Map.of(
                    "initialization",
                    load.current().initialization(),
                    "buffers",
                    new JsonArray(
                        load.current().buffers().stream().<JsonValue>map(value -> value).toList()),
                    "syntax",
                    new JsonArray(
                        load.current().syntax().stream()
                            .<JsonValue>map(JsonString::new)
                            .toList())))));
  }

  /// Reads a registered load delivered to a worker.
  private static Delivery.Load load(JsonValue value) throws IOException {
    if (!(value instanceof JsonObject object)
        || !(object.members().get("fingerprints") instanceof JsonObject fingerprints)
        || !(object.members().get("uses") instanceof JsonArray uses)) {
      throw new IOException("a retained load is invalid");
    }
    var entries = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (var entry : fingerprints.members().entrySet()) {
      if (!(entry.getValue() instanceof JsonString text))
        throw new IOException("invalid fingerprint");
      entries.put(entry.getKey(), text.value());
    }
    var names = new java.util.ArrayList<String>();
    for (JsonValue item : uses.elements()) {
      if (!(item instanceof JsonString text)) throw new IOException("invalid use");
      names.add(text.value());
    }
    JsonValue captured = object.members().get("checkpoint");
    if (captured != null && !(captured instanceof JsonNull) && !(captured instanceof JsonObject)) {
      throw new IOException("a retained checkpoint is invalid");
    }
    return new Delivery.Load(
        entries,
        names,
        kinds(object),
        captured instanceof JsonObject checkpoint ? Optional.of(checkpoint) : Optional.empty(),
        count(object, "sessions"),
        current(object),
        count(object, "serve"));
  }

  /// Writes the registered member types independently of the last bound design.
  private static JsonObject kind(Delivery.Kind kind) {
    var members = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    kind.members().forEach((name, type) -> members.put(name, new JsonString(type)));
    return new JsonObject(
        Map.of(
            "component",
            new JsonString(kind.component()),
            "name",
            new JsonString(kind.name()),
            "members",
            new JsonObject(members)));
  }

  /// Reads the kind facts that must accompany every registered load.
  private static List<Delivery.Kind> kinds(JsonObject load) throws IOException {
    if (!(member(load, "kinds") instanceof JsonArray kinds)) {
      throw new IOException("invalid registered kinds");
    }
    var result = new java.util.ArrayList<Delivery.Kind>();
    for (JsonValue value : kinds.elements()) {
      if (!(value instanceof JsonObject kind)
          || !(kind.members().get("component") instanceof JsonString component)
          || !(kind.members().get("name") instanceof JsonString name)
          || !(kind.members().get("members") instanceof JsonObject members)) {
        throw new IOException("invalid registered kind");
      }
      var types = new TreeMap<String, String>(CodePointOrder.INSTANCE);
      for (var entry : members.members().entrySet()) {
        if (!(entry.getValue() instanceof JsonString type)) {
          throw new IOException("invalid registered member type");
        }
        types.put(entry.getKey(), type.value());
      }
      result.add(new Delivery.Kind(component.value(), name.value(), types));
    }
    return List.copyOf(result);
  }

  /// Reads the accepted editor state accompanying the retained load.
  private static Delivery.Current current(JsonObject load) throws IOException {
    JsonObject current = object(load, "current");
    if (!(member(current, "buffers") instanceof JsonArray buffers)) {
      throw new IOException("invalid accepted buffers");
    }
    var values = new java.util.ArrayList<JsonObject>();
    for (JsonValue buffer : buffers.elements()) {
      if (!(buffer instanceof JsonObject value)) {
        throw new IOException("invalid accepted buffer");
      }
      values.add(value);
    }
    if (!(member(current, "syntax") instanceof JsonArray syntax))
      throw new IOException("invalid syntax paths");
    var paths = new ArrayList<String>();
    for (JsonValue item : syntax.elements()) {
      if (!(item instanceof JsonString path)) throw new IOException("invalid syntax path");
      paths.add(path.value());
    }
    return new Delivery.Current(member(current, "initialization"), values, paths);
  }

  /// Whether the open documents wait for their text.
  enum Waiting {
    YES,
    NO
  }

  /// Reads what a child reports.
  static Report report(JsonObject control) throws IOException {
    return switch (kind(control)) {
      case TAKE -> new Take();
      case STARTED -> started(control);
      case ENDED -> new Ended(integer(control, "run"));
      case COMPILED -> new Compiled(integer(control, "compile"));
      case PUBLISHED ->
          new Published(
              string(control, "path"), flag(control, "diagnostics"), flag(control, "syntax"));
      case BOUND ->
          new Bound(
              integer(control, "compile"),
              string(control, "snapshot"),
              object(control, "retained"));
      case PREPARE_BOUND ->
          new PrepareBound(
              integer(control, "compile"),
              string(control, "snapshot"),
              object(control, "retained"));
      case RESOURCE_FAILED -> resourceFailed(control);
      case INPUT_RESOURCE_FAILED -> {
        if (control.members().size() != 1) throw new IOException("invalid input resource report");
        yield new InputResourceFailed();
      }
      case TOOL_SESSION -> {
        JsonValue value = member(control, "session");
        if (!(value instanceof JsonString) && !(value instanceof JsonNull)) {
          throw new IOException("invalid tool session");
        }
        yield new ToolSession(
            value instanceof JsonString(String id) ? Optional.of(id) : Optional.empty());
      }
      case TOOL_FAILED -> {
        if (control.members().size() != 1) throw new IOException("invalid tool failure report");
        yield new ToolFailed();
      }
      case TOOL_CALLING -> new ToolCalling(member(control, "request"));
      case JOB_REGISTER -> new JobRegister(member(control, "request"), string(control, "job"));
      case JOB_ENDED -> new JobEnded(string(control, "job"), object(control, "record"));
      case JOB_DISCARD -> new JobDiscard(string(control, "job"));
      case JOB_DISCARDED -> new JobDiscarded(string(control, "job"));
      case BUFFER -> readBuffer(object(control, "buffer"));
      case CLOSED -> new Closed(string(control, "path"));
      case CONTEXT -> new Context(object(control, "context"));
      case UNBLOCKED -> new Unblocked();
      case RESYNCHRONIZATION -> new Resynchronization(flag(control, "waiting"));
      case RESYNCHRONIZATION_TAKEN -> new ResynchronizationTaken(flag(control, "waiting"));
      case BEGIN,
          UNREADABLE,
          ACTIVATE,
          RETAINED,
          COMPLETED_JOBS,
          BOUND_ACK,
          JOB_ACK,
          JOB_DISCARD_ACK ->
          throw new IOException("a child sent a control only the front sends: " + kind(control));
    };
  }

  static JsonObject inputResourceFailed() {
    return of(Kind.INPUT_RESOURCE_FAILED, Map.of());
  }

  /// Reads a checkpoint failure only when its identity and captured versions are valid.
  private static ResourceFailed resourceFailed(JsonObject control) throws IOException {
    int compile = integer(control, "compile");
    String snapshot = string(control, "snapshot");
    JsonObject versions = object(control, "versions");
    if (compile == 0 || snapshot.isEmpty()) {
      throw new IOException("a resource failure has no compile or snapshot");
    }
    for (JsonValue version : versions.members().values()) {
      if (!(version instanceof JsonInteger(long value))
          || value < Integer.MIN_VALUE
          || value > Integer.MAX_VALUE) {
        throw new IOException("a resource failure has an invalid version");
      }
    }
    return new ResourceFailed(compile, snapshot, versions);
  }

  /// A start, whose identity is a string or null.
  private static Started started(JsonObject control) throws IOException {
    Optional<String> identity =
        member(control, "identity") instanceof JsonString(String value)
            ? Optional.of(value)
            : Optional.empty();
    return new Started(integer(control, "run"), object(control, "versions"), identity);
  }

  /// A buffer, of which the front reads the path and the version.
  private static Buffer readBuffer(JsonObject buffer) throws IOException {
    if (member(buffer, "version") instanceof JsonInteger(long version)
        && version >= Integer.MIN_VALUE
        && version <= Integer.MAX_VALUE) {
      return new Buffer(string(buffer, "path"), (int) version, buffer);
    }
    throw new IOException("a buffer's `version` is not a version");
  }

  /// Reads what the front hands a child.
  static Delivery delivery(JsonObject control) throws IOException {
    return switch (kind(control)) {
      case BEGIN ->
          new Delivery.Begin(
              member(control, "params"), flag(control, "initialized"), member(control, "seed"));
      case UNREADABLE -> new Delivery.Unreadable();
      case ACTIVATE -> new Delivery.Activate();
      case RETAINED ->
          new Delivery.Retained(
              member(control, "snapshot") instanceof JsonString(String snapshot)
                  ? Optional.of(snapshot)
                  : Optional.empty(),
              flag(control, "blocked"),
              retainedLoad(control));
      case COMPLETED_JOBS -> new Delivery.Completed(object(control, "jobs"));
      case TAKE,
          STARTED,
          ENDED,
          COMPILED,
          PUBLISHED,
          BOUND,
          PREPARE_BOUND,
          RESOURCE_FAILED,
          INPUT_RESOURCE_FAILED,
          TOOL_SESSION,
          TOOL_FAILED,
          TOOL_CALLING,
          JOB_REGISTER,
          JOB_ENDED,
          JOB_DISCARD,
          JOB_DISCARDED,
          JOB_ACK,
          JOB_DISCARD_ACK,
          BOUND_ACK,
          BUFFER,
          CLOSED,
          CONTEXT,
          UNBLOCKED,
          RESYNCHRONIZATION,
          RESYNCHRONIZATION_TAKEN ->
          throw new IOException("the front sent a control only a child sends: " + kind(control));
    };
  }

  private static Optional<Delivery.Load> retainedLoad(JsonObject control) throws IOException {
    JsonValue value = control.members().get("load");
    return value == null || value instanceof JsonNull ? Optional.empty() : Optional.of(load(value));
  }

  /// A control of the kind with these members.
  private static JsonObject of(Kind kind, Map<String, JsonValue> members) {
    var all = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    all.putAll(members);
    all.put("kind", new JsonString(kind.word()));
    return new JsonObject(all);
  }

  /// The kind a control names.
  private static Kind kind(JsonObject control) throws IOException {
    String word = string(control, "kind");
    for (Kind kind : Kind.values()) {
      if (kind.word().equals(word)) {
        return kind;
      }
    }
    throw new IOException("a control frame names no kind this pipe carries: " + word);
  }

  /// A member the control must have.
  private static JsonValue member(JsonObject control, String name) throws IOException {
    JsonValue value = control.members().get(name);
    if (value == null) {
      throw new IOException("a control frame has no `" + name + "`");
    }
    return value;
  }

  /// A member that is a count an `int` holds.
  private static int integer(JsonObject control, String name) throws IOException {
    if (member(control, name) instanceof JsonInteger(long value)
        && value >= 0
        && value <= Integer.MAX_VALUE) {
      return (int) value;
    }
    throw new IOException("a control frame's `" + name + "` is not a count");
  }

  /// A member that is a nonnegative long count.
  private static long count(JsonObject control, String name) throws IOException {
    if (member(control, name) instanceof JsonInteger(long value) && value >= 0) {
      return value;
    }
    throw new IOException("a control frame's `" + name + "` is not a count");
  }

  /// A member that is a string.
  private static String string(JsonObject control, String name) throws IOException {
    if (member(control, name) instanceof JsonString(String value)) {
      return value;
    }
    throw new IOException("a control frame's `" + name + "` is not a string");
  }

  /// A member that is an object.
  private static JsonObject object(JsonObject control, String name) throws IOException {
    if (member(control, name) instanceof JsonObject value) {
      return value;
    }
    throw new IOException("a control frame's `" + name + "` is not an object");
  }

  /// A member that is true or false.
  private static boolean flag(JsonObject control, String name) throws IOException {
    if (member(control, name) instanceof JsonBoolean value) {
      return value == JsonBoolean.TRUE;
    }
    throw new IOException("a control frame's `" + name + "` is not true or false");
  }
}

package org.assemblyengine.serve;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.workspace.CheckpointCodec;

/// What the front hands a child process when the child takes its next input.
public sealed interface Delivery
    permits Delivery.Message,
        Delivery.Begin,
        Delivery.Unreadable,
        Delivery.Activate,
        Delivery.Retained,
        Delivery.Completed {
  /// A client's message, its body as the client sent it.
  final class Message implements Delivery {
    private final byte[] body;

    Message(byte[] body) {
      this.body = body;
    }

    /// A copy of the body.
    public byte[] body() {
      return body.clone();
    }
  }

  /// Starts a compile process's session with the parameters of the `initialize` request the front
  /// answered.
  ///
  /// @param initialized whether the client had sent `initialized` before the process started
  /// @param seed what an ended compile process reported, for a process that takes its place, or
  ///   null for the session's first process
  record Begin(JsonValue params, boolean initialized, JsonValue seed) implements Delivery {}

  /// A client's body was not JSON, so the compile process asks every open document for its text.
  record Unreadable() implements Delivery {}

  /// Starts compilation after carried inputs have been replayed.
  record Activate() implements Delivery {}

  /// The identity of the snapshot the compile process retains, or none when no compile has bound,
  /// and whether the current inputs are of the identity whose compile ran past the limit, so no
  /// compile of them may run. A worker hears it before the message it is current for, and it takes
  /// no turn of its own.
  record Retained(Optional<String> snapshot, boolean blocked, Optional<Load> load)
      implements Delivery {}

  /// Completed job values retained by the front.
  record Completed(JsonObject jobs) implements Delivery {}

  /// The member types captured for one registered kind, independent of a bound design.
  record Kind(String component, String name, Map<String, String> members) {
    /// Copies the captured member declarations.
    public Kind {
      members = Map.copyOf(members);
    }

    /// Keeps only the registration facts the worker needs to validate a handled member.
    public static Kind of(EditorResult.Kind kind) {
      return new Kind(kind.component(), kind.name(), kind.members());
    }

    /// Adapts the registration facts to the authoring registrar's metadata input.
    public EditorResult.Kind declaration() {
      return new EditorResult.Kind(
          component,
          name,
          members,
          List.of(),
          List.of(),
          Optional.empty(),
          java.util.Set.of(),
          Map.of(),
          Map.of());
    }
  }

  /// The fingerprints of the registered load and the components used by the bound site.
  record Load(
      Map<String, String> fingerprints,
      List<String> uses,
      List<Kind> kinds,
      Optional<JsonObject> checkpoint,
      long sessions,
      Current current,
      long serve) {
    private static final long NO_JOB_SESSIONS = 0;
    private static final long NO_SERVE_NUMBER = 0;

    /// Copies the captured values.
    public Load {
      fingerprints = Map.copyOf(fingerprints);
      uses = List.copyOf(uses);
      kinds = List.copyOf(kinds);
    }

    /// Registration facts travel with the checkpoint, including when the worker is replaced.
    public EditorResult.Aspects aspects() {
      return checkpoint.flatMap(CheckpointCodec::aspects).orElse(EditorResult.Aspects.UNAVAILABLE);
    }

    /// A legacy checkpoint can omit the section. An empty batch is still a checked registration.
    public SocketFacts.Batch sockets() {
      return checkpoint.map(CheckpointCodec::sockets).orElse(SocketFacts.Batch.UNAVAILABLE);
    }

    /// A load without a captured checkpoint.
    public Load(Map<String, String> fingerprints, List<String> uses, List<Kind> kinds) {
      this(
          fingerprints,
          uses,
          kinds,
          Optional.empty(),
          NO_JOB_SESSIONS,
          new Current(JsonNull.NULL, List.of()),
          NO_SERVE_NUMBER);
    }

    /// A load captured before any tool session began.
    public Load(
        Map<String, String> fingerprints,
        List<String> uses,
        List<Kind> kinds,
        Optional<JsonObject> checkpoint) {
      this(
          fingerprints,
          uses,
          kinds,
          checkpoint,
          NO_JOB_SESSIONS,
          new Current(JsonNull.NULL, List.of()),
          NO_SERVE_NUMBER);
    }

    /// A captured load without an allocated job session.
    public Load(
        Map<String, String> fingerprints,
        List<String> uses,
        List<Kind> kinds,
        Optional<JsonObject> checkpoint,
        long sessions,
        Current current) {
      this(fingerprints, uses, kinds, checkpoint, sessions, current, NO_SERVE_NUMBER);
    }
  }

  /// The accepted editor buffers and initialization used to project an edit.
  record Current(JsonValue initialization, List<JsonObject> buffers, List<String> syntax) {
    /// Copies the accepted buffers.
    public Current {
      buffers = List.copyOf(buffers);
      syntax = List.copyOf(syntax);
    }

    /// A current state without syntax findings.
    public Current(JsonValue initialization, List<JsonObject> buffers) {
      this(initialization, buffers, List.of());
    }
  }
}

package org.assemblyengine.lsp;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;

/// The pipe between a compile process and the front process that relays a client to it.
///
/// The front answers the lifecycle of the session itself, so a compile process is started with the
/// client's `initialize` parameters rather than sent the request, and a process that takes the
/// place of an ended one with a seed of what that one reported. It takes one message at a time when
/// it is ready for it, and besides the messages it sends the client it tells the front when each
/// compile starts and ends and what its inputs were, which compile was handed to the client and
/// which bound, what it published, each open buffer and context it accepted, when a blocked
/// identity no longer blocks, and whether its open documents are waiting to send their text again.
public interface CompileChannel {
  /// What the front sends a compile process.
  sealed interface Input permits Message, Begin, Unreadable, Activate {}

  /// A client's message, its body as the client sent it.
  final class Message implements Input {
    private final byte[] body;

    /// Copies the body.
    public Message(byte[] body) {
      this.body = body.clone();
    }

    /// The body.
    public byte[] body() {
      return body.clone();
    }
  }

  /// Starts the session with the parameters of the `initialize` request the front answered.
  ///
  /// @param initialized whether the client had sent `initialized` before this process started
  /// @param seed what an ended compile process reported, which this one starts from, or a JSON null
  ///   for the session's first process
  record Begin(JsonValue params, boolean initialized, JsonValue seed) implements Input {}

  /// Whether a compile publishes diagnostics for a path, or the empty array that clears it.
  enum Diagnostics {
    SOME,
    SYNTAX,
    NONE
  }

  /// A client's body was not JSON, so the process asks every open document for its text again.
  record Unreadable() implements Input {}

  /// Starts compilation after carried inputs have been replayed.
  record Activate() implements Input {}

  /// Whether the open documents are waiting to send their text again.
  enum Resynchronization {
    WAITING,
    DONE
  }

  /// A compile that started.
  ///
  /// @param run the compile's place among the compiles this process started, from 1
  /// @param versions the versions of the buffers it compiles
  /// @param identity the snapshot identity of its inputs, when they could be read
  record Started(int run, Map<String, Integer> versions, Optional<String> identity) {
    public Started {
      versions = Collections.unmodifiableMap(new LinkedHashMap<>(versions));
    }
  }

  /// Asks the front for the next input and waits for it; empty once the front has closed the pipe.
  Optional<Input> take() throws IOException;

  /// Ends the channel and wakes any waiting reader.
  default void close() throws IOException {}

  /// Sends one message to the client.
  void send(JsonObject message) throws IOException;

  /// Tells the front a compile has started.
  void compileStarted(Started started) throws IOException;

  /// Tells the front a compile it was told of has ended, published or superseded.
  ///
  /// @param run the number its start gave
  void compileEnded(int run) throws IOException;

  /// Tells the front that the compile with this number was handed to the client, so the next
  /// process numbers its compiles after it.
  void compiled(int compile) throws IOException;

  /// Tells the front, before the notification goes to the client, that a compile publishes the
  /// diagnostics of a path, and whether they are any.
  void published(String path, Diagnostics diagnostics) throws IOException;

  /// Tells the front that the compile with this number bound and is retained, under this snapshot
  /// identity, and the snapshot it retains as [Restart#snapshot] gives it.
  void bound(int compile, String snapshot, JsonObject retained) throws IOException;

  /// Waits for the front to validate and commit the complete bound snapshot before publication.
  void prepareBound(int compile, String snapshot, JsonObject retained) throws IOException;

  /// Reports that the captured checkpoint cannot be encoded before its transfer begins.
  void resourceFailed(int compile, String snapshot, Map<String, Integer> versions)
      throws IOException;

  /// Tells the front that an open or a change of a document was accepted, with the buffer as
  /// [Restart#buffer] gives it.
  void accepted(JsonObject buffer) throws IOException;

  /// Tells the front that the document at this path was closed.
  void closed(String path) throws IOException;

  /// Tells the front that a context was accepted, as [Restart#context] gives it.
  void context(JsonObject context) throws IOException;

  /// Tells the front that the inputs are no longer of the identity it seeded as blocked.
  void unblocked() throws IOException;

  /// Tells the front whether the open documents are waiting to send their text again.
  void resynchronization(Resynchronization state) throws IOException;

  /// Reports the state after taking the front's instruction to require fresh text.
  void resynchronizationTaken(Resynchronization state) throws IOException;
}

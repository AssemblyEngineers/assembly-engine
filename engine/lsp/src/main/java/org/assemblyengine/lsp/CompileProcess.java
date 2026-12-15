package org.assemblyengine.lsp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.lsp.CompileChannel.Resynchronization;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;

/// The language server run as the compile process of a front that relays a client to it: the
/// session reads what the front hands it, answers through the front, and tells the front of each
/// compile, of what it accepted and of every change in whether its open documents await their text.
final class CompileProcess {
  private CompileProcess() {}

  /// The session's channel over the pipe to the front.
  record Relay(CompileChannel channel) implements LspSession.Channel {
    @Override
    public Optional<LspSession.Input> read() throws IOException {
      Optional<CompileChannel.Input> next = channel.take();
      if (next.isEmpty()) {
        return Optional.empty();
      }
      LspSession.Input input =
          switch (next.orElseThrow()) {
            case CompileChannel.Message message ->
                new LspSession.Frame(CanonicalJson.readValue(message.body()));
            case CompileChannel.Unreadable _ -> new LspSession.Resynchronize();
            case CompileChannel.Activate _ -> new LspSession.Activate();
            case CompileChannel.Begin begin ->
                new LspSession.Begin(
                    selection(begin), begin.initialized(), Restart.read(begin.seed()));
          };
      return Optional.of(input);
    }

    @Override
    public void write(JsonObject message) throws IOException {
      channel.send(message);
    }

    @Override
    public void close() throws IOException {
      channel.close();
    }

    /// The selection of parameters the front accepted when it answered `initialize`.
    private static Initialize.Selection selection(CompileChannel.Begin begin) {
      return Initialize.read(begin.params())
          .orElseThrow(
              () -> new IllegalStateException("the front began a session it should have refused"));
    }
  }

  /// The reports of the workspace's compiles and of what it accepted, sent to the front as they
  /// happen.
  record Reports(CompileChannel channel, Function<BoundSnapshot, JsonObject> encoder)
      implements CompileReports {
    Reports(CompileChannel channel) {
      this(channel, Restart::snapshot);
    }

    // The front ends a compile run past its limit and blocks the identity of its inputs, so every
    // compile's start names that identity.
    @Override
    public boolean identifies() {
      return true;
    }

    @Override
    public void started(Workspace.Start start) {
      var started = new CompileChannel.Started(start.run(), start.versions(), start.identity());
      report(() -> channel.compileStarted(started));
    }

    @Override
    public void ended(int run) {
      report(() -> channel.compileEnded(run));
    }

    @Override
    public void compiled(int compile) {
      report(() -> channel.compiled(compile));
    }

    @Override
    public void published(String path, CompileChannel.Diagnostics diagnostics) {
      report(() -> channel.published(path, diagnostics));
    }

    @Override
    public void prepareBound(int compile, BoundSnapshot snapshot) {
      JsonObject retained;
      try {
        retained = encoder.apply(snapshot);
      } catch (CheckpointCodec.ResourceFailure failure) {
        report(() -> channel.resourceFailed(compile, snapshot.id(), snapshot.versions()));
        throw failure;
      }
      report(() -> channel.prepareBound(compile, snapshot.id(), retained));
    }

    @Override
    public void accepted(String path, OpenBuffers.Buffer buffer) {
      report(() -> channel.accepted(Restart.buffer(path, buffer)));
    }

    @Override
    public void closed(String path) {
      report(() -> channel.closed(path));
    }

    @Override
    public void context(EditorContext.Selection selection) {
      report(() -> channel.context(Restart.context(selection)));
    }

    @Override
    public void unblocked() {
      report(channel::unblocked);
    }

    /// Sends a report from the thread that has it, where a failure of the pipe ends what that
    /// thread was doing.
    private static void report(Send send) {
      try {
        send.run();
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
    }

    /// One report that may fail on the pipe.
    @FunctionalInterface
    private interface Send {
      /// Writes the report to the pipe.
      void run() throws IOException;
    }
  }

  /// The editor operations of the session, telling the front each time an input makes the open
  /// documents start or stop waiting for their text.
  static final class Watched implements LspSession.Operations {
    private final LspSession.Operations operations;
    private final CompileChannel channel;
    private Resynchronization reported = Resynchronization.DONE;

    Watched(LspSession.Operations operations, CompileChannel channel) {
      this.operations = operations;
      this.channel = channel;
    }

    @Override
    public void initialize(Initialize.Selection selection, LspSession.Output output)
        throws IOException {
      operations.initialize(selection, output);
    }

    // The front seeded the documents' wait from what the ended process told it, so it knows the
    // state this one starts in, and hears only of a change from it.
    @Override
    public void restore(Restart restart) throws IOException {
      operations.restore(restart);
      reported = state();
    }

    @Override
    public void initialized() throws IOException {
      operations.initialized();
    }

    @Override
    public void notification(LspSession.Call call) throws IOException {
      operations.notification(call);
      report();
    }

    @Override
    public Optional<CompletableFuture<LspSession.Reply>> request(LspSession.Call call)
        throws IOException {
      return operations.request(call);
    }

    @Override
    public Optional<ColumnProbeRequests.Read> columnProbe() {
      return operations.columnProbe();
    }

    // The front marks the documents as waiting when it relays a body that is not JSON, so it is
    // told the state after every resynchronization, whatever it was before.
    @Override
    public void resynchronize() throws IOException {
      operations.resynchronize();
      reported = state();
      channel.resynchronizationTaken(reported);
    }

    @Override
    public boolean resynchronizing() {
      return operations.resynchronizing();
    }

    @Override
    public boolean acceptsSceneRequests() {
      return operations.acceptsSceneRequests();
    }

    /// Tells the front when the documents' wait has started or ended since it was last told.
    private void report() throws IOException {
      Resynchronization now = state();
      if (now != reported) {
        reported = now;
        channel.resynchronization(now);
      }
    }

    private Resynchronization state() {
      return operations.resynchronizing() ? Resynchronization.WAITING : Resynchronization.DONE;
    }
  }
}

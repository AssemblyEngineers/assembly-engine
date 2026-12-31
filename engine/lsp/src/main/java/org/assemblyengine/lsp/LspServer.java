package org.assemblyengine.lsp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.Executors;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.Workspace;

/// Owns the execution resources for one framed editor session.
public final class LspServer {
  private LspServer() {}

  /// Serves one session, starting from the stored files the command line selects, either or both of
  /// which may be absent, and stops its compile work when the session ends.
  public static int run(InputStream input, OutputStream output, EditorInputs startup)
      throws IOException {
    return run(input, output, startup, EditorOperations.Mode.EDITOR);
  }

  /// A direct world editor keeps the ordinary protocol and never opens a Studio job ledger.
  public static int runWorld(InputStream input, OutputStream output, EditorInputs startup)
      throws IOException {
    return run(input, output, startup, EditorOperations.Mode.WORLD_EDITOR);
  }

  /// Select the editor's root before the first compile.
  private static int run(
      InputStream input, OutputStream output, EditorInputs startup, EditorOperations.Mode mode)
      throws IOException {
    try (var timer = Executors.newSingleThreadScheduledExecutor();
        var workers = Executors.newFixedThreadPool(2)) {
      var threads = new Workspace.Threads(timer, workers);
      try (var operations =
          new EditorOperations(EditorContext.start(startup), threads, CompileReports.NONE, mode)) {
        return new LspSession(input, output, operations).run();
      }
    }
  }

  /// Serves one session as the compile process of a front that relays its client, starting from the
  /// stored files the front's command line selects, until the front closes the pipe. Each method is
  /// answered as [#run(InputStream, OutputStream, EditorInputs)] answers it.
  ///
  /// Each compile runs on a thread of its own. A component's code that never returns holds its
  /// thread for good, so a later compile never waits for a thread behind it, and the front times
  /// every compile from its start. It returns once the pipe ends, whatever its compiles are doing,
  /// since the process must still end with the front however the front ended: the compile threads
  /// are daemons that nothing waits for.
  public static int compile(CompileChannel channel, EditorInputs startup) throws IOException {
    return compile(channel, startup, EditorOperations.Mode.SERVE);
  }

  /// The Studio front has validated the world handshake before launching this compiler.
  public static int compileWorld(CompileChannel channel, EditorInputs startup) throws IOException {
    return compile(channel, startup, EditorOperations.Mode.WORLD);
  }

  /// Preserve the chosen root type across compiler restarts.
  private static int compile(
      CompileChannel channel, EditorInputs startup, EditorOperations.Mode mode) throws IOException {
    var workers =
        Executors.newThreadPerTaskExecutor(
            Thread.ofPlatform().daemon().name("ae-compile-", 1).factory());
    try (var timer = Executors.newSingleThreadScheduledExecutor()) {
      var threads = new Workspace.Threads(timer, workers);
      var reports = new CompileProcess.Reports(channel);
      try (var operations =
          new EditorOperations(EditorContext.start(startup), threads, reports, mode)) {
        var watched = new CompileProcess.Watched(operations, channel);
        return new LspSession(new CompileProcess.Relay(channel), watched).run();
      }
    } finally {
      workers.shutdownNow();
    }
  }
}

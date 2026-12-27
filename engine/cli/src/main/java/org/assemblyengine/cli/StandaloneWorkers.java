package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import org.assemblyengine.engine.editor.EditorInputs;
import org.jspecify.annotations.Nullable;

/// Owns at most one standalone child. A caller running commands in sequence may keep the worker
/// after a successful command. Every other end discards it before the ledger closes.
final class StandaloneWorkers implements AutoCloseable {
  private final SolveCommand.ChildStart start;
  private final Retention retention;
  private @Nullable WorkerPipe active;

  /// The extent to which a successful worker can be shared.
  enum Retention {
    COMMAND,
    SESSION
  }

  StandaloneWorkers(SolveCommand.ChildStart start, Retention retention) {
    this.start = start;
    this.retention = retention;
  }

  /// The command owns its lease exclusively until it has finished with the worker.
  Lease acquire(Path site, EditorInputs inputs) throws IOException {
    return new Lease(worker(site, inputs));
  }

  private WorkerPipe worker(Path site, EditorInputs inputs) throws IOException {
    if (active != null && !active.alive()) close();
    if (active == null) active = new WorkerPipe(start.start(site, inputs));
    return active;
  }

  @Override
  public void close() {
    if (active != null) {
      active.close();
      active = null;
    }
  }

  /// Close a failed or abandoned request while its job directories are still protected.
  final class Lease implements AutoCloseable {
    private WorkerPipe pipe;
    private boolean completed;

    private Lease(WorkerPipe pipe) {
      this.pipe = pipe;
    }

    WorkerPipe pipe() {
      return pipe;
    }

    /// Only check for replacement before dispatch. A broken pipe during a job ends the run.
    WorkerPipe beforeJob(Path site, EditorInputs inputs) throws IOException {
      pipe = worker(site, inputs);
      return pipe;
    }

    boolean shared() {
      return retention == Retention.SESSION;
    }

    void completed() {
      completed = true;
    }

    @Override
    public void close() {
      if (!completed || !shared()) StandaloneWorkers.this.close();
    }
  }
}

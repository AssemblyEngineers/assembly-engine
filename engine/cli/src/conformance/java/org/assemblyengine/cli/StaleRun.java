package org.assemblyengine.cli;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.lsp.StandaloneCapture;

/// Runs `ae solve --stale` on a saved site, delivering the interruptions a case asks for.
final class StaleRun {
  private static final int POLL_MILLIS = 10;
  private static final int WAIT_ATTEMPTS = 6000;

  private StaleRun() {}

  /// When a run is interrupted: before anything, after the numbered job ends, or when a solver says
  /// it waits.
  record Interruption(boolean before, int afterJob, boolean onWaiting) {
    static final Interruption NONE = new Interruption(false, 0, false);
  }

  /// What a run printed and ended with.
  record Result(ExitCode exit, String out, String err) {}

  static StandaloneCapture.Captured compile(Path site, EditorInputs inputs) throws Exception {
    return StandaloneCapture.compile(new Engine(WorldLayout.open(site)), inputs, Map.of());
  }

  /// The inputs that select the stored snapshot and registry, when the site has them.
  static EditorInputs inputs(Path site) throws IOException {
    Path store = site.resolve(Files.exists(site.resolve("world.ae")) ? ".ae-world" : ".ae");
    Path snapshots = store.resolve("snapshots");
    if (!Files.isDirectory(snapshots)) return new EditorInputs(Optional.empty(), Optional.empty());
    try (var listed = Files.list(snapshots)) {
      String digits =
          listed
              .map(path -> path.getFileName().toString())
              .filter(name -> name.endsWith(".json"))
              .map(name -> name.substring(0, name.length() - ".json".length()))
              .findFirst()
              .orElseThrow();
      return new EditorInputs(
          Optional.of(new DigestPrefix(digits)),
          Files.isDirectory(store.resolve("registry"))
              ? Optional.of(new DigestPrefix(storedDump(store.resolve("registry"))))
              : Optional.empty());
    }
  }

  /// The digest of the dump the site stores, or of the common one when it stores none.
  private static String storedDump(Path registries) throws IOException {
    try (var listed = Files.list(registries)) {
      return listed
          .map(path -> path.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .map(name -> name.substring(0, name.length() - ".json".length()))
          .findFirst()
          .orElse(PendingSolveSite.REGISTRY);
    }
  }

  /// A change to the site made when the run starts its first worker, after its compile.
  interface Change {
    void apply(Path site) throws IOException;
  }

  /// Runs the command in the calling thread.
  static Result run(Path site, Rendering rendering, Interruption interruption) throws Exception {
    return run(site, rendering, interruption, _ -> {});
  }

  /// Runs the command in the calling thread, changing the site once its compile has bound it.
  static Result run(Path site, Rendering rendering, Interruption interruption, Change afterCompile)
      throws Exception {
    return run(site, inputs(site), rendering, interruption, afterCompile);
  }

  /// Runs the command in the calling thread with the stored files that the inputs select.
  static Result run(
      Path site,
      EditorInputs inputs,
      Rendering rendering,
      Interruption interruption,
      Change afterCompile)
      throws Exception {
    var command =
        new SolveCommand((root, selected) -> {
          afterCompile.apply(root);
          Process process =
              Files.exists(root.resolve(StaleCase.CONTROL).resolve("incomplete"))
                  ? refusingWorker()
                  : new ChildLauncher(root, selected).startStandalone();
          return interruption.afterJob() == 0
              ? process
              : new EndingProcess(process, interruption.afterJob());
        });
    command.stale = true;
    if (Files.exists(site.resolve("world.ae"))) {
      command.assembly = org.assemblyengine.engine.WorldLayout.open(site).assembly();
    }
    command.snapshot = inputs.snapshot().orElse(null);
    command.registry = inputs.registry().orElse(null);

    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var events =
        new EventSink(
            rendering, InputStream.nullInputStream(), new PrintStream(out), new PrintStream(err));

    var done = new AtomicBoolean();
    Thread caller = Thread.currentThread();
    CompletableFuture<Void> watcher = CompletableFuture.completedFuture(null);
    if (interruption.onWaiting()) {
      watcher =
          CompletableFuture.runAsync(() -> {
            Path waiting = site.resolve(StaleCase.CONTROL).resolve("waiting");
            for (int attempt = 0; attempt < WAIT_ATTEMPTS && !done.get(); attempt++) {
              if (Files.exists(waiting)) {
                caller.interrupt();
                return;
              }
              pause();
            }
          });
    }
    if (interruption.before()) Thread.currentThread().interrupt();
    ExitCode exit = command.run(site, events);
    done.set(true);
    watcher.join();
    Thread.interrupted();
    return new Result(
        exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  /// A worker that answers its first request as one does that finds the retained capture lacking
  /// material, which the command's own capture never yields.
  private static Process refusingWorker() throws IOException {
    return new ProcessBuilder(
            "/bin/sh", "-c", "read request; echo '{\"refused\":\"incomplete_capture\"}'")
        .start();
  }

  private static void pause() {
    try {
      Thread.sleep(POLL_MILLIS);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
    }
  }

  /// Interrupt the command after a completed job and before it can start another. The next request
  /// or the end of the process marks that boundary, even when several jobs use the same worker.
  static class EndingProcess extends Process {
    private final Process process;
    private final int afterJob;
    private int started;

    EndingProcess(Process process, int afterJob) {
      this.process = process;
      this.afterJob = afterJob;
    }

    @Override
    public OutputStream getOutputStream() {
      return new FilterOutputStream(process.getOutputStream()) {
        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
          String frame = new String(bytes, offset, length, StandardCharsets.UTF_8);
          if (frame.contains("\"stale\":true")) {
            interruptIfDue();
            started++;
          }
          out.write(bytes, offset, length);
        }
      };
    }

    private void interruptIfDue() {
      if (started == afterJob) Thread.currentThread().interrupt();
    }

    @Override
    public InputStream getInputStream() {
      return process.getInputStream();
    }

    @Override
    public InputStream getErrorStream() {
      return process.getErrorStream();
    }

    @Override
    public int waitFor() throws InterruptedException {
      return process.waitFor();
    }

    @Override
    public int exitValue() {
      return process.exitValue();
    }

    @Override
    public void destroy() {
      process.destroy();
    }

    @Override
    public Process destroyForcibly() {
      process.destroyForcibly();
      interruptIfDue();
      return this;
    }

    @Override
    public CompletableFuture<Process> onExit() {
      return process.onExit().thenApply(_ -> this);
    }

    @Override
    public boolean isAlive() {
      return process.isAlive();
    }

    @Override
    public long pid() {
      return process.pid();
    }

    @Override
    public ProcessHandle toHandle() {
      return process.toHandle();
    }
  }
}

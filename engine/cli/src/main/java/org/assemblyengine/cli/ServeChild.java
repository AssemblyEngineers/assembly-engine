package org.assemblyengine.cli;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.lsp.LspServer;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Worker;

/// The entry point of a child process of `ae serve`, which the front starts and no command line of
/// `ae` reaches: `compile`, with the `--snapshot` and `--registry` the front's command line gave,
/// runs the language server as the compile process, and `worker` runs the worker. The child speaks
/// to the front on its standard input and output until the front closes the pipe.
public final class ServeChild {
  private ServeChild() {}

  /// Runs the child the arguments name and exits with its status.
  public static void main(String[] arguments) {
    RunLog.start(System.getenv());
    serve(arguments);
  }

  /// Runs the child as [#main] does, in a process whose log has been started or is off.
  static void serve(String[] arguments) {
    // The pipe to the front is standard output alone. Whatever the code a child runs prints on
    // `System.out`, a component's or a tool's, goes to standard error instead, so it can never
    // break a frame of the pipe.
    var pipe = new BufferedOutputStream(new FileOutputStream(FileDescriptor.out));
    var err = new PrintStream(ProcessStreams.err(), true, StandardCharsets.UTF_8);
    var log = new WorkerLog(err);
    authoringOutput(log);
    Thread.setDefaultUncaughtExceptionHandler(new UncaughtFaults(err));

    if (List.of(arguments).equals(List.of("standalone"))) {
      CommandLog.child("standalone");
      try {
        System.exit(StandaloneWorker.run(System.in, pipe, log));
      } catch (IOException failure) {
        CommandLog.failed(failure);
        err.print(Lines.fault(Faults.of(failure)) + "\n");
        System.exit(ExitCode.IO.status());
      }
    }
    // Only the serve session uses the session-wide fault handler.
    UncaughtFaults.serveASession();
    var channel = new ChildChannel(new BufferedInputStream(System.in), pipe);
    try {
      System.exit(run(List.of(arguments), channel, log));
    } catch (IOException failure) {
      CommandLog.failed(failure);
      err.print(Lines.fault(Faults.of(failure)) + "\n");
      System.exit(ExitCode.IO.status());
    }
  }

  /// Direct authoring output to the bounded log, separate from the protocol stream. An encoder can
  /// hold a partial character, and the part can close the stream, so a standalone request installs
  /// a fresh pair before loading its parts.
  static void authoringOutput(WorkerLog log) {
    var output = new PrintStream(log, true, StandardCharsets.UTF_8);
    System.setOut(output);
    System.setErr(output);
  }

  /// Runs the child the arguments name on the channel and returns its status.
  static int run(List<String> arguments, ChildChannel channel) throws IOException {
    return run(arguments, channel, new WorkerLog(ProcessStreams.err()));
  }

  /// Runs a worker with one serialized authoring executor and its process-wide output router.
  private static int run(List<String> arguments, ChildChannel channel, WorkerLog log)
      throws IOException {
    if (arguments.equals(List.of("worker"))) {
      CommandLog.child("worker");
      var world = WorldLayout.open(Path.of("").toAbsolutePath());
      Path site = world.root();
      var lists = new WorkerLists(new Engine(world));
      var tools = new WorkerTools(site, lists);
      var authoring = Executors.newSingleThreadExecutor();
      try {
        return Worker.run(
            channel,
            lists,
            tools,
            new WorkerJobs(JobPaths.world(world), tools, authoring, log),
            authoring);
      } finally {
        authoring.shutdownNow();
      }
    }
    if (arguments.isEmpty() || !arguments.getFirst().equals("compile")) {
      throw new IllegalArgumentException("a child of ae serve is `compile` or `worker`");
    }
    CommandLog.child("compile");
    return LspServer.compileWorld(
        new CompileRelay(channel), startup(arguments.subList(1, arguments.size())));
  }

  /// The stored files the front's command line selected, as `--snapshot` and `--registry` with
  /// their digests.
  private static EditorInputs startup(List<String> options) {
    var startup = EditorInputs.NONE;
    for (int index = 0; index + 1 < options.size(); index += 2) {
      Optional<DigestPrefix> selector = Optional.of(new DigestPrefix(options.get(index + 1)));
      startup =
          switch (options.get(index)) {
            case "--snapshot" -> new EditorInputs(selector, startup.registry());
            case "--registry" -> new EditorInputs(startup.snapshot(), selector);
            default ->
                throw new IllegalArgumentException(
                    "a compile child takes --snapshot and --registry");
          };
    }
    if (options.size() % 2 != 0) {
      throw new IllegalArgumentException("each option of a compile child has a value");
    }
    return startup;
  }
}

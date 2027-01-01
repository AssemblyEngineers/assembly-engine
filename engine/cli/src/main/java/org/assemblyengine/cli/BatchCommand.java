package org.assemblyengine.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.Engine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Help.Ansi;

/// A sequence of complete CLI invocations. The site is read from each request.
@Command(
    name = "batch",
    description = "Runs solve, untimed plan and check from JSON lines.",
    preprocessor = ArgumentOrder.Arguments.class)
final class BatchCommand implements SiteCommand {
  @Override
  public ExitCode run(Path site, EventSink events) {
    UncaughtFaults.serveASession();
    try (var workers =
        new StandaloneWorkers(
            (root, inputs) -> new ChildLauncher(root, inputs).startStandalone(),
            StandaloneWorkers.Retention.SESSION)) {
      new BatchSession(events.input(), events.protocol(), workers).run();
      return ExitCode.FINISHED;
    } catch (IOException failure) {
      events.protocolFailure(failure);
      return ExitCode.IO;
    }
  }

  /// Use the normal parser once. A timed plan can halt its whole process, so refuse before arming.
  static JsonObject execute(BatchLine.Request request, StandaloneWorkers workers) {
    if (!List.of("solve", "plan", "check").contains(request.command())) return unsupported(request);
    var invocation = Invocation.parse(request.arguments());
    if (invocation instanceof Invocation.Run run
        && run.command() instanceof PlanCommand plan
        && plan.limit.duration().isPresent()) {
      return unsupported(request);
    }
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var output =
        new Ae.Output(
            new PrintStream(out, false, StandardCharsets.UTF_8),
            new PrintStream(err, false, StandardCharsets.UTF_8),
            Ansi.OFF);
    int status =
        Ae.run(
            invocation,
            siteFor(invocation, request.site()),
            InputStream.nullInputStream(),
            output,
            Engine.COMPONENT_READ_TIMEOUT,
            workers);
    CommandLog.requestEnded(status);
    return new JsonObject(
        Map.of(
            "id", new JsonString(request.id()),
            "status", new JsonInteger(status),
            "stdout", new JsonString(out.toString(StandardCharsets.UTF_8)),
            "stderr", new JsonString(err.toString(StandardCharsets.UTF_8))));
  }

  /// A plan can wait for publication after capturing the design. Pin its site before both
  /// operations, and likewise for a check. Solve already pins its root and reports lookup failures.
  private static Path siteFor(Invocation invocation, Path site) {
    if (!(invocation instanceof Invocation.Run run) || run.command() instanceof SolveCommand) {
      return site;
    }
    try {
      return site.toRealPath();
    } catch (IOException unavailable) {
      // A missing site has no physical root. Let the command report its ordinary finding.
      return site;
    }
  }

  private static JsonObject unsupported(BatchLine.Request request) {
    CommandLog.refused("a batch session does not run this command");
    return new JsonObject(
        Map.of("id", new JsonString(request.id()), "error", new JsonString("unsupported command")));
  }
}

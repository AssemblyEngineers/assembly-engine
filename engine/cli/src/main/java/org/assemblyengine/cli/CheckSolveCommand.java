package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// Checks a complete guarded review under the host's acceptance exclusion. The host supplies the
/// exact results and the effective open buffers on standard input. No site file is written.
@Command(
    name = "check-solve",
    description = "Checks a guarded solve review from standard input.",
    preprocessor = ArgumentOrder.Arguments.class)
final class CheckSolveCommand implements SiteCommand {
  @Option(
      names = "--snapshot",
      order = 0,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The snapshot or manifest selected for the solve, by hash prefix.")
  DigestPrefix snapshot;

  @Option(
      names = "--registry",
      order = 1,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The registry dump selected for the solve, by hash prefix.")
  DigestPrefix registry;

  /// Only a successful check of the exact review returns status zero. Malformed input and missing
  /// or unreadable evidence are refusals, never permission to proceed.
  @Override
  public ExitCode run(Path site, EventSink events) {
    var inputs = new EditorInputs(Optional.ofNullable(snapshot), Optional.ofNullable(registry));
    try {
      var request = SolveReviewRequest.read(site, events.input());
      var fingerprint = SolveAcceptance.check(site, inputs, request);
      events.emit(new Event.SolveApproved(fingerprint));
      return ExitCode.FINISHED;
    } catch (IllegalArgumentException invalid) {
      var reason = invalid.getMessage();
      return refuse(events, reason == null || reason.isBlank() ? "invalid solve review" : reason);
    } catch (IOException invalid) {
      return refuse(events, "cannot read the site or retained solve evidence");
    } catch (IllegalStateException
        | NoSuchElementException
        | ClassCastException
        | NullPointerException
        | ArithmeticException invalid) {
      return refuse(events, "incomplete or invalid solve evidence");
    }
  }

  private static ExitCode refuse(EventSink events, String reason) {
    events.emit(new Event.SolveCheckRefused(reason));
    return ExitCode.REFUSED;
  }
}

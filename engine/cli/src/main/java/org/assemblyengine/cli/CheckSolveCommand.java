package org.assemblyengine.cli;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.layout.WorldView;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// Checks a complete guarded review under the host's acceptance exclusion. The host supplies the
/// exact results and the effective open buffers on standard input. No site file is written.
@Command(
    name = "check-solve",
    description = "Checks a guarded solve review or world survey from standard input.",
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

  /// Open the world before interpreting the review so a startup fault reports its path.
  @Override
  public ExitCode run(Path site, EventSink events) {
    return WorldCommand.runSettlement(site, events, layout -> check(layout, events));
  }

  /// Malformed input and missing or unreadable evidence are refusals.
  private ExitCode check(WorldView view, EventSink events) {
    var inputs = new EditorInputs(Optional.ofNullable(snapshot), Optional.ofNullable(registry));
    try {
      var layout = WorldLayout.forSolve(view);
      layout.checkSolveAcceptance();
      var input = events.input();
      if (!(view instanceof WorldLayout)) {
        var bytes = input.readAllBytes();
        layout = selected(view, bytes);
        input = new ByteArrayInputStream(bytes);
      }
      var jobs = JobPaths.world(layout);
      var request = SolveReviewRequest.read(jobs.engine(), input);
      var fingerprint =
          SurveyGuard.requested(jobs, request.offers())
              ? SurveyGuard.check(jobs, request)
              : SolveAcceptance.check(jobs, inputs, request);
      events.emit(new Event.SolveApproved(fingerprint));
      return ExitCode.FINISHED;
    } catch (WorldView.Invalid invalid) {
      CommandLog.refused(invalid);
      return refuse(events, Objects.requireNonNull(invalid.getMessage()));
    } catch (IllegalArgumentException invalid) {
      CommandLog.refused("the solve review was refused", invalid);
      var reason = invalid.getMessage();
      return refuse(events, reason == null || reason.isBlank() ? "invalid solve review" : reason);
    } catch (IOException invalid) {
      CommandLog.failed(invalid);
      return refuse(events, "cannot read the world or retained solve evidence");
    } catch (IllegalStateException
        | NoSuchElementException
        | ClassCastException
        | NullPointerException
        | ArithmeticException invalid) {
      CommandLog.failed(invalid);
      return refuse(events, "incomplete or invalid solve evidence");
    }
  }

  /// The first retained job selects the assembly. Its target is only a locator: the usual review
  /// still authenticates every job, the exact edit and the inputs against the selected assembly.
  private static WorldLayout selected(WorldView view, byte[] bytes) throws IOException {
    if (!(CanonicalJson.readValue(bytes) instanceof ReadResult.Accepted parsed)
        || !(parsed.value() instanceof JsonObject object)
        || !(object.members().get("offers") instanceof JsonArray offers)
        || offers.elements().isEmpty()
        || !(offers.elements().getFirst() instanceof JsonObject first)) {
      throw new IllegalArgumentException("expected one guarded review and the open documents");
    }
    var store = JobPaths.world(WorldLayout.forSolve(view));
    var evidence = SolveEvidence.read(store, SolveGuard.id(first));
    var target = WorkerResult.text(evidence.acceptance(), "element");
    int dot = target.indexOf('.');
    if (dot <= 0) throw new IllegalArgumentException("missing assembly in solve evidence");
    var selected = WorldLayout.discoverAssembly(view.root(), target.substring(0, dot));
    if (selected instanceof WorldLayout || !selected.world().equals(view.world())) {
      throw new IllegalArgumentException("the world changed during the solve review");
    }
    return WorldLayout.forSolve(selected);
  }

  private static ExitCode refuse(EventSink events, String reason) {
    events.emit(new Event.SolveCheckRefused(reason));
    return ExitCode.REFUSED;
  }
}

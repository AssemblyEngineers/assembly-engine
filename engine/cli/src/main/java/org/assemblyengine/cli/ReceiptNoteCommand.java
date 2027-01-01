package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.UsageCause;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// `ae receipt note`: writes the inspection record of a plan of the site, saying who looked at
/// which of its renders, which a live apply's gate then reads, or with `--rollback` the record a
/// live rollback's gate reads. It reads the plan and the renders, sends no request, loads no
/// extension code and writes no file but the record.
@Command(
    name = "note",
    description = "Notes who looked at which renders of a plan, for a live apply or rollback.",
    // The plan comes first; picocli would write it after the options.
    // Wrapped, so that no line of the help is wider than the 80 columns it wraps at.
    customSynopsis = {
      "ae receipt note <plan> [--rollback] --by <name> --render <path>",
      "                [--render <path>]... [--help]"
    },
    preprocessor = ArgumentOrder.Arguments.class)
final class ReceiptNoteCommand implements SiteCommand {
  @Parameters(
      index = "0",
      paramLabel = "<plan>",
      converter = Form.PlanId.class,
      description = "The plan: p- and its id in full.")
  String plan;

  @Option(
      names = "--by",
      required = true,
      paramLabel = "<name>",
      description = "Who looked at the renders.")
  String by;

  @Option(
      names = "--render",
      required = true,
      // One value after each `--render`, so the next option is never read as a render.
      arity = "1",
      paramLabel = "<path>",
      description = "A render of the plan that was looked at. Given once for each render.")
  List<String> renders;

  @Option(
      names = "--rollback",
      description = "The note is for the rollback of the plan: its before images.")
  boolean rollback;

  /// The cause of a usage error that only the whole command line shows: a name or a render path
  /// outside its form, then a render given twice.
  @Override
  public Optional<Refusal> usage(UsageText.Typed line) {
    if (!Engine.isNoteName(by)) {
      return Optional.of(
          Refusal.of(
              UsageCause.INVALID_VALUE, UsageText.notAccepted(by, "--by", new Form.NoteName())));
    }
    Optional<Refusal> elsewhere = refusedRender(this::belongsToPlan);
    if (elsewhere.isPresent()) {
      return elsewhere;
    }
    var given = new LinkedHashSet<String>();
    return renders.stream()
        .filter(render -> !given.add(render))
        .findFirst()
        .map(render ->
            Refusal.of(
                UsageCause.UNEXPECTED_ARGUMENT,
                UsageText.of(
                    UsageText.code(UsageText.typed(render)) + " is given to `--render` twice.",
                    "Give each render once.")));
  }

  /// The refusal of the first render that is not accepted, if there is one.
  private Optional<Refusal> refusedRender(Predicate<String> accepted) {
    return renders.stream()
        .filter(accepted.negate())
        .findFirst()
        .map(render ->
            Refusal.of(
                UsageCause.INVALID_VALUE,
                UsageText.notAccepted(
                    render, "--render", new Form.NoteRender(plan, rollback, accepted))));
  }

  /// Reject a path naming another plan before selecting the store that owns this one.
  private boolean belongsToPlan(String path) {
    String suffix = "/" + plan + "/renders/";
    return path.startsWith(".ae-world/plans" + suffix)
        || path.startsWith(".ae-world/history/legacy/plans" + suffix);
  }

  /// Only the selected world's checked history tells us which namespace owns the render.
  @Override
  public Optional<Refusal> siteUsage(Path site) {
    try {
      var layout = WorldLayout.discover(site);
      Predicate<String> render =
          rollback
              ? path -> Engine.isRollbackNoteRender(layout, plan, path)
              : path -> Engine.isNoteRender(layout, plan, path);
      return refusedRender(render);
    } catch (IOException _) {
      // Let the command report the root failure with the offending path.
      return Optional.empty();
    }
  }

  /// Runs the command for the note and returns how it ended, after emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.emit(new Event.NoteStarted(plan));
    return WorldCommand.run(
        site,
        events,
        layout -> {
          var engine = new Engine(layout);
          var outcome =
              rollback
                  ? engine.noteRollback(plan, by, List.copyOf(renders))
                  : engine.note(plan, by, List.copyOf(renders));
          return SiteCommand.finish(
              events, outcome, noted -> new Event.Noted(noted.path(), noted.planId()));
        });
  }
}

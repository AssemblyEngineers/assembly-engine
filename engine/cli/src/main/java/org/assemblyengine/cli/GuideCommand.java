package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.Guide;
import org.assemblyengine.engine.core.UsageCause;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// `ae guide`: explains how a design is written. In a world it also describes the kinds of the
/// extensions that the world uses. It reads the world's setup, never its designs.
@Command(
    name = "guide",
    description = {
      "Shows how to write a design, and every kind you can use.",
      "In a world this includes the kinds of its extensions. It writes nothing."
    },
    customSynopsis = "ae guide [<kind>...] [--all] [--help]",
    preprocessor = ArgumentOrder.FmtArguments.class)
final class GuideCommand implements SiteCommand {
  @Parameters(
      arity = "0..*",
      paramLabel = "<kind>",
      converter = Form.Name.class,
      description = "A kind to describe in full, with its members and an example.")
  List<String> kinds = new ArrayList<>();

  @Option(names = "--all", description = "Describe every kind in full.")
  boolean all;

  @Override
  public Optional<Refusal> usage(UsageText.Typed line) {
    if (!all || kinds.isEmpty()) return Optional.empty();
    return Optional.of(
        Refusal.of(
            UsageCause.UNEXPECTED_ARGUMENT,
            UsageText.apart(line.command(), "--all", kinds.getFirst())));
  }

  @Override
  public ExitCode run(Path site, EventSink events) {
    events.explainFindings();
    events.emit(new Event.GuideStarted(kinds));
    var query =
        new Guide.Query(
            ToolVersion.current(), kinds, all ? Guide.Detail.FULL : Guide.Detail.LISTED);
    return WorldCommand.runInsideOrOutside(
        site,
        events,
        layout ->
            SiteCommand.finish(events, new Engine(layout).guide(query), Event.GuideAnswered::new),
        () -> SiteCommand.finish(events, new Engine(site).guide(query), Event.GuideAnswered::new));
  }
}

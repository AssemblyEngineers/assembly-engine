package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.RenderOutcome;
import org.assemblyengine.engine.command.RenderRequest;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// `ae render`: draws one view of a plan of the site as one image kind, from the plan, the stored
/// snapshot it was compiled against and an asset archive, and records the result in the plan's
/// `renders/`. A view that cannot be drawn is a recorded outcome that finishes with exit status 0,
/// not a refusal. It loads no extension code and changes no file outside `renders/`.
@Command(
    name = "render",
    description = "Draws one view of a plan as one image kind into the plan's renders.",
    // The plan comes first; picocli would write it after the options.
    customSynopsis = "ae render <plan> --assets <archive> --view <name> --image <kind> [--help]",
    preprocessor = ArgumentOrder.Arguments.class)
final class RenderCommand implements SiteCommand {
  @Parameters(
      index = "0",
      paramLabel = "<plan>",
      converter = Form.PlanId.class,
      description = "The plan: p- and its id in full.")
  String plan;

  @Option(
      names = "--assets",
      required = true,
      paramLabel = "<archive>",
      description =
          "The asset archive to draw with, relative to the working directory, such as the game's"
              + " client jar.")
  String assets;

  @Option(
      names = "--view",
      required = true,
      paramLabel = "<name>",
      converter = Form.View.class,
      description = "The view to draw: top, iso or a view the plan's views.json declares.")
  String view;

  @Option(
      names = "--image",
      required = true,
      paramLabel = "<kind>",
      converter = Form.Image.class,
      description = "The image kind to draw: change, before or after.")
  ImageKind image;

  /// Runs the command and returns how it ended, after emitting the event that says so. The started
  /// event gives the request as the command line gave it.
  @Override
  public ExitCode run(Path site, EventSink events) {
    var request = new RenderRequest(plan, assets, view, image);
    events.emit(new Event.RenderStarted(request.planId(), request.image(), request.view()));
    return SiteCommand.reportingFailure(
        events,
        () ->
            switch (new Engine(site).render(request)) {
              case RenderOutcome.Rendered rendered -> {
                events.emit(new Event.Rendered(rendered.path()));
                yield ExitCode.FINISHED;
              }
              case RenderOutcome.ViewFailed failed -> {
                events.emit(new Event.ViewFailed(failed.finding()));
                yield ExitCode.FINISHED;
              }
              case RenderOutcome.Refused refused -> {
                events.emit(new Event.Refused(refused.findings()));
                yield ExitCode.REFUSED;
              }
            });
  }
}

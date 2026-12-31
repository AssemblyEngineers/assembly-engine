package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.RenderCamera;
import org.assemblyengine.engine.command.RenderOutcome;
import org.assemblyengine.engine.command.RenderRequest;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// `ae render`: draws one view of a plan of the site as one image kind, from the plan, the stored
/// snapshot it was compiled against and an asset archive, and records the result in the plan's
/// `renders/`. A view that cannot be drawn is a recorded outcome that finishes with exit status 0,
/// not a refusal. It loads no extension code and changes no file outside `renders/`. Four optional
/// options move the camera from the view's own pose into the view's own `camera` slot of
/// `renders/`, so the view's default image is never replaced by a moved one.
@Command(
    name = "render",
    description = "Draws one view of a plan as one image kind into the plan's renders.",
    // The plan comes first; picocli would write it after the options.
    customSynopsis =
        "ae render <plan> --assets <archive> --view <name> --image <kind> [--orbit <degrees>]"
            + " [--tilt <degrees>] [--distance <percent>] [--shift <x,y,z>] [--help]",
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

  @Option(
      names = "--orbit",
      paramLabel = "<degrees>",
      converter = Form.Orbit.class,
      description =
          "Moves the camera around the view's target, clockwise from above: 0 to 359, default 0.")
  int orbit;

  @Option(
      names = "--tilt",
      paramLabel = "<degrees>",
      converter = Form.Tilt.class,
      description = "Raises the camera, or lowers it when negative: -90 to 90, default 0.")
  int tilt;

  @Option(
      names = "--distance",
      paramLabel = "<percent>",
      converter = Form.Distance.class,
      description = "The camera's distance as a percent of the view's own: 1 to 400, default 100.")
  int distance = 100;

  @Option(
      names = "--shift",
      paramLabel = "<x,y,z>",
      converter = Form.Shift.class,
      description = "Moves the camera's target by whole cells: x,y,z, default 0,0,0.")
  Form.Shift.Cells shift = new Form.Shift.Cells(0, 0, 0);

  /// Runs the command and returns how it ended, after emitting the event that says so. The started
  /// event gives the request as the command line gave it.
  @Override
  public ExitCode run(Path site, EventSink events) {
    var camera = new RenderCamera(orbit, tilt, distance, shift.x(), shift.y(), shift.z());
    var request = new RenderRequest(plan, assets, view, image, camera);
    events.emit(new Event.RenderStarted(request.planId(), request.image(), request.view()));
    return WorldCommand.run(
        site,
        events,
        layout ->
            switch (new Engine(layout).render(request)) {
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

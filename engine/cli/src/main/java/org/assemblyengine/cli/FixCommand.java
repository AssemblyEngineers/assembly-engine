package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import picocli.CommandLine.Command;

/// `ae fix`: applies the fixes the finding catalog marks mechanical across the site's own files, in
/// passes until one applies none, then writes every design file whose canonical form differs from
/// its bytes. It refuses, writing nothing, when any file has a syntax finding or the lock and its
/// components cannot be loaded, and it leaves a locked library's files alone. Kits are for `ae fmt`
/// to format.
@Command(
    name = "fix",
    // The line the command list of `ae` shows. The help of this command starts with its usage line,
    // so the header is not written there ([Ae] leaves it out).
    header =
        "Applies the mechanical fixes of the world's findings, then writes every design file of the"
            + " world in canonical form. ae fmt formats kits.",
    description =
        "Applies the fixes the finding catalog marks mechanical, then writes every design file of"
            + " the world in canonical form. ae fmt formats kits. Findings without such a fix are not"
            + " shown. ae validate shows them.",
    preprocessor = ArgumentOrder.Arguments.class)
final class FixCommand implements SiteCommand, ArgumentOrder.DashWordIsAnOption {
  /// Runs the command and returns how it ended, after emitting the event that says so. Progress
  /// goes out as each file is read, and nothing is written until the last pass has run, so a
  /// refusal leaves the whole site as it was.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.explainFindings();
    events.emit(new Event.FixStarted());
    return WorldCommand.run(
        site,
        events,
        layout ->
            SiteCommand.finish(
                events,
                new Engine(layout)
                    .fix(
                        (done, total) -> events.emit(new Event.Progress(done, total)),
                        events::capture),
                fixed -> new Event.FixFinished(fixed.files(), fixed.rewritten(), fixed.fixed())));
  }
}

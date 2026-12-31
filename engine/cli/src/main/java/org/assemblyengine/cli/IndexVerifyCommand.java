package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import picocli.CommandLine.Command;

/// `ae index verify`: answers whether the site's ownership index agrees with its contract, and
/// refuses on a negative answer. It completes a change a stop left half made first, under the index
/// lock, and reads no plan, sends no request and loads no extension code.
@Command(
    name = "verify",
    description = "Verifies that the world's ownership index agrees with its contract.",
    preprocessor = ArgumentOrder.Arguments.class)
final class IndexVerifyCommand implements SiteCommand {
  @Override
  public ExitCode run(Path site, EventSink events) {
    return WorldCommand.run(
        site,
        events,
        layout -> {
          events.emit(new Event.VerifyStarted());
          return SiteCommand.finish(
              events,
              new Engine(layout).verifyIndex(),
              verified ->
                  new Event.Verified(verified.files(), verified.receipt(), verified.records()));
        });
  }
}

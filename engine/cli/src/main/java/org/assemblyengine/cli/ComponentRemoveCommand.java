package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.Engine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/// `ae component remove`: removes components from the world's lock, each with the library that came
/// with it. It writes the lock and nothing else, contacts no host, and loads no extension code.
@Command(
    name = "remove",
    description = "Removes components from the world's lock and deletes no files.",
    // Written like the synopsis of `ae component add`, which picocli has no form for.
    customSynopsis = "ae component remove <id> [<id> ...] [--help]",
    preprocessor = ArgumentOrder.RemoveArguments.class)
final class ComponentRemoveCommand implements SiteCommand {
  @Parameters(
      index = "0..*",
      arity = "1..*",
      paramLabel = "<id>",
      converter = Form.ComponentId.class,
      hidden = true)
  List<String> ids;

  /// Removes the components and returns how the run ended, after emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.emit(new Event.ComponentRemovalStarted(ids));
    return WorldCommand.run(
        site,
        events,
        layout ->
            SiteCommand.finish(
                events, Engine.removeComponents(layout, ids), Event.ComponentsGone::new));
  }
}

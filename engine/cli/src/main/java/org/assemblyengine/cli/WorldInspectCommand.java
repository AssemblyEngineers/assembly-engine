package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.engine.WorldInspection;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// The Studio handshake has a single JSON reply independent of the event stream.
@Command(
    name = "inspect",
    description = "Read the world identity and report whether it can be opened.",
    preprocessor = ArgumentOrder.Arguments.class)
final class WorldInspectCommand implements SiteCommand {
  @Option(names = Ae.JSON, description = "Write one canonical JSON object.", required = true)
  private boolean json;

  @Override
  public ExitCode run(Path root, EventSink events) {
    if (!json) return ExitCode.USAGE;
    events.output().writeBytes(CanonicalJson.write(WorldInspection.inspect(root)));
    events.output().print("\n");
    return ExitCode.FINISHED;
  }
}

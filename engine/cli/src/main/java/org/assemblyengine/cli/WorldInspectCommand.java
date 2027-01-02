package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.engine.WorldInspection;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// The verdict on a world. The Studio handshake is its single JSON reply, independent of the event
/// stream and about exactly the folder it names. A person is told about the world around them.
@Command(
    name = "inspect",
    description = "Read the world identity and report whether it can be opened.",
    preprocessor = ArgumentOrder.Arguments.class)
final class WorldInspectCommand implements SiteCommand {
  @Option(names = Ae.JSON, description = "Write one canonical JSON object.")
  private boolean json;

  @Override
  public ExitCode run(Path root, EventSink events) {
    var out = events.output();
    if (json || events.rendering() == Rendering.JSON) {
      out.writeBytes(CanonicalJson.write(WorldInspection.inspect(root)));
      out.print("\n");
    } else {
      out.print(
          WorldInspection.inspectEnclosing(root)
              .map(WorldInspectionText::of)
              .orElse(EventSink.NO_WORLD));
    }
    return ExitCode.FINISHED;
  }
}

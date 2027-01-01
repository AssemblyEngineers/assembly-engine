package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.UsageCause;
import org.assemblyengine.engine.layout.WorldView.Invalid;
import org.assemblyengine.engine.world.WorldCreation;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// Create in the exact directory selected by the caller, before any world can be discovered.
@Command(
    name = "create",
    description = "Create a world in the current directory.",
    customSynopsis = {
      "ae world create <world> --assembly <name> --dimension <id>",
      "                --min <x,y,z> --max <x,y,z> [--json] [--help]"
    },
    preprocessor = ArgumentOrder.Arguments.class)
final class WorldCreateCommand implements SiteCommand {
  @Parameters(
      index = "0",
      paramLabel = "<world>",
      converter = Form.Name.class,
      description = "World name.")
  String world;

  @Option(
      names = "--assembly",
      order = 0,
      required = true,
      paramLabel = "<name>",
      converter = Form.Name.class,
      description = "Assembly name.")
  String assembly;

  @Option(
      names = "--dimension",
      order = 1,
      required = true,
      paramLabel = "<id>",
      description = "Dimension resource ID.")
  String dimension;

  @Option(
      names = "--min",
      order = 2,
      required = true,
      paramLabel = "<x,y,z>",
      converter = Form.CellCorner.class,
      description = "The lowest corner of the box, in cells.")
  BoxQuery.Corner min;

  @Option(
      names = "--max",
      order = 3,
      required = true,
      paramLabel = "<x,y,z>",
      converter = Form.CellCorner.class,
      description = "The highest corner of the box, in cells.")
  BoxQuery.Corner max;

  @Option(names = Ae.JSON, order = 4, description = "Write one canonical JSON object.")
  private boolean json;

  /// Validate the same inputs for usage and execution.
  private WorldCreation request() {
    return new WorldCreation(
        world,
        assembly,
        dimension,
        new Box(new Position(min.x(), min.y(), min.z()), new Position(max.x(), max.y(), max.z())));
  }

  /// Reject an invalid dimension, reserved name or inverted box before touching the directory.
  @Override
  public Optional<Refusal> usage(UsageText.Typed line) {
    try {
      request();
      return Optional.empty();
    } catch (IllegalArgumentException _) {
      return Optional.of(Refusal.of(UsageCause.INVALID_VALUE, refused()));
    }
  }

  /// Names which of the three inputs the request refused.
  private UsageText.Text refused() {
    var ids = new Form.Dimension();
    if (ids.read(dimension).isEmpty()) {
      return UsageText.notAccepted(dimension, "--dimension", ids);
    }
    var names = new Form.AssemblyName();
    return names.read(assembly).isEmpty()
        ? UsageText.notAccepted(assembly, "--assembly", names)
        : UsageText.corners();
  }

  /// Report creation only after the last header has been written.
  @Override
  public ExitCode run(Path root, EventSink events) {
    var output = json ? events.asJson() : events;
    try {
      request().create(root);
    } catch (Invalid invalid) {
      CommandLog.refused(invalid);
      output.worldFailure(invalid.path(), invalid.getMessage());
      return ExitCode.REFUSED;
    } catch (EngineIoException failure) {
      CommandLog.failed(failure);
      output.worldFailure(failure.path(), failure.getMessage());
      return ExitCode.IO;
    } catch (IOException failure) {
      CommandLog.failed(failure);
      output.worldFailure(".", "Could not read the world directory.");
      return ExitCode.IO;
    }
    if (output.rendering() == Rendering.JSON) {
      output
          .output()
          .writeBytes(
              CanonicalJson.write(
                  new JsonObject(
                      Map.of(
                          "world", new JsonString(world), "assembly", new JsonString(assembly)))));
      output.output().print("\n");
    } else {
      output
          .output()
          .print(
              "Created world "
                  + world
                  + ". Put designs in "
                  + assembly
                  + "/, then run ae plan --assembly "
                  + assembly
                  + " --snapshot <hash> --registry <hash>.\n");
    }
    return ExitCode.FINISHED;
  }
}

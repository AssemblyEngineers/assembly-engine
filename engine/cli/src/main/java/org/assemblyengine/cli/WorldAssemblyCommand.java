package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.engine.command.AssemblyConfirmation;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.UsageCause;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.world.WorldAssemblyChange;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

/// Both commands address the given root directly, including when it already has several assemblies.
abstract sealed class WorldAssemblyCommand implements SiteCommand
    permits WorldAssemblyCommand.Add, WorldAssemblyCommand.Drop {
  private static final String MODE =
      "Run in the world root with either --preview or --confirm <fingerprint>.";

  @Option(
      names = "--assembly",
      required = true,
      paramLabel = "<name>",
      converter = Form.AssemblyName.class,
      description = "Assembly name.")
  private String assembly = "";

  @Mixin private WorldConversionCommand.Choice choice = new WorldConversionCommand.Choice();

  @Option(names = Ae.JSON, description = "Write one canonical JSON object.")
  private boolean json;

  @Override
  public Optional<Refusal> usage(UsageText.Typed line) {
    return choice.usage(line);
  }

  @Override
  public final ExitCode run(Path root, EventSink events) {
    var output = json ? events.asJson() : events;
    var status = SiteCommand.reportingFailure(output, () -> report(root, output));
    CommandLog.assemblyChangeEnded(status.status());
    return status;
  }

  /// The engine supplies both renderings of the same checked comparison. Never log its contents.
  private ExitCode report(Path root, EventSink output) throws EngineIoException {
    WorldAssemblyChange result;
    try {
      result = change(root, assembly, new AssemblyConfirmation(choice.confirmation()), output);
    } catch (WorldView.Invalid invalid) {
      output.worldFailure(invalid.path(), invalid.getMessage());
      return ExitCode.REFUSED;
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(".", "checking or changing the world", failure);
    }
    var out = output.output();
    if (output.rendering() == Rendering.JSON) {
      out.writeBytes(CanonicalJson.write(result.data()));
    } else {
      out.print(result.text());
    }
    out.print("\n");
    return result.refused() ? ExitCode.REFUSED : ExitCode.FINISHED;
  }

  abstract WorldAssemblyChange change(
      Path root, String assembly, AssemblyConfirmation confirmation, EventSink output)
      throws IOException;

  /// Bind the new assembly's dimension and inclusive bounds before requesting its comparison.
  @Command(
      name = "add-assembly",
      description = {"Add an assembly and enable shared cells on the first addition.", MODE},
      preprocessor = ArgumentOrder.Arguments.class)
  static final class Add extends WorldAssemblyCommand {
    @Option(
        names = "--dimension",
        required = true,
        paramLabel = "<id>",
        converter = Form.Dimension.class,
        description = "Dimension resource ID.")
    private String dimension = "";

    @Option(
        names = "--min",
        required = true,
        paramLabel = "<x,y,z>",
        converter = Form.CellCorner.class,
        description = "The lowest corner of the box, in cells.")
    private BoxQuery.Corner min;

    @Option(
        names = "--max",
        required = true,
        paramLabel = "<x,y,z>",
        converter = Form.CellCorner.class,
        description = "The highest corner of the box, in cells.")
    private BoxQuery.Corner max;

    private Box bounds() {
      return new Box(
          new Position(min.x(), min.y(), min.z()), new Position(max.x(), max.y(), max.z()));
    }

    @Override
    public Optional<Refusal> usage(UsageText.Typed line) {
      try {
        bounds();
      } catch (IllegalArgumentException _) {
        return Optional.of(Refusal.of(UsageCause.INVALID_VALUE, UsageText.corners()));
      }
      return super.usage(line);
    }

    @Override
    WorldAssemblyChange change(
        Path root, String assembly, AssemblyConfirmation confirmation, EventSink output)
        throws IOException {
      return WorldAssemblyChange.add(
          root,
          assembly,
          dimension,
          bounds(),
          confirmation,
          WorldConversionCommand.counter(output.error()));
    }
  }

  /// Remove only the protections left by an assembly that is no longer present.
  @Command(
      name = "drop-protections",
      description = {"Remove the protections of an absent assembly.", MODE},
      preprocessor = ArgumentOrder.Arguments.class)
  static final class Drop extends WorldAssemblyCommand {
    @Override
    WorldAssemblyChange change(
        Path root, String assembly, AssemblyConfirmation confirmation, EventSink output)
        throws IOException {
      return WorldAssemblyChange.drop(root, assembly, confirmation);
    }
  }
}

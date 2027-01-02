package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.EditorInputs;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae validate`: checks the designs of an assembly with what is at hand, and says what it could
/// not check. It writes nothing, so it can run between any two edits.
@Command(
    name = "validate",
    description = {
      "Checks the designs of an assembly, and says what it could not check.",
      "A stored snapshot and registry dump let it check more. It reaches no server and writes"
          + " nothing."
    },
    preprocessor = ArgumentOrder.Arguments.class)
final class ValidateCommand implements SiteCommand {
  @Option(
      names = "--assembly",
      order = 0,
      paramLabel = "<name>",
      converter = Form.Name.class,
      description = "The assembly to check. The world's own when left out.")
  @Nullable String assembly;

  @Option(
      names = "--snapshot",
      order = 1,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored snapshot: its digest or a prefix of it.")
  @Nullable DigestPrefix snapshot;

  @Option(
      names = "--registry",
      order = 2,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored registry dump: its digest or a prefix of it.")
  @Nullable DigestPrefix registry;

  @Override
  public ExitCode run(Path site, EventSink events) {
    events.explainFindings();
    return WorldCommand.run(site, events, layout -> validate(layout, events));
  }

  /// Compiles the designs as an editor does, which goes on without the stored files a plan needs.
  private ExitCode validate(WorldLayout layout, EventSink events) throws EngineIoException {
    if (assembly != null && !layout.assembly().equals(assembly)) {
      events.unknownAssembly(layout, assembly);
      return ExitCode.REFUSED;
    }
    events.emit(new Event.ValidateStarted(layout.assembly()));
    var inputs = new EditorInputs(Optional.ofNullable(snapshot), Optional.ofNullable(registry));
    var result = new Engine(layout).compileForEditor(inputs, Map.of());
    events.capture(result);
    var validation = Validation.of(layout.assembly(), result);
    events.emit(new Event.Validated(validation));
    return validation.valid() ? ExitCode.FINISHED : ExitCode.REFUSED;
  }
}

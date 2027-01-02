package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.world.IndexDrift;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// Retire one assembly's drift under the world lock, keeping evidence in an acceptance file.
@Command(
    name = "accept-drift",
    description =
        "Retires one assembly's drifted records against a snapshot. Shared cells stay intact."
            + " There is no undo.",
    preprocessor = ArgumentOrder.Arguments.class)
final class IndexAcceptDriftCommand implements SiteCommand {
  @Option(
      names = "--assembly",
      paramLabel = "<name>",
      converter = Form.Name.class,
      description = "The assembly whose drift to accept. Required when the world has several.")
  String assembly;

  @Option(
      names = "--snapshot",
      required = true,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored snapshot: its digest or a prefix of it.")
  DigestPrefix snapshot;

  /// Runs the acceptance against the stored snapshot the prefix names and returns how it ended,
  /// after emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.emit(new Event.AcceptStarted(snapshot, Optional.ofNullable(assembly)));
    return WorldCommand.runSettlement(site, events, world -> accept(world, events));
  }

  /// Refuse an ambiguous selection before the world lock can create any files.
  private ExitCode accept(WorldView world, EventSink events) throws EngineIoException {
    var names = IndexDrift.assemblies(world);
    if (assembly == null && names.size() > 1) {
      var commands =
          names.stream()
              .map(name ->
                  "ae index accept-drift --assembly " + name + " --snapshot " + snapshot.digits())
              .toList();
      events.emit(new Event.DriftChoice("Choose an assembly.", commands));
      return ExitCode.REFUSED;
    }
    if (assembly != null && !names.contains(assembly)) {
      events.emit(
          new Event.DriftChoice(
              "Unknown assembly "
                  + assembly
                  + ". Available assemblies: "
                  + String.join(", ", names)
                  + ".",
              List.of()));
      return ExitCode.REFUSED;
    }
    var selected = assembly == null ? world : select(world);
    return switch (IndexDrift.accept(selected, snapshot)) {
      case Outcome.Refused<DriftAccepted> refused -> {
        events.emit(new Event.Refused(refused.findings()));
        yield ExitCode.REFUSED;
      }
      case Outcome.Done<DriftAccepted>(var accepted) -> {
        events.emit(new Event.Accepted(accepted));
        yield accepted.blocked().isEmpty() ? ExitCode.FINISHED : ExitCode.REFUSED;
      }
    };
  }

  /// Select from the discovered root, even when invoked inside a sibling assembly.
  private WorldView select(WorldView world) throws EngineIoException {
    try {
      var selected = WorldLayout.discoverAssembly(world.root(), assembly);
      if (!selected.assembly().equals(assembly)
          || !selected.world().equals(world.world())
          || !IndexDrift.assemblies(selected).equals(IndexDrift.assemblies(world))) {
        throw new IOException("The world changed. Reopen it before accepting drift.");
      }
      return selected;
    } catch (IOException failure) {
      throw new EngineIoException("world.ae", "selecting the assembly", failure);
    }
  }
}

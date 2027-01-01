package org.assemblyengine.cli;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.KitHeights;
import org.assemblyengine.engine.core.UsageCause;
import org.assemblyengine.engine.layout.WorldView;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// Reads the written heights and, with a selected registry dump, resolves the available tops.
@Command(
    name = "heights",
    description = "Shows the heights offered by a kit and optionally the nearest stack.",
    customSynopsis = {
      "ae kit heights <path> [--registry <hash>]",
      "                      [--role <name> --height <number>] [--help]"
    },
    preprocessor = ArgumentOrder.Arguments.class)
final class KitHeightsCommand implements SiteCommand, ArgumentOrder.OptionsTogether {
  @Parameters(
      arity = "1",
      paramLabel = "<path>",
      converter = Form.KitPath.class,
      description = "The kit's path relative to the project.")
  String path;

  @Option(
      names = "--registry",
      order = 0,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored registry dump, by digest or prefix.")
  DigestPrefix registry;

  @Option(
      names = "--role",
      order = 1,
      paramLabel = "<name>",
      description = "The role to query with --height.")
  String role;

  @Option(
      names = "--height",
      order = 2,
      paramLabel = "<number>",
      description = "The positive height to request with --role.")
  String height;

  @Override
  public List<String> together() {
    return List.of("--role", "--height");
  }

  @Override
  public Optional<Refusal> usage(UsageText.Typed line) {
    if ((role == null) == (height == null)) {
      return Optional.empty();
    }
    String left = role == null ? "--role <name>" : "--height <number>";
    return Optional.of(
        Refusal.of(
            UsageCause.INVALID_VALUE,
            UsageText.needs(
                line.command(), List.of(UsageText.code(left)), List.of(line.with(List.of(left))))));
  }

  @Override
  public ExitCode run(Path site, EventSink events) {
    events.emit(new Event.HeightsStarted(path));
    var request = Optional.ofNullable(role).map(name -> new KitHeights.Request(name, height));
    var query =
        new KitHeights.Query(path, Optional.empty(), Optional.ofNullable(registry), request);
    try {
      if (hasWorldHeader(site)) {
        return WorldCommand.run(
            site,
            events,
            layout ->
                SiteCommand.finish(
                    events, new Engine(layout).kitHeights(query), Event.HeightsAnswered::new));
      }
    } catch (WorldView.Invalid interrupted) {
      events.worldFailure(interrupted);
      return ExitCode.REFUSED;
    }
    return SiteCommand.reportingFailure(
        events,
        () ->
            SiteCommand.finish(
                events, new Engine(site).kitHeights(query), Event.HeightsAnswered::new));
  }

  /// During conversion or undo the header can be absent even while the enclosing root is fenced.
  private static boolean hasWorldHeader(Path directory) throws WorldView.Invalid {
    for (Path parent = directory.toAbsolutePath(); parent != null; parent = parent.getParent()) {
      WorldLayout.checkFence(parent);
      if (Files.exists(parent.resolve("world.ae"), LinkOption.NOFOLLOW_LINKS)) return true;
    }
    return false;
  }
}

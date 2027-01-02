package org.assemblyengine.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.AuthoringParts;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.ComponentSource;
import picocli.CommandLine.Command;
import picocli.CommandLine.IModelTransformer;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// `ae component add`: adds a component of a signed index, and the components it requires, to the
/// site's lock, or adds jars from disk. It reads and writes the site's `ae.lock` and its jars and
/// nothing else of the site, contacts only the host the distribution file names, and loads no
/// extension code.
@Command(
    name = "add",
    description = "Adds components and their requirements to the world's lock.",
    // The id comes first and the usage has two forms; picocli would write one and wrap it wrongly.
    // Wrapped, so that no line of the help is wider than the 80 columns it wraps at.
    customSynopsis = {
      "ae component add <id> [<id> ...] --distribution <file>",
      "                        [--version <version>] [--replace] [--help]",
      "       ae component add --file <jar> [--file <jar> ...] [--replace] [--help]"
    },
    modelTransformer = ComponentAddCommand.Layout.class,
    preprocessor = ArgumentOrder.AddArguments.class)
final class ComponentAddCommand implements SiteCommand {
  // `--distribution <file>` is 21 characters; picocli puts the description of a longer option on
  // the line after it.
  private static final int LONGEST_OPTION = 21;

  /// Widens the column of the options so that every option of the command has its description on
  /// its own line.
  static final class Layout implements IModelTransformer {
    @Override
    public CommandSpec transform(CommandSpec spec) {
      spec.usageMessage().longOptionsMaxWidth(LONGEST_OPTION);
      return spec;
    }
  }

  // How long a request waits for a byte of the host's answer.
  private Duration readTimeout = Engine.COMPONENT_READ_TIMEOUT;

  /// Has a request wait this long for a byte of the host's answer instead of the standard time, for
  /// a caller that cannot wait that long for a host that never answers.
  void readTimeout(Duration timeout) {
    readTimeout = timeout;
  }

  @Parameters(
      index = "0..*",
      arity = "0..*",
      paramLabel = "<id>",
      converter = Form.ComponentId.class,
      hidden = true)
  List<String> ids;

  @Option(
      names = "--distribution",
      paramLabel = "<file>",
      description =
          "The distribution file: where the index is hosted and the public keys that sign it.")
  String distribution;

  @Option(
      names = "--version",
      paramLabel = "<version>",
      converter = Form.ComponentVersion.class,
      description =
          "Pin one id to MAJOR.MINOR.PATCH. Otherwise prefer the highest compatible releases.")
  String version;

  @Option(
      names = "--file",
      // One value after each `--file`, so the next option is never read as a jar.
      arity = "1",
      paramLabel = "<jar>",
      description =
          "Add this jar from disk, with no index and no signature. Given once for each jar.")
  List<String> files;

  @Option(
      names = "--replace",
      description =
          "Allow new pins for the named ids or supplied jars. Include all components that must move together.")
  boolean replace;

  /// Runs the command for the component or the jars and returns how it ended, after emitting the
  /// event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    ComponentSource source =
        ids == null || ids.isEmpty()
            ? new ComponentSource.Files(files, replace)
            : new ComponentSource.Index(ids, Optional.ofNullable(version), distribution, replace);
    events.emit(
        source instanceof ComponentSource.Index index
            ? new Event.ComponentStarted(index.id())
            : new Event.ComponentFilesStarted(files));
    return WorldCommand.run(
        site,
        events,
        layout ->
            SiteCommand.finish(
                events,
                new Engine(layout).addComponents(source, readTimeout, AuthoringParts::levelRefusal),
                Event.ComponentsMet::new));
  }
}

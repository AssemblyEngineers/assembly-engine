package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.AssetsRequest;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae assets build`: merges the client jar of a game version, the mod jars of a folder and the
/// resource packs it is given into one asset archive, which `ae render` reads. It reads only those
/// files, fetches nothing, runs no code of them, and writes only the archive. A source it cannot
/// use refuses the run with a finding for each; a source the system refuses to read, or an archive
/// that cannot be written, fails it.
@Command(
    name = "build",
    description = {
      "Builds the asset archive that renders and scene tiles read.",
      "It reads only files you give, and fetches nothing."
    },
    // The usage breaks before the options that may be left out; picocli would fill the first line.
    customSynopsis = {
      "ae assets build --game <version> --client <jar> --out <file>",
      "                       [--mods <folder>] [--pack <zip>]... [--help]"
    },
    preprocessor = ArgumentOrder.ValuesAsRead.class)
final class AssetsBuildCommand implements SiteCommand {
  /// The optional folder of mods.
  record ModsInput(Optional<String> folder) {}

  ModsInput mods = new ModsInput(Optional.empty());

  @Option(
      names = "--game",
      order = 0,
      required = true,
      paramLabel = "<version>",
      converter = Form.GameVersion.class,
      description = "The game version the client jar is of, such as 1.20.1.")
  String game;

  @Option(
      names = "--client",
      order = 1,
      required = true,
      paramLabel = "<jar>",
      converter = Form.NonEmpty.class,
      description = "The client jar of that version, from your own copy of the game.")
  String client;

  @Option(
      names = "--out",
      order = 2,
      required = true,
      paramLabel = "<file>",
      converter = Form.NonEmpty.class,
      description = "The archive to write. A file already there is replaced.")
  String out;

  // The option is a setter method, and the JVM does not list a class's methods in the order they
  // are declared, so `order` fixes where it stands in the usage line and the option list.
  /// Receives the folder when the option is present.
  @Option(
      names = "--mods",
      order = 3,
      paramLabel = "<folder>",
      converter = Form.NonEmpty.class,
      description = "A folder whose .jar files are read as mods, in the order of their names.")
  void mods(String folder) {
    mods = new ModsInput(Optional.of(folder));
  }

  @Option(
      names = "--pack",
      order = 4,
      paramLabel = "<zip>",
      converter = Form.NonEmpty.class,
      description = "A resource pack. A pack given later wins over an earlier one.")
  List<String> packs = new ArrayList<>();

  /// Runs the command and returns how it ended, after emitting the event that says so. Progress
  /// goes out after each source is read, and the archive is written last.
  @Override
  public ExitCode run(Path site, EventSink events) {
    var request = new AssetsRequest(game, client, mods.folder(), packs, out);
    events.emit(new Event.AssetsStarted(game, out));
    return SiteCommand.reportingFailure(
        events,
        () ->
            SiteCommand.finish(
                events,
                new Engine(site)
                    .buildAssets(
                        request, (done, total) -> events.emit(new Event.Progress(done, total))),
                built -> new Event.Built(built.entries(), built.path(), built.sha256())));
  }
}

package org.assemblyengine.engine.sync;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Reading;

/// Finds a server in the `servers.json` a command line names, which every command that reaches a
/// server does. The server the command line or a receipt names must list the site directory among
/// its `sites`, so that a command sends no request to a named server that serves other sites only.
public final class ServersFile {
  private ServersFile() {}

  /// The selected server and every server the file names.
  ///
  /// @param server the selected server
  /// @param servers every server the file names, by name and in code point order, the selected one
  ///   among them
  public record Selected(Servers.Server server, Map<String, Servers.Server> servers) {
    /// Copies the servers, keeping their code point order of names so that nothing iterates them in
    /// hash order.
    public Selected {
      servers = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(servers));
    }
  }

  /// Reads `servers.json`, given as the command line names it and read relative to the site, and
  /// finds the server in it. A server whose `sites` does not list the site directory is refused, as
  /// one that cannot be used for the site, and the command sends it no request.
  public static Outcome<Selected> find(Path site, String serversFile, String serverName)
      throws EngineIoException {
    Reading<Servers.Accepted> outcome;
    try {
      outcome = Servers.read(serversFile, Files.readAllBytes(site.resolve(serversFile)));
    } catch (NoSuchFileException e) {
      throw new EngineIoException(
          serversFile, "reading the file", e, EngineIoException.Setup.SERVERS_FILE);
    } catch (IOException e) {
      throw new EngineIoException(serversFile, "reading the file", e);
    }

    return switch (outcome) {
      case Reading.Refused<Servers.Accepted>(var refused) ->
          refusal(
              new Finding.Plain(
                  Code.SERVERS_FILE,
                  refused.cause(),
                  new Place.WholeFile(serversFile),
                  "",
                  refused.reason()));
      case Reading.Accepted<Servers.Accepted> accepted ->
          select(accepted.value(), site, serversFile, serverName);
    };
  }

  /// Whether the `servers.json` in the site directory names a server that [#find] would select for
  /// the site. A file that is missing, unreadable or refused names none.
  public static boolean hasServer(Path site) throws IOException {
    Path file = site.resolve("servers.json");
    return Files.isRegularFile(file)
        && Files.isReadable(file)
        && Servers.read(Files.readAllBytes(file))
            instanceof Reading.Accepted<Servers.Accepted> accepted
        && accepted.value().servers().values().stream().anyMatch(server -> server.serves(site));
  }

  /// Finds the server among the accepted ones: a name the file lacks is unknown, and a server that
  /// does not list the site is refused as one the site is not listed for.
  private static Outcome<Selected> select(
      Servers.Accepted servers, Path site, String serversFile, String serverName) {
    Servers.Server server = servers.servers().get(serverName);
    Place place = new Place.WholeFile(serversFile);
    if (server == null) {
      return refusal(new Finding.Named(Code.UNKNOWN_SERVER, Cause.UNKNOWN, place, serverName));
    }

    if (!server.serves(site)) {
      return refusal(
          new Finding.Named(Code.UNKNOWN_SERVER, Cause.SITE_NOT_LISTED, place, serverName));
    }

    return new Outcome.Done<>(new Selected(server, servers.servers()));
  }

  private static Outcome<Selected> refusal(Finding finding) {
    return new Outcome.Refused<>(List.of(finding));
  }
}

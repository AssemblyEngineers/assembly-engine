package org.assemblyengine.engine.sync;

import java.nio.file.Path;
import org.assemblyengine.engine.command.ServerInfo;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.sync.protocol.Info;

/// Asks a server of `servers.json` for its info and gives what `ae info` prints of it. It reads
/// `servers.json` and refuses a server as a fetch does, sends the one request `GET /v1/info`, and
/// reads the answer as a fetch reads the answer to the same request before it asks for anything
/// else. It stores nothing and takes no lock.
public final class ServerInfoReader {
  private ServerInfoReader() {}

  /// Reads the info of the server `serverName` of `servers.json`, which is given as the command
  /// line names it and read relative to the site, or gives the finding that refuses it.
  public static Outcome<ServerInfo> read(Path site, String serversFile, String serverName)
      throws EngineIoException {
    return switch (ServersFile.find(site, serversFile, serverName)) {
      case Outcome.Refused<ServersFile.Selected> refused -> refused.refusedAs();
      case Outcome.Done<ServersFile.Selected> selected ->
          ModProtocol.info(selected.value().server()).map(ServerInfoReader::printed);
    };
  }

  /// What `ae info` prints of an info: the game, the mod, the protocol and the dimensions.
  private static ServerInfo printed(Info info) {
    return new ServerInfo(
        info.game(),
        info.mod(),
        info.protocol(),
        info.dimensions().stream()
            .map(d -> new ServerInfo.Dimension(d.id(), d.minY(), d.height()))
            .toList());
  }
}

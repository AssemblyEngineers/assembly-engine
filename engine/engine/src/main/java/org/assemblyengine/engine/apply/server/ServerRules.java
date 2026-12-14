package org.assemblyengine.engine.apply.server;

import java.util.Map;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.store.Servers;

/// What apply, rollback and fidelity sampling share about the servers they talk to: how long a
/// request stays acceptable, and the refusal of a sandbox that is really a live server. It lives
/// apart from the applier so that rollback and the check, which never load component code, do not
/// reach apply's sampling of the block packs even in the class graph.
public final class ServerRules {
  /// The number of ticks after a server's last reported tick that a request stays acceptable for.
  public static final long EXPIRY_TICKS = 600;

  private ServerRules() {}

  /// Whether the sandbox has the port of a server that `servers.json` does not mark as a sandbox. A
  /// server entry holds no host and the client reaches every server at 127.0.0.1, so an equal port
  /// is the same server, and a sandbox apply would write a live world without the live gate. Apply
  /// and rollback both refuse it.
  public static boolean sharesPortWithLiveServer(
      Servers.Server sandbox, Map<String, Servers.Server> servers) {
    return servers.values().stream()
        .anyMatch(server -> !server.sandbox() && server.port() == sandbox.port());
  }

  /// A refusal about the server named `server` in `servers.json`.
  public static Finding serverFinding(String server, Cause cause) {
    return new Finding.Named(Code.APPLY_SERVER, cause, Place.NONE, server);
  }
}

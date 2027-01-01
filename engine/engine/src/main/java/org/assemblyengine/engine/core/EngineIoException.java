package org.assemblyengine.engine.core;

import java.io.IOException;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// An I/O failure while reading or writing a file, or reaching a server, with the path or address
/// it happened at. It is checked, so it reaches the command line with its path and cause intact,
/// and it is an exception, unlike a refusal, because the input was fine and the machine failed. The
/// message names what was being done and the kind of failure, never the system's own wording, which
/// varies with the platform and the locale.
public final class EngineIoException extends IOException {
  private static final long serialVersionUID = 1L;

  private final String path;
  private final @Nullable Setup missing;

  /// What a person sets up before a command can reach a server. The message and the path alone do
  /// not tell a server of `servers.json` from a host that components are downloaded from.
  public enum Setup {
    /// The `servers.json` the command line names.
    SERVERS_FILE,
    /// A server with the sync mod, listening at the port `servers.json` gives.
    SYNC_SERVER
  }

  /// Wraps a failure at a path as the command line names it or relative to the site, where `.` is
  /// the site directory itself, or at the address of a server without its query.
  public EngineIoException(String path, String action, IOException cause) {
    super(action + " failed: " + cause.getClass().getSimpleName(), cause);
    this.path = path;
    this.missing = null;
  }

  /// Wraps a failure that happened because something is not set up yet, and says what.
  public EngineIoException(String path, String action, IOException cause, Setup missing) {
    super(action + " failed: " + cause.getClass().getSimpleName(), cause);
    this.path = path;
    this.missing = missing;
  }

  /// What has to be set up before the command can work, empty for every other failure.
  public Optional<Setup> missing() {
    return Optional.ofNullable(missing);
  }

  /// The path or address the failure happened at.
  public String path() {
    return path;
  }
}

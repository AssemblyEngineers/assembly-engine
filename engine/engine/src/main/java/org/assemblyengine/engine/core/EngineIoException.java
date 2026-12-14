package org.assemblyengine.engine.core;

import java.io.IOException;

/// An I/O failure while reading or writing a file, or reaching a server, with the path or address
/// it happened at. It is checked, so it reaches the command line with its path and cause intact,
/// and it is an exception, unlike a refusal, because the input was fine and the machine failed. The
/// message names what was being done and the kind of failure, never the system's own wording, which
/// varies with the platform and the locale.
public final class EngineIoException extends IOException {
  private static final long serialVersionUID = 1L;

  private final String path;

  /// Wraps a failure at a path as the command line names it or relative to the site, where `.` is
  /// the site directory itself, or at the address of a server without its query.
  public EngineIoException(String path, String action, IOException cause) {
    super(action + " failed: " + cause.getClass().getSimpleName(), cause);
    this.path = path;
  }

  /// The path or address the failure happened at.
  public String path() {
    return path;
  }
}

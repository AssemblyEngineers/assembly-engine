package org.assemblyengine.serve;

import java.io.IOException;

/// Starts the child processes of `ae serve`. A child reads its pipe from the front on its standard
/// input and writes it on its standard output, and what it writes on standard error goes to the
/// front's standard error.
@FunctionalInterface
public interface Launcher {
  /// What a child process does.
  enum Role {
    /// Loads the locked components and compiles.
    COMPILE,
    /// Runs the tools and solvers of the components' authoring modules.
    WORKER
  }

  /// Starts a child process of the role in the site's directory.
  Process start(Role role) throws IOException;
}

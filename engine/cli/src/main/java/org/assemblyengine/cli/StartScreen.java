package org.assemblyengine.cli;

import java.io.InputStream;
import org.assemblyengine.engine.WorldStart;

/// What `ae` prints with nothing after it: whether there is a world here, and the command that
/// comes next.
final class StartScreen {
  /// Where a person reads the first steps with `ae`.
  static final String FIRST_STEPS = "https://assemblyengine.org/";

  // The commands start at one column, two after the longest label.
  private static final int LABEL_WIDTH = 18;

  private StartScreen() {}

  /// Writes the screen on standard error, since a line with no command is a usage error.
  static void print(WorldStart start, Ae.Output output) {
    var err = output.err();
    switch (start) {
      case WorldStart.None _ -> {
        err.print("There is no world in this folder.\n\n");
        err.print(row("Create one:", "ae world create --help"));
      }
      case WorldStart.Refused refused -> {
        err.print("There is a world here that `ae` cannot open.\n");
        new EventSink(Rendering.TEXT, InputStream.nullInputStream(), output.out(), err)
            .worldFailure(refused.reason());
        err.print("\n");
      }
      case WorldStart.Opened world -> {
        err.print(
            "This is the world `"
                + world.world()
                + "`, with the assembly `"
                + world.assembly()
                + "`.\n\n");
        err.print(nextStep(world));
      }
    }
    err.print(row("All commands:", "ae --help"));
    err.print(row("First steps:", FIRST_STEPS));
  }

  /// A server matters only until both files it gives are stored, since a plan reads nothing else.
  private static String nextStep(WorldStart.Opened world) {
    if (!world.snapshot()) return fetch("Fetch a snapshot:", "snapshot");
    if (!world.registry()) return fetch("Fetch registry:", "registry");
    return row("Make a plan:", "ae plan --assembly " + world.assembly() + " --help");
  }

  /// A servers file can be anywhere on the machine, so nothing here knows whether there is one.
  /// Whoever has none yet is told where to start.
  private static String fetch(String label, String what) {
    return row(label, "ae fetch " + what + " --servers ../servers.json --help")
        + row("Connect a server:", ServerSetup.guide())
        + row("", "(if you have no servers file yet)");
  }

  private static String row(String label, String value) {
    return label + " ".repeat(LABEL_WIDTH - label.length()) + value + "\n";
  }
}

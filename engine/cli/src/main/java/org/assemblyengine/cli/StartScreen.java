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
    if (!world.server() && !(world.snapshot() && world.registry())) {
      return row("Connect a server:", FIRST_STEPS);
    }
    if (!world.snapshot()) return row("Fetch a snapshot:", "ae fetch snapshot --help");
    if (!world.registry()) return row("Fetch registry:", "ae fetch registry --help");
    return row("Make a plan:", "ae plan --assembly " + world.assembly() + " --help");
  }

  private static String row(String label, String value) {
    return label + " ".repeat(LABEL_WIDTH - label.length()) + value + "\n";
  }
}

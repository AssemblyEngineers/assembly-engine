package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;

/// Pins the color choice of help: styled only on a terminal with `NO_COLOR` unset or empty, plain
/// otherwise. The choice is a function of the two facts only `Main` can see, so each arm is checked
/// on its own, and a child JVM with its standard output piped checks that `Main` reaches the plain
/// arm.
class MainTest {
  @TempDir Path site;

  @Test
  void helpIsStyledOnlyOnATerminalWithNoColorUnsetOrEmpty() {
    assertEquals(Ansi.ON, Main.helpColor(Main.OutputDestination.TERMINAL, null));
    assertEquals(Ansi.ON, Main.helpColor(Main.OutputDestination.TERMINAL, ""));
    assertEquals(Ansi.OFF, Main.helpColor(Main.OutputDestination.TERMINAL, "1"));
    assertEquals(Ansi.OFF, Main.helpColor(Main.OutputDestination.TERMINAL, "0"));
    assertEquals(Ansi.OFF, Main.helpColor(Main.OutputDestination.OTHER, null));
    assertEquals(Ansi.OFF, Main.helpColor(Main.OutputDestination.OTHER, ""));
    assertEquals(Ansi.OFF, Main.helpColor(Main.OutputDestination.OTHER, "1"));
  }

  @Test
  void helpOnPipedStandardOutputIsPlain() throws IOException, InterruptedException {
    var plain = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of("--help"),
            site,
            new PrintStream(plain, true, StandardCharsets.UTF_8),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    assertEquals(0, status);

    var command =
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp",
            System.getProperty("java.class.path"),
            Main.class.getName(),
            "--help");
    var builder = new ProcessBuilder(command).directory(site.toFile()).redirectErrorStream(true);
    // Unset, so that only the output being no terminal makes the help plain.
    builder.environment().remove("NO_COLOR");
    Process process = builder.start();
    String printed = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

    assertEquals(0, process.waitFor(), printed);
    assertFalse(printed.contains("\u001b"), printed);
    assertEquals(plain.toString(StandardCharsets.UTF_8), printed);
  }
}

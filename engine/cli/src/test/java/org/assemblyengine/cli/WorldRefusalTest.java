package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what a person reads when a command finds no world, or a world without the assembly it was
/// given, beside the event a program reads for the same refusal.
class WorldRefusalTest {
  private static final String HASH = "0".repeat(64);
  private static final List<String> STORED = List.of("--snapshot", HASH, "--registry", HASH);
  private static final String CREATE =
      "world create hall --assembly bay --dimension minecraft:overworld --min 0,0,0 --max 1,1,1";

  @TempDir Path folder;

  /// What one run printed, and how it ended.
  private record Result(int status, String out, String err) {}

  @Test
  void aCommandOutsideAWorldNamesTheOneThatMakesIt() {
    String text =
        "There is no world in this folder or above it. Go to the folder of your world, or start"
            + " one with `ae world create`.\n";
    String event =
        "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"No enclosing world"
            + " header.\",\"path\":\"world.ae\"}}\n";

    assertRefused(stored("plan --assembly bay"), text, event);
    assertRefused(stored("solve e1 --assembly bay --component a.b --solver s"), text, event);
    String started = "{\"command\":\"fmt\",\"event\":\"started\",\"mode\":\"rewrite\"}\n";
    assertRefused(words("fmt"), text, started + event);
  }

  @Test
  void anUnknownAssemblyIsToldWhichOneTheWorldHas() {
    assertEquals(ExitCode.FINISHED.status(), run(words(CREATE)).status());
    String text = "The world `hall` has no assembly `bar`. Its assembly is `bay`.\n";
    String event =
        "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"The world has no assembly"
            + " named bar.\",\"path\":\"world.ae\"}}\n";

    assertRefused(stored("plan --assembly bar"), text, event);
    assertRefused(stored("solve e1 --assembly bar --component a.b --solver s"), text, event);
  }

  private static List<String> words(String line) {
    return List.of(line.split(" "));
  }

  private static List<String> stored(String line) {
    var longer = new ArrayList<>(words(line));
    longer.addAll(STORED);
    return longer;
  }

  private void assertRefused(List<String> line, String text, String event) {
    int refused = ExitCode.REFUSED.status();
    assertEquals(new Result(refused, "", text), run(line), line::toString);
    var json = new ArrayList<>(line);
    json.addFirst("--json");
    assertEquals(new Result(refused, event, ""), run(json), line::toString);
  }

  private Result run(List<String> line) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            line,
            folder,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Result(
        status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }
}

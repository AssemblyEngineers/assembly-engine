package org.assemblyengine.cli;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import picocli.CommandLine.Help.Ansi;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// The operations on a synthetic world, each run in the calling thread the way a person or an
/// editor runs `ae`. A run that does not succeed fails, so that a count or a time is never that of
/// a refusal.
final class ScalingRun {
  private static final ObjectMapper JSON = new ObjectMapper();

  private ScalingRun() {}

  static void plan(ScalingWorld.Site site) {
    ae(site, List.of("plan"), site.selectors(), new byte[0]);
  }

  /// Solves every element that needs it and gives the offers to review.
  static JsonNode solve(ScalingWorld.Site site) {
    return ae(site, List.of("solve", "--stale"), site.selectors(), new byte[0])
        .getLast()
        .path("review");
  }

  /// Checks the offers and installs what they stage, as an editor does when a person accepts them.
  static void accept(ScalingWorld.Site site, JsonNode offers) throws IOException {
    var request = JSON.createObjectNode();
    request.putObject("open");
    request.set("offers", offers);
    var selectors = List.of("--snapshot", site.snapshot(), "--registry", site.registry());
    ae(site, List.of("check-solve"), selectors, JSON.writeValueAsBytes(request));
    for (JsonNode offer : offers) {
      for (JsonNode change : offer.path("edit").path("documentChanges")) {
        install(change);
      }
    }
  }

  /// Moves a node from the middle of the grid one block east, which leaves it and the nodes east
  /// and south of it to solve again.
  static void move(ScalingWorld.Site site, int elements) throws IOException {
    int columns = ScalingWorld.COLUMNS;
    int rows = Math.ceilDiv(elements, columns);
    int moved = Math.max(0, rows / 2 - 1) * columns + 4;
    if (moved + columns >= elements) {
      throw new IllegalArgumentException("a grid to move in needs two rows");
    }
    Path design = site.root().resolve(ScalingWorld.ASSEMBLY + "/design.ae");
    String text = Files.readString(design);
    for (String head : List.of("pin p" + moved + " {\n  x = ", "node n" + moved + " {\n  x = ")) {
      int from = text.indexOf(head) + head.length();
      int to = text.indexOf('\n', from);
      int x = Integer.parseInt(text.substring(from, to));
      text = text.substring(0, from) + (x + 1) + text.substring(to);
    }
    Files.writeString(design, text);
  }

  private static void install(JsonNode change) throws IOException {
    String kind = change.path("kind").stringValue();
    if (kind.equals("solveGuard")) return;
    if (!kind.equals("solvedFile") && !kind.equals("solutionBindings")) {
      throw new IllegalStateException(
          "an offer asks for a change this client cannot make: " + kind);
    }
    Path target = Path.of(URI.create(change.path("newUri").stringValue()));
    Files.createDirectories(target.getParent());
    Files.copy(
        Path.of(URI.create(change.path("oldUri").stringValue())),
        target,
        StandardCopyOption.REPLACE_EXISTING);
  }

  private static List<JsonNode> ae(
      ScalingWorld.Site site, List<String> command, List<String> selectors, byte[] input) {
    var arguments = new ArrayList<>(List.of("--json"));
    arguments.addAll(command);
    arguments.addAll(selectors);
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            arguments,
            site.root(),
            new ByteArrayInputStream(input),
            new Ae.Output(
                new PrintStream(out, true, UTF_8), new PrintStream(err, true, UTF_8), Ansi.OFF));
    String printed = out.toString(UTF_8);
    if (status != 0) {
      throw new AssertionError(
          String.join(" ", command)
              + " ended with "
              + status
              + "\n"
              + printed
              + err.toString(UTF_8));
    }
    return printed.lines().map(JSON::readTree).toList();
  }
}

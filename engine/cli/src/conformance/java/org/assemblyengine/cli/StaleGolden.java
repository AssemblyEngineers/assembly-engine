package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

/// The saved transcripts describe ordinary jobs. Check the world-only proof separately and compare
/// the complete remaining transcript, including the original solution fingerprints.
final class StaleGolden {
  private static final ObjectMapper JSON = new ObjectMapper();

  private StaleGolden() {}

  /// Expand only the names and paths used by the fixture's command and finding formats.
  static String world(StaleCase c, String text, String snapshot) throws IOException {
    String result =
        text.replace(".ae/jobs/", ".ae-world/jobs/")
            .replace("file:///site/design.ae", "file:///site/bay/design.ae")
            .replace("file:///site/data/", "file:///site/bay/data/")
            .replace("at design.ae:", "at bay/design.ae:")
            .replace("\"path\":\"design.ae\"", "\"path\":\"bay/design.ae\"");
    for (String line : c.plan()) {
      String name = line.split(" ", -1)[2];
      String qualified = "bay." + name;
      result =
          result
              .replace("\"element\":\"" + name + "\"", "\"element\":\"" + qualified + "\"")
              .replace("\"name\":\"" + name + "\"", "\"name\":\"" + qualified + "\"")
              .replace("solved: " + name + ",", "solved: " + qualified + ",")
              .replace("stopped: " + name + ",", "stopped: " + qualified + ",")
              .replace("ae solve " + name + " ", "ae solve " + qualified + " ")
              .replace("Solve " + name + " with", "Solve " + qualified + " with")
              .replace("for " + name + ".", "for " + qualified + ".")
              .replace("for " + name + ",", "for " + qualified + ",")
              .replace(", " + name + ".", ", " + qualified + ".")
              .replace("for " + name + " ", "for " + qualified + " ")
              .replace(name + " cannot be lowered", qualified + " cannot be lowered");
    }
    for (String finding : c.findings()) {
      if (!finding.startsWith("AE8029 cycle ")) continue;
      String names = finding.substring("AE8029 cycle ".length());
      result =
          result.replace(
              "\"name\":\"" + names + "\"",
              "\"name\":\"bay." + names.replace(", ", ", bay.") + "\"");
    }
    for (String line : Files.readAllLines(c.directory().resolve("events.jsonl"))) {
      var event = JSON.readTree(line);
      if (!event.path("event").asString().equals("job")) continue;
      var job =
          new JsonObject(
              Map.of(
                  "component", new JsonString(event.path("component").asString()),
                  "element", new JsonString("bay." + event.path("element").asString()),
                  "solver", new JsonString(event.path("solver").asString()),
                  "snapshot", new JsonString(snapshot),
                  "serve", new JsonInteger(1)));
      result = result.replace(event.path("job").asString(), Fingerprint.of(job).digits());
    }
    return result;
  }

  /// The independent client already checked both new operations and approval of the whole set.
  static String project(Path site, String actual) throws IOException {
    var lines = new StringBuilder();
    for (String line : actual.lines().toList()) {
      var event = JSON.readTree(line);
      for (var result : event.path("review")) {
        String directory = ".ae-world/jobs/" + result.path("job").asString() + "/";
        var files = (ArrayNode) result.path("files");
        for (String name : List.of("bindings.json", "evidence.json")) {
          assertEquals(directory + name, files.remove(0).asString());
          assertTrue(Files.isRegularFile(site.resolve(directory + name)));
        }
        var changes = (ArrayNode) result.path("edit").path("documentChanges");
        assertEquals("solveGuard", changes.remove(changes.size() - 1).path("kind").asString());
        assertEquals(
            "solutionBindings", changes.remove(changes.size() - 1).path("kind").asString());
      }
      lines.append(event).append('\n');
    }
    return lines.toString();
  }
}

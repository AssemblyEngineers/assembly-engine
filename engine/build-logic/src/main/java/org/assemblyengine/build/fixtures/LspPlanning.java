package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Runs the existing read-only planner in an isolated fixture site and reads its finding events.
final class LspPlanning {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final String classpath;

  LspPlanning(String classpath) {
    this.classpath = classpath;
  }

  /// Plans effective source bytes without contacting a world or starting a language server.
  JsonNode plan(Path site) throws IOException {
    if (!Files.exists(site.resolve("site.ae"))) return missingOriginal(site);
    String snapshot = selector(site.resolve(".ae/snapshots"));
    String registry = selector(site.resolve(".ae/registry"));
    FixtureWorld.stage(site);
    Path output = site.resolve("planner.stdout");
    Path errors = site.resolve("planner.stderr");
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var command =
        List.of(
            java,
            "-cp",
            classpath,
            "org.assemblyengine.cli.Main",
            "--json",
            "plan",
            "--assembly",
            "bay",
            "--snapshot",
            snapshot,
            "--registry",
            registry);

    Process process =
        new ProcessBuilder(command)
            .directory(site.toFile())
            .redirectOutput(output.toFile())
            .redirectError(errors.toFile())
            .start();
    await(process);
    if (process.exitValue() > 1) {
      throw new IOException(
          "planner exited "
              + process.exitValue()
              + ": "
              + Files.readString(errors, StandardCharsets.UTF_8)
              + Files.readString(output, StandardCharsets.UTF_8));
    }

    JsonNode result = null;
    String plan = "";
    for (String line : Files.readAllLines(output, StandardCharsets.UTF_8)) {
      JsonNode event = JSON.readTree(line);
      if (event.has("findings")) {
        result = originalFindings(event.path("findings"));
        plan = event.path("path").asString("");
      }
    }
    if (result == null) {
      throw new IOException(
          "planner produced no finding event: " + Files.readString(output, StandardCharsets.UTF_8));
    }
    var outputValue = JSON.createObjectNode();
    outputValue.set("findings", result);
    outputValue.set("lowered", lower(site, snapshot, registry));
    outputValue.putArray("downgraded");
    if (!plan.isEmpty()) {
      Path downgrades = site.resolve(plan).resolve("downgrades.json");
      if (Files.isRegularFile(downgrades)) {
        outputValue.set(
            "downgraded", JSON.readTree(Files.readAllBytes(downgrades)).path("entries"));
        for (JsonNode entry : outputValue.path("downgraded")) {
          ((ObjectNode) entry)
              .put("element", FixtureWorld.localElement(entry.path("element").asString()));
        }
      }
    }
    return outputValue;
  }

  /// The checker reads the historical transcript. Only typed element identities and places change
  /// across that boundary, never extension names or member names.
  static JsonNode originalFindings(JsonNode findings) throws IOException {
    for (JsonNode finding : findings) {
      ObjectNode row = (ObjectNode) finding;
      if (row.has("path")) row.put("path", FixtureWorld.originalPlace(row.path("path").asString()));
      if (FixtureWorld.ELEMENT_CODES.contains(row.path("code").asString())) {
        String name = row.path("name").asString("");
        String local = FixtureWorld.localElement(name);
        String message = row.path("message").asString();
        int offset = message.indexOf(name);
        if (offset < 0) throw new IOException("Finding message omits " + name);
        row.put("name", local);
        row.put(
            "message",
            message.substring(0, offset) + local + message.substring(offset + name.length()));
      }
    }
    return findings;
  }

  /// The original missing-header case cannot open a world. Check its original binding failure
  /// directly, including the catalog message and absence of a source position.
  private JsonNode missingOriginal(Path site) throws IOException {
    Path output = site.resolve("binding.stdout");
    var process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                classpath,
                "org.assemblyengine.engine.plan.LspOracle",
                site.toString())
            .redirectOutput(output.toFile())
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    await(process);
    if (process.exitValue() != 0) throw new IOException("Original binding oracle failed");
    var result = JSON.createObjectNode();
    result.putArray("findings").add(JSON.readTree(Files.readAllBytes(output)));
    result.putObject("lowered").put("_bound", false);
    result.putArray("downgraded");
    return result;
  }

  /// Reads each element's lowering before composition from the engine's test runner.
  private ObjectNode lower(Path site, String snapshot, String registry) throws IOException {
    Path output = site.resolve("lowering.stdout");
    Path errors = site.resolve("lowering.stderr");
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var command =
        List.of(
            java,
            "-cp",
            classpath,
            "org.assemblyengine.engine.plan.LspOracle",
            site.toString(),
            snapshot,
            registry);
    Process process =
        new ProcessBuilder(command)
            .directory(site.toFile())
            .redirectOutput(output.toFile())
            .redirectError(errors.toFile())
            .start();
    await(process);
    if (process.exitValue() != 0) {
      throw new IOException(
          "lowering oracle exited "
              + process.exitValue()
              + ": "
              + Files.readString(errors, StandardCharsets.UTF_8));
    }
    ObjectNode elements = JSON.createObjectNode();
    List<String> lines = Files.readAllLines(output, StandardCharsets.UTF_8);
    if (lines.isEmpty()
        || !List.of("B", "U").contains(lines.getFirst())
        || lines.getFirst().equals("U") && lines.size() != 1) {
      throw new IOException("lowering oracle did not report its binding status");
    }
    elements.put("_bound", lines.getFirst().equals("B"));
    for (String line : lines.subList(1, lines.size())) {
      String[] fields = line.split("\\t", -1);
      if (fields.length == 3 && fields[0].equals("E")) {
        ObjectNode element = elements.putObject(fields[1]);
        element.put("lowered", Boolean.parseBoolean(fields[2]));
        element.putArray("cells");
      } else if (fields.length == 7 && fields[0].equals("C") && elements.has(fields[1])) {
        ObjectNode cell = ((ObjectNode) elements.path(fields[1])).withArray("cells").addObject();
        cell.putArray("at")
            .add(Long.parseLong(fields[2]))
            .add(Long.parseLong(fields[3]))
            .add(Long.parseLong(fields[4]));
        cell.put("role", fields[5]);
        if (!fields[6].isEmpty()) {
          cell.put("block", fields[6]);
        }
      } else {
        throw new IOException("invalid lowering oracle output: " + line);
      }
    }
    return elements;
  }

  /// Requires one stored file so fixture selector resolution has no accidental ambiguity.
  private static String selector(Path directory) throws IOException {
    try (Stream<Path> files = Files.list(directory)) {
      List<Path> stored =
          files
              .filter(p -> p.getFileName().toString().endsWith(".json"))
              .sorted(Comparator.comparing(Path::toString))
              .toList();
      if (stored.size() != 1) {
        throw new IOException("expected one stored selector in " + directory);
      }
      return stored.getFirst().getFileName().toString().replace(".json", "");
    }
  }

  /// Bounds a broken planner process and preserves interruption as a build failure.
  private static void await(Process process) throws IOException {
    try {
      if (!process.waitFor(60, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        throw new IOException("fixture planner timed out");
      }
    } catch (InterruptedException e) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new IOException("fixture planner interrupted", e);
    }
  }
}

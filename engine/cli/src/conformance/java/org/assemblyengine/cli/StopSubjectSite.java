package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.lsp.StandaloneCapture;
import org.assemblyengine.serve.ToolBinding;
import tools.jackson.databind.JsonNode;

/// Adapts the stop corpus to a locked component, saved designs and executable solver controls.
record StopSubjectSite(Path root) {
  static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  static final String COMPONENT = "fixture.stopsubjects";
  private static final String ELEMENT_LIST = "peers";
  static final String SNAPSHOT = "4c3c582c31ddd8eeb58d32e26e09d9151478c98a83e5f7f1b69e8be1dac251ae";
  static final String REGISTRY = "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";

  /// Gives one isolated site with the design values from the corpus's captured binding.
  static StopSubjectSite install(Path path, JsonNode bindings) throws IOException {
    Path root = Files.createDirectory(path).toRealPath();
    installComponent(root);
    installStored(root);
    Files.writeString(
        root.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [9, 9, 9] }
          uses = ["fixture.stopsubjects"]
        }
        """,
        StandardCharsets.UTF_8);

    var site = new StopSubjectSite(root);
    site.design(bindings);
    return site;
  }

  /// Packages the separately loaded engine and authoring entry classes at their declared levels.
  private static void installComponent(Path root) throws IOException {
    String descriptor =
        """
        {"id":"fixture.stopsubjects","api":"0.5.15","entry":"fixture.stopsubjects.engine.Entry",
         "requires":[],"exports":[],"authoring":{"api":"0.2.1",
         "entry":"fixture.stopsubjects.authoring.Entry","exports":[]}}
        """;
    byte[] nested = FixtureZip.write(List.of(entry("fixture/stopsubjects/authoring/Entry.class")));
    byte[] jar =
        FixtureZip.write(
            List.of(
                entry("fixture/stopsubjects/engine/Entry.class"),
                new FixtureZip.Entry(
                    "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(nested)),
                new FixtureZip.Entry(
                    "component.json",
                    new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8)))));
    Fingerprint print = Fingerprint.of(jar);

    Path jars = Files.createDirectories(root.resolve(".ae/components"));
    Files.write(jars.resolve(print.digits() + ".jar"), jar);
    Files.write(
        root.resolve("ae.lock"),
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "components", new JsonObject(Map.of(COMPONENT, new JsonString(print.text()))),
                    "libraries", new JsonObject(Map.of())))));
  }

  private static FixtureZip.Entry entry(String path) throws IOException {
    try (var input =
        Objects.requireNonNull(StopSubjectSite.class.getResourceAsStream("/" + path))) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }

  /// Reuses the stored registry and snapshot independently pinned by the solve admission cases.
  private static void installStored(Path root) throws IOException {
    Path snapshots = Files.createDirectories(root.resolve(".ae/snapshots"));
    Path registries = Files.createDirectories(root.resolve(".ae/registry"));
    Files.copy(
        FIXTURES.resolve("tiled-snapshots/pool/snapshots/" + SNAPSHOT + ".json"),
        snapshots.resolve(SNAPSHOT + ".json"));
    Files.copy(
        FIXTURES.resolve(
            "snapshot-store/registry-vanilla-physics/.ae/registry/" + REGISTRY + ".json"),
        registries.resolve(REGISTRY + ".json"));
  }

  /// Writes one element per file so the live request selects the same setting regardless of layout.
  void design(JsonNode bindings) throws IOException {
    for (var element : bindings.properties()) {
      var value = element.getValue();
      String source =
          value.path("kind").asString()
              + " "
              + element.getKey()
              + " "
              + designValue(value.path("members"))
              + "\n";
      Files.writeString(root.resolve(element.getKey() + ".ae"), source, StandardCharsets.UTF_8);
    }
  }

  /// Spells the fixture's arrays, fields, strings and integers as design values.
  private static String designValue(JsonNode value) {
    return designValue(value, false);
  }

  // The strings under an element list member are element names, which a design writes as words.
  private static String designValue(JsonNode value, boolean words) {
    if (value.isObject()) {
      return value.properties().stream()
          .map(field ->
              field.getKey()
                  + " = "
                  + designValue(field.getValue(), field.getKey().equals(ELEMENT_LIST)))
          .collect(Collectors.joining(" ", "{ ", " }"));
    }
    if (value.isArray()) {
      return value
          .valueStream()
          .map(item -> designValue(item, words))
          .collect(Collectors.joining(", ", "[", "]"));
    }
    return words && value.isString() ? value.asString() : value.toString();
  }

  /// Reads the engine's actual captured element values and kind declarations.
  ToolBinding binding() throws InterruptedException, ExecutionException {
    var inputs =
        new EditorInputs(
            Optional.of(new DigestPrefix(SNAPSHOT)), Optional.of(new DigestPrefix(REGISTRY)));
    var capture = StandaloneCapture.compile(root, inputs);
    assertTrue(
        capture.result().findings().stream()
            .allMatch(finding -> finding.standing() == Finding.Standing.WARNING),
        capture.result().findings().toString());
    return ToolBinding.read(capture.checkpoint().orElseThrow());
  }

  /// Whether the fixture returns now or waits for the client to publish a new binding.
  enum Release {
    IMMEDIATE,
    AFTER_REBIND
  }

  /// Gives the isolated component the requested outcome, stops, diagnostics and store writes.
  void solve(
      String member,
      String summary,
      JsonNode stops,
      JsonNode diagnostics,
      JsonNode stage,
      Release release)
      throws IOException {
    try (var output = new DataOutputStream(Files.newOutputStream(root.resolve("solver-stops")))) {
      output.writeUTF(member);
      output.writeUTF(summary);
      output.writeInt(stops.size());
      for (JsonNode stop : stops) writeStop(output, stop);
      output.writeInt(diagnostics.size());
      for (JsonNode path : diagnostics) output.writeUTF(path.asString());

      var stores =
          stage
              .valueStream()
              .map(JsonNode::asString)
              .filter(path -> path.startsWith("stores/"))
              .toList();
      output.writeInt(stores.size());
      for (String path : stores) output.writeUTF(path.substring("stores/".length()));
      output.writeBoolean(release == Release.AFTER_REBIND);
    }
  }

  /// Writes the constructor operands without giving the component access to the JSON library.
  private static void writeStop(DataOutputStream output, JsonNode stop) throws IOException {
    output.writeUTF(stop.path("reason").asString());
    for (JsonNode coordinate : stop.path("box").path("min"))
      output.writeLong(coordinate.longValue());
    for (JsonNode coordinate : stop.path("box").path("max"))
      output.writeLong(coordinate.longValue());

    JsonNode subject = stop.path("subject");
    output.writeBoolean(!subject.isMissingNode());
    if (subject.isMissingNode()) return;
    output.writeUTF(subject.path("element").asString());
    output.writeUTF(subject.path("member").asString());
    output.writeBoolean(subject.has("row"));
    if (!subject.has("row")) return;

    output.writeInt(subject.path("row").intValue());
    output.writeBoolean(subject.has("field"));
    if (subject.has("field")) output.writeUTF(subject.path("field").asString());
  }

  void release() throws IOException {
    Files.createFile(root.resolve("solver-stops-release"));
  }
}

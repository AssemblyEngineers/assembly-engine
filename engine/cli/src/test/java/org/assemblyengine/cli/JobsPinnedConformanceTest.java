package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Holds one solver generation across a replacement compile and transferred checkpoint.
class JobsPinnedConformanceTest {
  private static final int PRESERVE_TRAILING_FIELDS = -1;
  private static final int FIRST_FIELD_INDEX = 0;
  private static final int HEADER_FIELD_COUNT = 3;
  private static final int SECOND_FIELD_INDEX = 1;
  private static final int THIRD_FIELD_INDEX = 2;
  private static final int START = 1;
  private static final int RESULT = 2;
  private static final int DISCARD = 3;
  private static final int REPLAY_START = 4;
  private static final int REPLAY_RESULT = 5;
  private static final int VALUE_START = 0;
  private static final String REGISTRY =
      "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  private static final String MODE_PROPERTY = "assembly.generationMode";
  @TempDir Path site;

  @Test
  void pinnedGenerationSurvivesReplacementAndTransfer() throws Exception {
    var scenario = readScenario();
    var transport = TransportJobSite.install(site, WorkerListFixtures.Variant.GENERATION);
    installRegistry();
    JsonObject first = capture(scenario.original());
    JsonObject transferred = TransportJobSite.transfer(first);
    assertTrue(WorkerSolve.capture(transferred).isPresent());

    String prior = System.setProperty(MODE_PROPERTY, "pinned");
    try {
      String jobId = solveAcrossReplacement(transport, transferred, scenario);
      JsonObject replayed = TransportJobSite.transfer(first);
      try (var replay = transport.worker(transport.retained(replayed), "inspect", "rail")) {
        assertEquals(jobId, replay.id(), "the transferred binding preserves the job identity");
        replay.start(REPLAY_START);
        replay.awaitIdle();
        assertEquals(List.of(jobId), replay.registered());
        checkPinnedResult(replay, REPLAY_RESULT, replayed, scenario.summary());
      }
    } finally {
      if (prior == null) System.clearProperty(MODE_PROPERTY);
      else System.setProperty(MODE_PROPERTY, prior);
    }
  }

  /// The solver takes the first box it is given, which would be the allowing protection's if the
  /// compile's `allows` did not reach the job.
  @Test
  void aSolverOfAnAllowedElementIsNotGivenTheProtectionThatAllowsIt() throws Exception {
    var generation = generation("a");
    generation.put("bounds", value("[[0,0,0],[3,1,1]]"));
    var transport = TransportJobSite.install(site, WorkerListFixtures.Variant.GENERATION);
    installRegistry();
    // By name, "bore" comes before the "guard" that the generation writes.
    Files.writeString(
        site.resolve("bore.ae"),
        "protection bore { box = { min = [2, 0, 0] max = [3, 1, 1] } allows = [rail] }\n");
    JsonObject checkpoint = TransportJobSite.transfer(capture(generation));

    String prior = System.setProperty(MODE_PROPERTY, "pinned");
    try (var job = transport.worker(transport.retained(checkpoint), "inspect", "rail")) {
      job.start(START);
      job.awaitIdle();
      checkPinnedResult(job, RESULT, checkpoint, expected(generation));
    } finally {
      if (prior == null) System.clearProperty(MODE_PROPERTY);
      else System.setProperty(MODE_PROPERTY, prior);
    }

    var recorded =
        (JsonObject) ((ReadResult.Accepted) CanonicalJson.readValue(context(checkpoint))).value();
    assertEquals(generation.get("protections"), recorded.members().get("protections"));
  }

  /// Both solves must report the original generation even after the replacement is bound.
  private record PinnedCase(
      Map<String, JsonValue> original, Map<String, JsonValue> replacement, String summary) {}

  private PinnedCase readScenario() throws IOException {
    String[] fields =
        Files.readString(TransportJobSite.FIXTURES.resolve("pinned-generation/case.txt"))
            .trim()
            .split("\\|", PRESERVE_TRAILING_FIELDS);
    assertEquals(
        List.of("generation", "a", "b"),
        List.of(fields).subList(FIRST_FIELD_INDEX, HEADER_FIELD_COUNT));
    var original = generation(fields[SECOND_FIELD_INDEX]);
    var replacement = generation(fields[THIRD_FIELD_INDEX]);
    assertEquals(
        fields[3],
        List.of(
                "own",
                "named",
                "own_data",
                "named_data",
                "setting",
                "bounds",
                "protections",
                "world")
            .stream()
            .map(key -> new String(CanonicalJson.write(original.get(key)), StandardCharsets.UTF_8))
            .collect(Collectors.joining(",")));
    return new PinnedCase(original, replacement, expected(original));
  }

  private void installRegistry() throws IOException {
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "snapshot-store",
            "registry-vanilla-physics",
            ".ae",
            "registry",
            REGISTRY + ".json"),
        Files.createDirectories(site.resolve(".ae/registry")).resolve(REGISTRY + ".json"));
  }

  private String solveAcrossReplacement(
      TransportJobSite transport, JsonObject transferred, PinnedCase scenario) throws Exception {
    try (var job = transport.worker(transport.retained(transferred), "inspect", "rail");
        var hold = new GenerationHold(site)) {
      job.start(START);
      hold.awaitCallback();
      assertEquals(List.of(job.id()), job.registered());
      JsonObject replacement = capture(scenario.replacement());
      assertTrue(WorkerSolve.capture(replacement).isPresent());
      assertFalse(
          TransportJobSite.snapshot(transferred).equals(TransportJobSite.snapshot(replacement)));
      assertFalse(Arrays.equals(context(transferred), context(replacement)));
      hold.release();
      job.awaitIdle();
      checkPinnedResult(job, RESULT, transferred, scenario.summary());
      job.request(DISCARD, "discard");
      assertTrue(Files.notExists(jobDirectory(job.id())));
      return job.id();
    }
  }

  private void checkPinnedResult(
      TransportJobSite.Job job, long request, JsonObject checkpoint, String summary)
      throws IOException {
    job.request(request, "result");
    var result = job.response(request);
    assertEquals(new JsonString("done"), result.members().get("outcome"));
    assertEquals(
        new JsonString(summary),
        ((JsonObject) result.members().get("report")).members().get("summary"));
    assertArrayEquals(
        Engine.solvedEnvelope(context(checkpoint), new byte[] {1, 2, 3}),
        Files.readAllBytes(jobDirectory(job.id()).resolve("solution")));
  }

  private Path jobDirectory(String job) {
    return site.resolve(".ae/jobs").resolve(job);
  }

  private JsonObject capture(Map<String, JsonValue> generation) throws Exception {
    return WorkerListFixtures.checkpoint(site, install(generation, REGISTRY));
  }

  private static Map<String, JsonValue> generation(String name) throws IOException {
    var values = new TreeMap<String, JsonValue>();
    for (String line :
        Files.readAllLines(TransportJobSite.FIXTURES.resolve("base/" + name + ".generation"))) {
      int split = line.indexOf('=');
      values.put(line.substring(VALUE_START, split), value(line.substring(split + 1)));
    }
    return values;
  }

  private static JsonValue value(String json) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(json.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  private EditorInputs install(Map<String, JsonValue> generation, String registry)
      throws Exception {
    var own = (JsonObject) generation.get("own");
    var named = (JsonObject) generation.get("named");
    var bounds = (JsonArray) generation.get("bounds");
    String max = position((JsonArray) bounds.elements().getLast());
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = ["
            + max
            + "] } uses = [\"fixture.transport\"] }");
    Files.writeString(
        site.resolve("track.ae"),
        "transport rail { width = "
            + number(own, "width")
            + " raw = \"own.bin\" target = bridge dependency = bridge }\ntransport bridge { length = "
            + number(named, "length")
            + " raw = \"named.bin\" }\n");
    Files.writeString(
        site.resolve("settings.ae"),
        "settings transport_settings { limit = "
            + ((JsonInteger) generation.get("setting")).value()
            + " }\n");
    var protections = (JsonArray) generation.get("protections");
    var protection = (JsonArray) protections.elements().getFirst();
    var protectionBounds = (JsonArray) protection.elements().get(SECOND_FIELD_INDEX);
    String protectionMin = position((JsonArray) protectionBounds.elements().getFirst());
    String protectionMax = position((JsonArray) protectionBounds.elements().getLast());
    Files.writeString(
        site.resolve("guard.ae"),
        "protection guard { box = { min = ["
            + protectionMin
            + "] max = ["
            + protectionMax
            + "] } }\n");
    Path data = Files.createDirectories(site.resolve("data"));
    Files.write(
        data.resolve("own.bin"),
        HexFormat.of().parseHex(((JsonString) generation.get("own_data")).value()));
    Files.write(
        data.resolve("named.bin"),
        HexFormat.of().parseHex(((JsonString) generation.get("named_data")).value()));
    var world = (JsonObject) generation.get("world");
    assertEquals("2, 64, -3", position((JsonArray) world.members().get("position")));
    String block = ((JsonString) world.members().get("block")).value();
    String snapshot =
        Files.readString(
                Path.of(
                    System.getProperty("assembly.fixtureRoot"),
                    "tiled-snapshots",
                    "pool",
                    "snapshots",
                    "4c3c582c31ddd8eeb58d32e26e09d9151478c98a83e5f7f1b69e8be1dac251ae.json"))
            .replace("\"min_y\":0", "\"min_y\":64")
            .replace("\"block\":\"minecraft:stone\"", "\"block\":\"" + block + "\"");
    byte[] bytes = snapshot.getBytes(StandardCharsets.UTF_8);
    String digest = Fingerprint.of(bytes).digits();
    Files.write(
        Files.createDirectories(site.resolve(".ae/snapshots")).resolve(digest + ".json"), bytes);
    return new EditorInputs(
        Optional.of(new DigestPrefix(digest)), Optional.of(new DigestPrefix(registry)));
  }

  private static String expected(Map<String, JsonValue> generation) {
    var own = (JsonObject) generation.get("own");
    var named = (JsonObject) generation.get("named");
    String ownDigest =
        Fingerprint.of(
                new JsonObject(
                    Map.of(
                        "members",
                        new JsonObject(
                            Map.of(
                                "width",
                                new JsonString("  width = " + number(own, "width") + "\n"),
                                "target",
                                new JsonString("  target = bridge\n"),
                                "dependency",
                                new JsonString("  dependency = bridge\n"))))))
            .digits();
    byte[] bytes = HexFormat.of().parseHex(((JsonString) generation.get("named_data")).value());
    String namedDigest =
        Fingerprint.of(
                new JsonObject(
                    Map.of(
                        "members",
                        new JsonObject(
                            Map.of(
                                "length",
                                new JsonString("  length = " + number(named, "length") + "\n"))),
                        "data_files",
                        new JsonObject(
                            Map.of("raw", new JsonString(Fingerprint.of(bytes).text()))))))
            .digits();
    String max =
        position((JsonArray) ((JsonArray) generation.get("bounds")).elements().getLast())
            .replace(", ", ",");
    String box = "0,0,0;" + max;
    var protection =
        (JsonArray)
            ((JsonArray) ((JsonArray) generation.get("protections")).elements().getFirst())
                .elements()
                .get(SECOND_FIELD_INDEX);
    String protectedBox =
        position((JsonArray) protection.elements().getFirst()).replace(", ", ",")
            + ";"
            + position((JsonArray) protection.elements().getLast()).replace(", ", ",");
    return ((JsonString) own.members().get("name")).value()
        + ":"
        + number(own, "width")
        + ":"
        + ((JsonString) named.members().get("name")).value()
        + ":"
        + number(named, "length")
        + ":"
        + ((JsonString) generation.get("own_data")).value()
        + ":"
        + ((JsonString) generation.get("named_data")).value()
        + ":"
        + ownDigest
        + ":"
        + namedDigest
        + ":"
        + ((JsonInteger) generation.get("setting")).value()
        + ":"
        + box
        + ":"
        + protectedBox
        + ":"
        + ((JsonString) ((JsonObject) generation.get("world")).members().get("block")).value();
  }

  private static long number(JsonObject object, String name) {
    return ((JsonInteger) object.members().get(name)).value();
  }

  private static byte[] context(JsonObject checkpoint) {
    var pinned = ToolBinding.read(checkpoint);
    var facts = pinned.facts();
    return Engine.solvedContext(
        new EditorResult.SolvedBinding(
            pinned.metadata().orElseThrow(),
            facts.load().orElseThrow().uses(),
            facts.authoring().orElseThrow().constraints().orElseThrow(),
            facts.elements(),
            facts.settings()),
        "rail",
        "answer");
  }

  private static String position(JsonArray array) {
    return ((JsonInteger) array.elements().get(FIRST_FIELD_INDEX)).value()
        + ", "
        + ((JsonInteger) array.elements().get(SECOND_FIELD_INDEX)).value()
        + ", "
        + ((JsonInteger) array.elements().get(THIRD_FIELD_INDEX)).value();
  }
}

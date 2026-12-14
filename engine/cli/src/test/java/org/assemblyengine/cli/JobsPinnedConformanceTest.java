package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EditorInputs;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobRecords;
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
  private static final int PIPE_BUFFER_CAPACITY = 8192;
  private static final int POLL_INTERVAL_MILLIS = 10;
  private static final int INITIAL_GENERATION = 0;
  private static final int FIRST_SEQUENCE = 1;
  private static final int FIRST_SERVE_COUNT = 1;
  private static final int FIRST_JOB_RESPONSE_ID = 2;
  private static final int REPLAY_JOB_RESPONSE_ID = 5;
  private static final int WAIT_SECONDS = 30;
  private static final int VALUE_START = 0;
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "jobs");
  @TempDir Path site;

  @Test
  void pinnedGenerationSurvivesReplacementAndTransfer() throws Exception {
    String[] fields =
        Files.readString(FIXTURES.resolve("pinned-generation/case.txt"))
            .trim()
            .split("\\|", PRESERVE_TRAILING_FIELDS);
    assertEquals(
        List.of("generation", "a", "b"),
        List.of(fields).subList(FIRST_FIELD_INDEX, HEADER_FIELD_COUNT));
    var a = generation(fields[SECOND_FIELD_INDEX]);
    var b = generation(fields[THIRD_FIELD_INDEX]);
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
            .map(key -> new String(CanonicalJson.write(a.get(key)), StandardCharsets.UTF_8))
            .collect(Collectors.joining(",")));
    var mapping =
        new TreeMap<>(WorkerListFixtures.install(site, WorkerListFixtures.Variant.GENERATION));
    mapping.remove("fixture.roads");
    var components = new TreeMap<String, JsonValue>();
    mapping.forEach((name, digest) -> components.put(name, new JsonString(digest)));
    Files.write(
        site.resolve("ae.lock"),
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "components",
                    new JsonObject(components),
                    "libraries",
                    new JsonObject(Map.of())))));
    String registry = "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "snapshot-store",
            "registry-vanilla-physics",
            ".ae",
            "registry",
            registry + ".json"),
        Files.createDirectories(site.resolve(".ae/registry")).resolve(registry + ".json"));
    EditorInputs inputsA = install(a, registry);
    JsonObject first = WorkerListFixtures.checkpoint(site, inputsA);
    JsonObject transferred = object(CanonicalJson.write(first));
    assertTrue(WorkerSolve.capture(transferred).isPresent());
    String snapshot = ((JsonString) transferred.members().get("id")).value();
    var current =
        new Delivery.Current(
            object(
                ("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}")
                    .getBytes(StandardCharsets.UTF_8)),
            List.of());
    var load =
        new Delivery.Load(
            mapping,
            List.of("fixture.transport"),
            java.util.List.of(),
            Optional.of(transferred),
            INITIAL_GENERATION,
            current,
            FIRST_SEQUENCE);
    var retained = new Delivery.Retained(Optional.of(snapshot), false, Optional.of(load));
    String job =
        Fingerprint.of(
                new JsonObject(
                    Map.of(
                        "component",
                        new JsonString("fixture.transport"),
                        "solver",
                        new JsonString("inspect"),
                        "element",
                        new JsonString("rail"),
                        "snapshot",
                        new JsonString(snapshot),
                        "serve",
                        new JsonInteger(FIRST_SERVE_COUNT))))
            .digits();
    Path hold = Files.writeString(site.resolve("generation-hold"), "hold");
    System.setProperty("assembly.generationHold", hold.toString());
    System.setProperty("assembly.generationMode", "pinned");
    var input = new PipedInputStream(PIPE_BUFFER_CAPACITY);
    var front = new PipedOutputStream(input);
    front.write(JobsCapturedConformanceTest.ack(job));
    front.flush();
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(input, output);
    try (front;
        var executor = Executors.newSingleThreadExecutor()) {
      try {
        var jobs = new WorkerJobs(site, new WorkerTools(site, new WorkerLists(site)), executor);
        jobs.handle(
            channel,
            object(
                "{\"id\":1,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"inspect\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"
                    .getBytes(StandardCharsets.UTF_8)),
            retained);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (Files.notExists(site.resolve("generation-waiting")) && System.nanoTime() < deadline)
          Thread.sleep(POLL_INTERVAL_MILLIS);
        assertTrue(Files.exists(site.resolve("generation-waiting")));
        assertEquals(List.of(job), JobRecords.registered(output.toByteArray()));
        EditorInputs inputsB = install(b, registry);
        JsonObject second = WorkerListFixtures.checkpoint(site, inputsB);
        assertTrue(WorkerSolve.capture(second).isPresent());
        assertFalse(first.members().get("id").equals(second.members().get("id")));
        assertFalse(Arrays.equals(context(transferred), context(second)));
        Files.delete(hold);
        executor.submit(() -> {}).get(WAIT_SECONDS, TimeUnit.SECONDS);
        jobs.handle(
            channel,
            object(
                ("{\"id\":2,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}")
                    .getBytes(StandardCharsets.UTF_8)),
            retained);
        var result = JobRecords.response(output.toByteArray(), FIRST_JOB_RESPONSE_ID);
        assertEquals(new JsonString("done"), result.members().get("outcome"));
        assertEquals(
            new JsonString(expected(a)),
            ((JsonObject) result.members().get("report")).members().get("summary"));
        assertArrayEquals(
            Engine.solvedEnvelope(context(transferred), new byte[] {1, 2, 3}),
            Files.readAllBytes(site.resolve(".ae/jobs/" + job + "/solution")));
        jobs.handle(
            channel,
            object(
                ("{\"id\":3,\"method\":\"ae/job/discard\",\"params\":{\"job\":\"" + job + "\"}}")
                    .getBytes(StandardCharsets.UTF_8)),
            retained);
        assertTrue(Files.notExists(site.resolve(".ae/jobs/" + job)));

        JsonObject replayed = object(CanonicalJson.write(first));
        var replayLoad =
            new Delivery.Load(
                mapping,
                List.of("fixture.transport"),
                java.util.List.of(),
                Optional.of(replayed),
                INITIAL_GENERATION,
                current,
                FIRST_SEQUENCE);
        var replayRetained =
            new Delivery.Retained(Optional.of(snapshot), false, Optional.of(replayLoad));
        var replayInput = new PipedInputStream(PIPE_BUFFER_CAPACITY);
        try (var replayFront = new PipedOutputStream(replayInput)) {
          replayFront.write(JobsCapturedConformanceTest.ack(job));
          replayFront.flush();
          var replayOutput = new ByteArrayOutputStream();
          var replayChannel = new ChildChannel(replayInput, replayOutput);
          var replacement =
              new WorkerJobs(site, new WorkerTools(site, new WorkerLists(site)), executor);
          replacement.handle(
              replayChannel,
              object(
                  "{\"id\":4,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"inspect\",\"target\":{\"path\":\"track.ae\",\"start\":{\"line\":0,\"character\":0}}}}"
                      .getBytes(StandardCharsets.UTF_8)),
              replayRetained);
          executor.submit(() -> {}).get(WAIT_SECONDS, TimeUnit.SECONDS);
          assertEquals(List.of(job), JobRecords.registered(replayOutput.toByteArray()));
          replacement.handle(
              replayChannel,
              object(
                  ("{\"id\":5,\"method\":\"ae/job/result\",\"params\":{\"job\":\"" + job + "\"}}")
                      .getBytes(StandardCharsets.UTF_8)),
              replayRetained);
          var replayResult =
              JobRecords.response(replayOutput.toByteArray(), REPLAY_JOB_RESPONSE_ID);
          assertEquals(new JsonString("done"), replayResult.members().get("outcome"));
          assertEquals(
              new JsonString(expected(a)),
              ((JsonObject) replayResult.members().get("report")).members().get("summary"));
          assertArrayEquals(
              Engine.solvedEnvelope(context(replayed), new byte[] {1, 2, 3}),
              Files.readAllBytes(site.resolve(".ae/jobs/" + job + "/solution")));
        }
      } finally {
        Files.deleteIfExists(hold);
      }
    } finally {
      Files.deleteIfExists(hold);
      System.clearProperty("assembly.generationHold");
      System.clearProperty("assembly.generationMode");
    }
  }

  private Map<String, JsonValue> generation(String name) throws Exception {
    var values = new TreeMap<String, JsonValue>();
    for (String line : Files.readAllLines(FIXTURES.resolve("base/" + name + ".generation"))) {
      int split = line.indexOf('=');
      values.put(
          line.substring(VALUE_START, split),
          ((ReadResult.Accepted)
                  CanonicalJson.readValue(
                      line.substring(split + 1).getBytes(StandardCharsets.UTF_8)))
              .value());
    }
    return values;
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

  private static JsonObject object(byte[] bytes) {
    return (JsonObject) ((ReadResult.Accepted) CanonicalJson.readValue(bytes)).value();
  }
}

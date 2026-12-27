package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.tools.FreshSolves;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Checks fresh answers against the saved files and the stale command's actual job list. The
/// deliberately faulty cases require a failing verdict and the names of the missed dependencies.
class FreshSolvesConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String COMPONENT = "fixture.fresh";
  private static final String REGISTRY = PendingSolveSite.REGISTRY;
  private static final List<String> TRACES =
      List.of("a fixture.fresh trace", "b fixture.fresh trace");
  private static final String SPANS =
      """
      trace a { left = 0 right = 4 width = 7 neighbor = b }
      span b { left = 4 right = 8 width = 7 }
      span c { left = 8 right = 12 width = 7 }
      """;

  @TempDir Path temp;

  @TestFactory
  Stream<DynamicTest> cases() throws IOException {
    var file = PendingSolveSite.FIXTURES.resolve("fresh-solves/cases.txt");
    return Files.readAllLines(file).stream()
        .map(line -> line.split("\\|", -1))
        .map(row -> dynamicTest(row[0], () -> check(row)));
  }

  private void check(String[] row) throws Exception {
    String name = row[0];
    Path site = Files.createDirectory(temp.resolve(name)).toRealPath();
    String snapshot = prepare(site);
    List<String> inventory =
        switch (name) {
          case "broad",
              "missing-neighbor",
              "missing-evidence",
              "missing-context",
              "agreeing-reference" ->
              shape(site, snapshot, name);
          case "store-only", "design-only", "staged", "second-member" ->
              effects(site, snapshot, name);
          case "absent",
              "changed-setting",
              "other-setting",
              "redirect-written",
              "redirect-default",
              "redirect-equal",
              "redirect-overrides",
              "unchanged" ->
              settings(site, snapshot, name);
          default -> throw new AssertionError(name);
        };
    var before = CaseFiles.read(site);
    var lines = new ArrayList<String>();
    boolean passed =
        FreshSolves.check(
            site, snapshot, REGISTRY, inventory, FreshSolvesConformanceTest::command, lines::add);
    assertEquals(row[4].equals("-"), passed, lines::toString);
    assertEquals(
        List.of("stale " + row[1], "fresh " + row[2], "reference " + row[3]),
        lines.subList(1, 4),
        lines::toString);
    var misses =
        lines.subList(4, lines.size()).stream()
            .filter(line -> !line.startsWith("store "))
            .map(line -> mismatch(name, before, line))
            .toList();
    assertEquals(row[4].equals("-") ? List.of() : List.of(row[4].split(",", -1)), misses);
    assertEquals(
        name.equals("store-only") ? 2 : 0,
        lines.stream().filter(line -> line.startsWith("store ")).count());
    var after = CaseFiles.read(site);
    assertEquals(before.keySet(), after.keySet());
    for (var key : before.keySet()) {
      assertTrue(java.util.Arrays.equals(before.get(key), after.get(key)), key);
    }
    System.out.println(name + " " + String.join(" | ", lines));
  }

  private static String mismatch(String name, Map<String, byte[]> before, String line) {
    var words = line.split(" ", -1);
    if (name.equals("design-only")) {
      assertEquals("design", words[2], line);
    } else if (name.equals("missing-context")) {
      assertEquals("context", words[3], line);
      assertEquals(Fingerprint.of(before.get("data/solved/a.answer")).text(), words[4], line);
    } else if (name.equals("second-member")) {
      assertEquals("a.note", words[2], line);
      assertEquals("payload", words[3], line);
      assertEquals(Fingerprint.of(new byte[] {1}).text(), words[4], line);
      assertEquals(Fingerprint.of(new byte[] {7}).text(), words[5], line);
    } else {
      assertEquals(words[1] + ".answer", words[2], line);
      assertEquals("payload", words[3], line);
      byte[] file = before.get("data/solved/" + words[2]);
      assertEquals(widthHash(file, name.startsWith("missing-") ? 5 : 17), words[5], line);
      assertEquals(widthHash(file, name.startsWith("missing-") ? 7 : 3), words[4], line);
    }
    return words[1] + ":" + words[0];
  }

  /// An independent expected payload for a new width, holding the trace's own digest fixed.
  private static String widthHash(byte[] file, long width) {
    var saved = Engine.solvedPayload(file, "answer");
    var bytes = ByteBuffer.allocate(saved.remaining()).put(saved);
    bytes.putLong(bytes.capacity() - Long.BYTES, width);
    return Fingerprint.of(bytes.array()).text();
  }

  static String prepare(Path site) throws IOException {
    String snapshot = PendingSolveSite.installStored(site);
    Files.writeString(
        site.resolve("site.ae"),
        """
        site trial {
          language = 1
          uses = ["fixture.fresh"]
          dimension = "minecraft:overworld"
          bounds = { min = [0, 64, 0] max = [15, 79, 15] }
        }
        """);
    return snapshot;
  }

  static List<String> settings(Path site, String snapshot, String name) throws IOException {
    install(site, "Entry", "Entry");
    boolean overrides = name.equals("redirect-overrides");
    Files.writeString(
        site.resolve("traces.ae"),
        overrides ? "trace a { width = 8 }\ntrace b { width = 9 }\n" : "trace a {}\ntrace b {}\n");
    Path settings = site.resolve("style.ae");
    if (!name.equals("redirect-default"))
      Files.writeString(
          settings,
          name.equals("redirect-equal")
              ? "settings style { small = 3 large = 3 }\n"
              : "settings style { small = 3 large = 17 }\n");
    if (name.equals("absent")) return TRACES;
    accept(site, snapshot, List.of("--stale"));
    assertEquals(overrides ? 8 : 3, width(site, "a"));
    assertEquals(overrides ? 8 : 3, width(site, "b"));
    if (name.startsWith("redirect-")) install(site, "Large", "Entry");
    if (name.equals("changed-setting"))
      Files.writeString(settings, "settings style { small = 19 large = 17 }\n");
    if (name.equals("other-setting"))
      Files.writeString(settings, "settings style { small = 3 large = 19 }\n");
    return TRACES;
  }

  private static List<String> shape(Path site, String snapshot, String name) throws IOException {
    boolean faulty = name.equals("missing-neighbor") || name.equals("agreeing-reference");
    install(site, "Entry", faulty ? "Faulty" : "Broad");
    Path design = site.resolve("spans.ae");
    Files.writeString(design, SPANS);
    accept(
        site,
        snapshot,
        faulty ? List.of("a", "--component", COMPONENT, "--solver", "narrow") : List.of("--stale"));
    assertEquals(7, width(site, "a"));
    if (name.equals("missing-evidence") || name.equals("missing-context")) removeObservation(site);
    if (!name.equals("missing-context") && !name.equals("agreeing-reference"))
      Files.writeString(design, SPANS.replace("right = 12 width = 7", "right = 12 width = 5"));
    return List.of(faulty ? "a fixture.fresh narrow fixture.fresh broad" : "a fixture.fresh broad");
  }

  private static List<String> effects(Path site, String snapshot, String name) throws IOException {
    install(site, "Entry", "Effects");
    Path design = site.resolve("traces.ae");
    String original = "trace a { width = 7 }\ntrace b { width = 7 neighbor = a }\n";
    Files.writeString(design, original);
    accept(site, snapshot, List.of("--stale"));
    assertEquals(7, width(site, "a"));
    assertEquals(7, width(site, "b"));
    assertTrue(Files.readString(design).contains("span side"));
    Path store = site.resolve("data/stores/fixture.fresh/shared");
    assertEquals(7, Files.readAllBytes(store)[0]);
    if (name.equals("store-only") || name.equals("staged")) Files.write(store, new byte[] {1});
    if (name.equals("design-only")) Files.writeString(design, original);
    if (name.equals("staged"))
      Files.writeString(
          design,
          Files.readString(design).replace("trace a { width = 7 }", "trace a { width = 5 }"));
    if (name.equals("second-member")) {
      Path note = site.resolve("data/solved/a.note");
      var bytes = Files.readAllBytes(note);
      assertEquals(7, bytes[bytes.length - 1]);
      bytes[bytes.length - 1] = 1;
      Files.write(note, bytes);
    }
    return List.of("a fixture.fresh effects", "b fixture.fresh effects");
  }

  static long width(Path site, String name) throws IOException {
    var file = Files.readAllBytes(site.resolve("data/solved/" + name + ".answer"));
    var payload = Engine.solvedPayload(file, "answer");
    assertEquals(32 + Long.BYTES, payload.remaining());
    return payload.getLong(32);
  }

  /// Simulates a writer that omitted the peer query. The payload retains the correct first answer.
  private static void removeObservation(Path site) throws IOException {
    removeObservation(site.resolve("data/solved/a.answer"), "peers");
  }

  /// Removes just the selected evidence and recomputes the length of the canonical context.
  static void removeObservation(Path path, String field) throws IOException {
    byte[] file = Files.readAllBytes(path);
    var bytes = ByteBuffer.wrap(file);
    int size = bytes.getInt(9);
    byte[] context = new byte[size];
    bytes.get(13, context);
    var value = ((ReadResult.Accepted) CanonicalJson.read(context)).value();
    var members = new TreeMap<>(((JsonObject) value).members());
    assertTrue(members.remove(field) != null);
    byte[] payload = new byte[file.length - 13 - size];
    bytes.get(13 + size, payload);
    Files.write(path, Engine.solvedEnvelope(CanonicalJson.write(new JsonObject(members)), payload));
  }

  /// Accepts only the initial answers. The comparison uses a copy and never accepts its offers.
  private static void accept(Path site, String snapshot, List<String> solver) throws IOException {
    var args = new ArrayList<>(List.of("--json", "solve"));
    args.addAll(solver);
    args.addAll(List.of("--snapshot", snapshot, "--registry", REGISTRY));
    JsonNode terminal = JSON.readTree(command(site, args).getLast());
    var offers = new ArrayList<StaleAcceptance.Offer>();
    if (terminal.has("review")) {
      for (var result : terminal.path("review")) offers.add(new StaleAcceptance.Offer("", result));
    } else {
      offers.add(new StaleAcceptance.Offer("a", terminal.path("result")));
    }
    assertFalse(offers.isEmpty(), terminal::toString);
    assertEquals(Optional.empty(), StaleAcceptance.refusal(site, offers));
    StaleAcceptance.commit(offers);
  }

  private static List<String> command(Path site, List<String> arguments) throws IOException {
    var result = CaseFiles.run(arguments, site);
    if (result.status() != 0) throw new IOException(result.printed());
    return result.out().lines().toList();
  }

  /// Replaces the locked component without touching the accepted files or the settings design.
  static void install(Path site, String engine, String authoring) throws IOException {
    String descriptor =
        """
        {"id":"fixture.fresh","api":"0.5.25","requires":[],"exports":[],
         "entry":"fixture.fresh.engine.%s","authoring":{"api":"0.2.11",
         "entry":"fixture.fresh.authoring.%s","exports":[]}}
        """
            .formatted(engine, authoring);
    var classes = new ArrayList<FixtureZip.Entry>();
    classes.add(compiled("engine/Entry"));
    if (engine.equals("Large")) classes.add(compiled("engine/Large"));
    if (engine.equals("Built")) {
      classes.add(compiled("engine/Built"));
      classes.add(compiled("engine/Built$Trace"));
    }
    var sources = new ArrayList<FixtureZip.Entry>();
    sources.add(compiled("authoring/Entry"));
    if (authoring.equals("Broad") || authoring.equals("Faulty"))
      sources.add(compiled("authoring/Broad"));
    if (authoring.equals("Faulty")) sources.add(compiled("authoring/Faulty"));
    if (authoring.equals("Effects")) sources.add(compiled("authoring/Effects"));
    classes.add(
        new FixtureZip.Entry(
            "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(FixtureZip.write(sources))));
    classes.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(classes);
    var print = Fingerprint.of(jar);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(print.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"fixture.fresh\":\"" + print.text() + "\"},\"libraries\":{}}");
  }

  private static FixtureZip.Entry compiled(String type) throws IOException {
    String path = "fixture/fresh/" + type + ".class";
    try (var stream =
        Objects.requireNonNull(
            FreshSolvesConformanceTest.class.getResourceAsStream("/" + path), path)) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(stream.readAllBytes()));
    }
  }

  @Test
  void incompleteStaleCoverageAndDamagedOffersCannotPass() throws Exception {
    Path site = Files.createDirectory(temp.resolve("incomplete-stale"));
    String snapshot = prepare(site);
    settings(site, snapshot, "absent");
    var report = new ArrayList<String>();
    var missing =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                FreshSolves.check(
                    site,
                    snapshot,
                    REGISTRY,
                    List.of(TRACES.getFirst()),
                    FreshSolvesConformanceTest::command,
                    report::add));
    assertEquals("Unexpected job for b", missing.getMessage());
    var damaged =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                FreshSolves.check(
                    site,
                    snapshot,
                    REGISTRY,
                    TRACES,
                    (copy, arguments) -> {
                      var events = command(copy, arguments);
                      var terminal = JSON.readTree(events.getLast());
                      var change =
                          terminal
                              .path("review")
                              .get(0)
                              .path("edit")
                              .path("documentChanges")
                              .get(0);
                      var file = Path.of(URI.create(change.path("oldUri").asString()));
                      Files.write(file, new byte[] {0});
                      return events;
                    },
                    report::add));
    assertEquals("Staged file differs from its fingerprint.", damaged.getMessage());
    assertTrue(report.isEmpty());
    assertTrue(Files.notExists(site.resolve("data/solved/a.answer")));
  }

  @Test
  void incompleteInventoriesAndChangedInputsCannotPass() throws Exception {
    Path site = Files.createDirectory(temp.resolve("incomplete"));
    String snapshot = prepare(site);
    settings(site, snapshot, "unchanged");
    var lines = new ArrayList<String>();
    assertThrows(
        IllegalArgumentException.class,
        () ->
            FreshSolves.check(
                site,
                snapshot,
                REGISTRY,
                List.of(TRACES.getFirst()),
                FreshSolvesConformanceTest::command,
                lines::add));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            FreshSolves.check(
                site,
                snapshot,
                REGISTRY,
                List.of(TRACES.getFirst(), TRACES.getFirst()),
                FreshSolvesConformanceTest::command,
                lines::add));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            FreshSolves.check(
                site,
                snapshot,
                REGISTRY,
                TRACES,
                (copy, arguments) -> {
                  var events = command(copy, arguments);
                  Files.writeString(copy.resolve("style.ae"), "settings style { small = 7 }\n");
                  return events;
                },
                lines::add));
    assertEquals(
        "settings style { small = 3 large = 17 }\n", Files.readString(site.resolve("style.ae")));
  }
}

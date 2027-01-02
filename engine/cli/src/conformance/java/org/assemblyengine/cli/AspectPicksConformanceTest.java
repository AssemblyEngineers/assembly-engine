package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialects;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.tools.ToolProvider;
import org.assemblyengine.authoring.AuthoringParts;
import org.assemblyengine.authoring.PartsLoad;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/// Checks the selection rule at discovery and at both opening paths, including pinned sessions.
@Execution(ExecutionMode.SAME_THREAD)
class AspectPicksConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "aspect-picks");
  private static final String CALLBACK = "assembly.music.selection";
  private static final String DESIGN =
      """
      drum d { pitch = 1 }
      bell b { pitch = 2 }
      pipe p { pitch = 3 }
      flute f { pitch = 4 }
      """;
  private static final WorkerGestureFixture.Extension MUSIC =
      new WorkerGestureFixture.Extension(
          "fixture.music",
          "0.2.20",
          fixture.music.engine.Entry.class,
          fixture.music.Tools.class,
          DESIGN,
          "0.5.32",
          Map.of(),
          Optional.empty());

  @Test
  void schemasRequireAllThreeFieldsAndOnlyAllowEmptyKindsWithAnAspect() throws Exception {
    var rows = Files.readAllLines(FIXTURES.resolve("list.jsonl"));
    for (String name : List.of("serve-tools", "serve-tool-gestures", "serve-tool-session")) {
      String file = name + ".schema.json";
      String address = "https://assembly.invalid/schemas/" + file;
      String text = Files.readString(Path.of("..", "..", "contracts", "schemas", file));
      var config = SchemaRegistryConfig.builder().locale(Locale.ROOT).build();
      var registry =
          SchemaRegistry.withDialect(
              Dialects.getDraft202012(),
              b -> b.schemas(Map.of(address, text)).schemaRegistryConfig(config));
      boolean session = name.equals("serve-tool-session");
      var schema =
          registry.getSchema(
              SchemaLocation.of(address + (session ? "#/$defs/picks" : "#/$defs/pick")));
      schema.initializeValidators();
      for (String row : rows) {
        var pick = (ObjectNode) ToolGesturesConformanceTest.JSON.readTree(row);
        if (session) pick.putArray("elements");
        var value = session ? ToolGesturesConformanceTest.JSON.createArrayNode().add(pick) : pick;
        assertTrue(schema.validate(value).isEmpty(), name);
        for (String field : List.of("aspect", "explicitKinds", "matches")) {
          var saved = pick.remove(field);
          assertFalse(schema.validate(value).isEmpty(), name);
          pick.set(field, saved);
        }
        pick.remove(List.of("aspect", "explicitKinds", "matches"));
        assertEquals(!pick.path("kinds").isEmpty(), schema.validate(value).isEmpty(), name);
      }
    }
  }

  @Test
  void missingFactsRequireANewCaptureEvenForACachedCatalog(@TempDir Path site) throws Exception {
    try (var worker = music(site)) {
      var load = worker.load();
      var lists = new WorkerLists(site);
      assertTrue(lists.catalog(load).isPresent());
      var checkpoint = new TreeMap<>(load.checkpoint().orElseThrow().members());
      var metadata = new TreeMap<>(((JsonObject) checkpoint.get("metadata")).members());
      metadata.remove("aspects");
      checkpoint.put("metadata", new JsonObject(metadata));
      var previous =
          new Delivery.Load(
              load.fingerprints(),
              load.uses(),
              load.kinds(),
              Optional.of(new JsonObject(checkpoint)));
      assertEquals(EditorResult.Aspects.UNAVAILABLE, previous.aspects());
      assertTrue(lists.catalog(previous).isEmpty());
      assertTrue(lists.catalog(load).isPresent());
    }
  }

  @Test
  void aCollidingKindNameDoesNotGrantAnAspect(@TempDir Path site) throws Exception {
    try (var worker = music(site)) {
      var binding = worker.binding();
      var bell =
          binding.facts().elements().stream()
              .filter(element -> element.kind().equals("bell"))
              .findFirst()
              .orElseThrow();
      var other =
          new EditorResult.Element(
              bell.name(),
              bell.kind(),
              "fixture.other",
              bell.start(),
              bell.end(),
              bell.nameStart(),
              bell.nameEnd(),
              bell.box(),
              bell.cells(),
              bell.members(),
              bell.solved());
      var catalog = new WorkerLists(site).catalog(worker.load()).orElseThrow();
      var declaration = catalog.tools().getFirst().declaration();
      var inputs =
          new ToolInputs(
              declaration,
              List.of(other),
              _ -> Optional.empty(),
              List.of("fixture.music", "fixture.brass", "fixture.other"),
              binding.metadata().orElseThrow().aspects().orElseThrow());
      var error =
          assertInstanceOf(
              ToolInputs.Checked.Refused.class,
              inputs.pick(new ToolRequest.Pick("1", "sources", List.of(bell.name()))));
      assertEquals("Wrong kind", error.message());
      assertInstanceOf(
          ToolInputs.Checked.Selection.class,
          inputs.pick(new ToolRequest.Pick("1", "mixed", List.of(bell.name()))));
    }
  }

  @Test
  void beginPinsTheSelectionAcrossAChangedAssembly(@TempDir Path site) throws Exception {
    try (var worker = music(site)) {
      var expected = listed(worker);
      var opened = node(worker.begin("mix")).path("result");
      checkOpened(expected, opened);
      worker.write("site.ae", header("fixture.other"));
      worker.write("route.ae", "drum d { pitch = 1 }\nbell b { pitch = 2 }\n");
      worker.compile();
      var current = node(worker.listed()).get(0).path("picks").get(0);
      assertTrue(current.path("kinds").isEmpty());
      var replacement = new WorkerLists(site);
      assertEquals(worker.listed(), replacement.entries(worker.load(), "tools"));
      assertEquals(
          worker.binding().metadata().orElseThrow().registeredAspects(), worker.load().aspects());
      worker.restoreText();
      checkPicks(worker, expected);
    } finally {
      System.clearProperty(CALLBACK);
    }
  }

  @Test
  void scratchUsesTheSameCapturedRule(@TempDir Path site) throws Exception {
    try (var worker = music(site)) {
      var expected = listed(worker);
      var opened =
          node(worker.request(
                  "scratch",
                  """
                  {"component":"fixture.music","tool":"mix","kind":"drum","name":"new_item","path":"route.ae"}
                  """))
              .path("result");
      checkOpened(expected, opened);
      checkPicks(worker, expected);
    } finally {
      System.clearProperty(CALLBACK);
    }
  }

  private static WorkerGestureFixture music(Path site) throws Exception {
    var installed = new TreeMap<>(WorkerGestureFixture.install(site, MUSIC));
    var store = site.resolve(".ae");
    installed.put("fixture.brass", component(store, "fixture.brass", fixture.brass.Entry.class));
    installed.put("fixture.wind", component(store, "fixture.wind", fixture.wind.Entry.class));
    installed.put("fixture.other", component(store, "fixture.other", fixture.other.Entry.class));
    var lock =
        new JsonObject(
            Map.of(
                "components",
                    new JsonObject(
                        installed.entrySet().stream()
                            .collect(
                                Collectors.toMap(
                                    Map.Entry::getKey, entry -> new JsonString(entry.getValue())))),
                "libraries", new JsonObject(Map.of())));
    Files.writeString(site.resolve("ae.lock"), wire(lock));
    Files.writeString(site.resolve("site.ae"), header("fixture.brass\",\"fixture.wind"));
    return new WorkerGestureFixture(site, installed, MUSIC);
  }

  private static String component(Path store, String id, Class<?> entry) throws Exception {
    var requires = id.equals("fixture.other") ? "[]" : "[\"fixture.music\"]";
    return WorkerGestureFixture.lay(
        store,
        entry,
        """
        {"id":"%s","api":"0.5.32","requires":%s,"exports":[],"entry":"%s"}
        """
            .formatted(id, requires, entry.getName()),
        Map.of());
  }

  private static String header(String uses) {
    return """
    site hall { language = 1 uses = ["fixture.music","%s"] dimension = "minecraft:overworld" bounds = { min = [0,0,0] max = [15,15,15] } }
    """
        .formatted(uses);
  }

  private static List<String> listed(WorkerGestureFixture worker) throws Exception {
    var expected = Files.readAllLines(FIXTURES.resolve("list.jsonl"));
    var list = node(worker.listed());
    assertEquals(1, list.size());
    assertEquals("[\"drum\"]", list.get(0).path("kinds").toString());
    var picks = list.get(0).path("picks");
    assertEquals(expected.size(), picks.size());
    for (int i = 0; i < expected.size(); i++) {
      assertEquals(ToolGesturesConformanceTest.JSON.readTree(expected.get(i)), picks.get(i));
    }
    return expected;
  }

  private static void checkOpened(List<String> expected, JsonNode opened) throws Exception {
    var picks = opened.path("picks");
    assertEquals(expected.size(), picks.size());
    for (int i = 0; i < expected.size(); i++) {
      var declaration = (ObjectNode) ToolGesturesConformanceTest.JSON.readTree(expected.get(i));
      declaration.putArray("elements");
      assertEquals(declaration, picks.get(i));
    }
  }

  private static void checkPicks(WorkerGestureFixture worker, List<String> expected)
      throws Exception {
    var selected = pick(worker, "sources", "[\"p\",\"b\"]").path("result").path("picks");
    assertEquals("sources:p=3,b=2", System.getProperty(CALLBACK));
    var preview =
        node(
            worker.request(
                "preview-sequence",
                """
                {"session":"1","gesture":{"type":"sequence","points":[[4,7,0]],"explicitHeights":[0]}}
                """));
    assertEquals("Sources p=3,b=2", preview.path("result").path("text").asString());
    assertEquals("[\"p\",\"b\"]", selected.get(0).path("elements").toString());
    assertEquals(
        ToolGesturesConformanceTest.JSON.readTree(expected.getFirst()).path("matches"),
        selected.get(0).path("matches"));
    var error = pick(worker, "sources", "[\"p\",\"f\"]").path("error");
    assertEquals(-32602, error.path("code").asInt());
    assertEquals("Wrong kind", error.path("message").asString());
    assertEquals("f", error.path("data").path("element").asString());
    assertEquals("flute", error.path("data").path("kind").asString());
    assertEquals("sources:p=3,b=2", System.getProperty(CALLBACK));
    var mixed = pick(worker, "mixed", "[\"d\",\"b\"]").path("result").path("picks");
    assertEquals("mixed:d=1,b=2", System.getProperty(CALLBACK));
    assertEquals(selected.get(0), mixed.get(0));
    assertTrue(
        pick(worker, "mixed", "[]").path("result").path("picks").get(1).path("elements").isEmpty());
    assertEquals("mixed:", System.getProperty(CALLBACK));
  }

  private static JsonNode pick(WorkerGestureFixture worker, String name, String elements)
      throws Exception {
    return node(
        worker.request(
            "pick",
            """
            {"session":"1","pick":"%s","elements":%s}
            """
                .formatted(name, elements)));
  }

  private static JsonNode node(JsonValue value) {
    return ToolGesturesConformanceTest.JSON.readTree(CanonicalJson.write(value));
  }

  @Test
  void linksACompiledKindOnlyTool(@TempDir Path site) throws Exception {
    var source = FIXTURES.resolve("legacy");
    assertEquals(
        0,
        ToolProvider.getSystemJavaCompiler()
            .run(
                null,
                null,
                null,
                "-proc:none",
                "-classpath",
                System.getProperty("java.class.path"),
                "-d",
                site.toString(),
                source.resolve("Pick.java").toString(),
                source.resolve("Legacy.java").toString()));
    Files.delete(site.resolve("org/assemblyengine/authoring/api/Pick.class"));
    try (var loader =
        new URLClassLoader(new URL[] {site.toUri().toURL()}, Tool.class.getClassLoader())) {
      var session = new fixture.gestures.Tools.Base();
      var tool =
          (Tool) loader.loadClass("Legacy").getConstructor(Session.class).newInstance(session);
      assertSame(session, tool.scratch(new Name("drum"), new Name("one")));
    }
  }

  @Test
  void workerChecksThePartLevelBeforeRegistration(@TempDir Path site) throws Exception {
    var extension =
        new WorkerGestureFixture.Extension(
            "fixture.gestures",
            "0.2.20",
            fixture.gestures.engine.Entry.class,
            fixture.gestures.Tools.class,
            "route a { height = 7 }\n");
    var mapping = WorkerGestureFixture.install(site, extension);
    var result = new Engine(site).authoringParts(new TreeMap<>(mapping));
    var parts = ((Outcome.Done<List<LockedComponent>>) result).value();
    var metadata = ToolBinding.read(WorkerListFixtures.checkpoint(site)).metadata().orElseThrow();
    var loaded = AuthoringParts.load(parts, metadata.kinds(), metadata.registeredAspects());
    if (loaded instanceof PartsLoad.Refused(var findings)) {
      var finding = findings.getFirst();
      throw new AssertionError(finding.code().text() + " " + finding.cause().text());
    }
    if (loaded instanceof PartsLoad.Threw(var failure, _)) throw new AssertionError(failure);
    assertInstanceOf(PartsLoad.Loaded.class, loaded);
  }

  @Test
  void kindOnlyRepliesKeepTheirCanonicalBytes(@TempDir Path site) throws Exception {
    try (var worker = new WorkerGestureFixture(site)) {
      var listing = worker.listed(worker.kinds());
      var opened = worker.begin("coded");
      var picked =
          worker.request(
              "pick",
              """
              {"session":"1","pick":"targets","elements":["b","a"]}
              """);
      var replies =
          List.of(listing, opened, picked).stream().map(AspectPicksConformanceTest::wire).toList();
      assertEquals(Files.readAllLines(FIXTURES.resolve("kind-only.jsonl")), replies);
    }
  }

  private static String wire(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }
}

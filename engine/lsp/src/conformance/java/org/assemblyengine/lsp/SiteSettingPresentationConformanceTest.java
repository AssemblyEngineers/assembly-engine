package org.assemblyengine.lsp;

import static org.assemblyengine.lsp.MemberPresentationFixture.object;
import static org.assemblyengine.lsp.MemberPresentationFixture.read;
import static org.assemblyengine.lsp.MemberPresentationFixture.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.build.fixtures.FixtureWorld;
import org.assemblyengine.build.fixtures.LspRuntimeProcess;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Replays each recorded site against packaged serve and compares every recorded reply.
class SiteSettingPresentationConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "site-setting-presentation");
  private static final Path ENGINE = Path.of(System.getProperty("assembly.engineDir"));
  private static final String FIXTURE_ROOT = "file:///site/";
  private static final Pattern USES = Pattern.compile("uses = \\[([^\\]]*)\\]");
  private static final Pattern WORD = Pattern.compile("\"([^\"]+)\"");

  @TempDir static Path scratch;

  @TestFactory
  Stream<DynamicTest> everyRecordedSite() throws IOException {
    List<Path> cases;
    try (var entries = Files.list(FIXTURES)) {
      cases = entries.filter(path -> Files.isDirectory(path.resolve("site"))).sorted().toList();
    }
    assertFalse(cases.isEmpty(), "no recorded sites");
    var jars =
        MemberPresentationFixture.compile(
            FIXTURES.resolve("base"), scratch.resolve("components"), "0.5.17");
    return cases.stream()
        .map(directory ->
            dynamicTest(directory.getFileName().toString(), () -> replay(directory, jars)));
  }

  /// The recorded requests share a checkpoint. An edited request uses its own copy of the site.
  private static void replay(Path directory, Map<String, byte[]> jars) throws Exception {
    Path site = install(directory, jars);
    var expected = object(object(read(directory.resolve("expected.json"))), "requests");

    try (var server = LspRuntimeProcess.serve(ENGINE, site)) {
      String snapshot = initialize(server, site);
      for (JsonValue value : recorded(directory)) {
        JsonObject request = object(value);
        String id = text(request, "id");
        JsonValue want = visible(expected.members().get(id));
        if (request.members().get("current") instanceof JsonObject current) {
          assertEquals(want, replayChanged(install(directory, jars), request, current), id);
        } else {
          var actual =
              request(
                  server, id, text(request, "method"), visible(request.members().get("params")));
          assertEquals(want, normalize(actual, snapshot, site, fixtureSnapshot(want)), id);
        }
      }
      shutdown(server);
    }
  }

  private static Path install(Path directory, Map<String, byte[]> jars) throws IOException {
    Path site =
        Files.createTempDirectory(scratch, directory.getFileName().toString() + "-").toRealPath();
    try (var files = Files.list(directory.resolve("site"))) {
      for (Path file : files.toList()) Files.copy(file, site.resolve(file.getFileName()));
    }
    MemberPresentationFixture.lock(
        site, jars, uses(site.resolve("site.ae")), new JsonObject(Map.of()));
    FixtureWorld.stage(site);
    return site;
  }

  /// Project only the fixture's settings locations and member targets.
  private static JsonValue visible(JsonValue value) {
    if (value == null) return null;
    String json =
        new String(CanonicalJson.write(value), StandardCharsets.UTF_8)
            .replace("\"path\":\"pads.ae\"", "\"path\":\"bay/pads.ae\"")
            .replace("\"path\":\"settings.ae\"", "\"path\":\"bay/settings.ae\"")
            .replace("file:///site/settings.ae", "file:///site/bay/settings.ae")
            .replace("\"name\":\"shelf\"", "\"name\":\"bay.shelf\"")
            .replace("\"name\":\"ledge\"", "\"name\":\"bay.ledge\"");
    return assertInstanceOf(
            ReadResult.Accepted.class,
            CanonicalJson.readValue(json.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  private static List<JsonValue> recorded(Path directory) throws IOException {
    var value = read(directory.resolve("requests.json"));
    return assertInstanceOf(JsonArray.class, value).elements();
  }

  /// Captures the initial checkpoint before replaying any requests.
  private static String initialize(LspRuntimeProcess server, Path site) throws Exception {
    var encodings = new JsonArray(List.of(new JsonString("utf-32")));
    var general = new JsonObject(Map.of("positionEncodings", encodings));
    var capabilities = new JsonObject(Map.of("general", general));
    var params =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString(site.toUri().toString()),
                "capabilities",
                capabilities,
                "initializationOptions",
                new JsonObject(
                    Map.of(
                        "ae",
                        new JsonObject(
                            Map.of(
                                "worldFormat",
                                new JsonInteger(2),
                                "world",
                                new JsonString("heights"),
                                "assembly",
                                new JsonString("bay")))))));
    var initialized = object(request(server, "initialize", "initialize", params), "result");
    assertEquals("utf-32", text(object(initialized, "capabilities"), "positionEncoding"));
    send(server, "initialized", Map.of("params", new JsonObject(Map.of())));

    var settings = settings(server);
    assertEquals(JsonBoolean.FALSE, settings.members().get("stale"));
    assertEquals(new JsonInteger(1), settings.members().get("compile"));
    return text(settings, "snapshot");
  }

  /// Shows changed settings bytes while a failed current compile retains the previous binding.
  private static JsonObject replayChanged(Path site, JsonObject request, JsonObject current)
      throws Exception {
    try (var server = LspRuntimeProcess.serve(ENGINE, site)) {
      String snapshot = initialize(server, site);
      // Prevent a compile of the settings edit from replacing the retained checkpoint.
      Path anchor = site.resolve("world.ae");
      open(server, anchor, Files.readString(anchor) + "\n{\n");

      for (var entry : current.members().entrySet()) {
        Path path = site.resolve("bay").resolve(entry.getKey());
        if (entry.getValue() instanceof JsonNull) {
          delete(server, path);
        } else {
          open(server, path, assertInstanceOf(JsonString.class, entry.getValue()).value());
        }
      }

      var settings = settings(server);
      assertEquals(JsonBoolean.TRUE, settings.members().get("stale"));
      assertEquals(snapshot, text(settings, "snapshot"));
      var reply =
          request(
              server,
              text(request, "id"),
              text(request, "method"),
              request.members().get("params"));
      shutdown(server);
      return reply;
    }
  }

  private static JsonObject settings(LspRuntimeProcess server) throws Exception {
    return object(request(server, "checkpoint", "ae/workspace/settings", null), "result");
  }

  private static void open(LspRuntimeProcess server, Path path, String text) throws Exception {
    var document =
        new JsonObject(
            Map.of(
                "uri", new JsonString(path.toUri().toString()),
                "languageId", new JsonString("ae"),
                "version", new JsonInteger(1),
                "text", new JsonString(text)));
    send(
        server,
        "textDocument/didOpen",
        Map.of("params", new JsonObject(Map.of("textDocument", document))));
  }

  private static void delete(LspRuntimeProcess server, Path path) throws Exception {
    Files.deleteIfExists(path);
    var change =
        new JsonObject(
            Map.of("uri", new JsonString(path.toUri().toString()), "type", new JsonInteger(3)));
    var changes = new JsonObject(Map.of("changes", new JsonArray(List.of(change))));
    send(server, "workspace/didChangeWatchedFiles", Map.of("params", changes));
  }

  private static void shutdown(LspRuntimeProcess server) throws Exception {
    assertEquals(
        JsonNull.NULL, request(server, "shutdown", "shutdown", null).members().get("result"));
    send(server, "exit", Map.of());
    server.requireExit(0);
  }

  private static JsonObject request(
      LspRuntimeProcess server, String id, String method, JsonValue params) throws Exception {
    var key = new JsonString(id);
    send(server, method, params == null ? Map.of("id", key) : Map.of("id", key, "params", params));
    while (true) {
      String frame = server.read().orElseThrow(() -> new IOException("serve closed before " + id));
      var parsed = CanonicalJson.readValue(frame.getBytes(StandardCharsets.UTF_8));
      var reply = object(assertInstanceOf(ReadResult.Accepted.class, parsed).value());
      if (!reply.members().containsKey("id")) continue;
      assertEquals(key, reply.members().get("id"));
      var body = new LinkedHashMap<>(reply.members());
      assertEquals(new JsonString("2.0"), body.remove("jsonrpc"));
      body.remove("id");
      return new JsonObject(body);
    }
  }

  private static void send(LspRuntimeProcess server, String method, Map<String, JsonValue> fields)
      throws Exception {
    var body = new LinkedHashMap<>(fields);
    body.put("jsonrpc", new JsonString("2.0"));
    body.put("method", new JsonString(method));
    server.sendAll(
        List.of(new String(CanonicalJson.write(new JsonObject(body)), StandardCharsets.UTF_8)));
  }

  /// Puts the fixture snapshot id and site location in place of the runtime's own.
  private static JsonValue normalize(JsonObject reply, String id, Path site, String fixture) {
    String text = new String(CanonicalJson.write(reply), StandardCharsets.UTF_8);
    if (reply.members().get("result") instanceof JsonObject result
        && result.members().containsKey("snapshot")) {
      assertEquals(new JsonString(id), result.members().get("snapshot"));
      assertEquals(new JsonInteger(1), result.members().get("compile"));
    }
    text = text.replace("\"" + id + "\"", "\"" + fixture + "\"");
    for (String root : List.of(site.toUri().toString(), site.toAbsolutePath().toUri().toString())) {
      text = text.replace(root, FIXTURE_ROOT);
    }
    var read = CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8));
    return assertInstanceOf(ReadResult.Accepted.class, read).value();
  }

  /// The snapshot id an expected reply carries, or none for a refusal.
  private static String fixtureSnapshot(JsonValue expected) {
    if (expected instanceof JsonObject reply
        && reply.members().get("result") instanceof JsonObject result
        && result.members().get("snapshot") instanceof JsonString(String snapshot)) {
      return snapshot;
    }
    return "";
  }

  private static List<String> uses(Path site) throws IOException {
    var matcher = USES.matcher(Files.readString(site));
    assertTrue(matcher.find(), "site.ae declares its uses");
    var ids = new ArrayList<String>();
    var words = WORD.matcher(matcher.group(1));
    while (words.find()) ids.add(words.group(1));
    return ids;
  }
}

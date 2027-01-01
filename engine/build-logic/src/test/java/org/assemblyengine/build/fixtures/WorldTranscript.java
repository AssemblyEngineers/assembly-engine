package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Project the historical turn before sending it. The runtime must still match every field,
/// including the snapshot derived from the independent expected tree.
final class WorldTranscript {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern PATH = Pattern.compile("`([a-zA-Z0-9_./-]+\\.ae)`");
  private final Map<String, String> snapshots = new HashMap<>();
  private final Map<String, Map<Integer, LspRuntimeInitialSnapshot.Buffer>> buffers =
      new HashMap<>();
  private LspRuntimeInitialSnapshot.Selected selected;

  static String initialize(String line, String world) {
    var request = (ObjectNode) JSON.readTree(line);
    var params = (ObjectNode) request.path("params");
    params
        .withObject("initializationOptions")
        .withObject("ae")
        .put("worldFormat", 2)
        .put("world", world)
        .put("assembly", "bay");
    return JSON.writeValueAsString(request);
  }

  static String client(String line, Path site) throws IOException {
    var message = (ObjectNode) JSON.readTree(line);
    if (message.path("method").asString("").equals("initialize")) {
      String world = Files.readString(site.resolve("world.ae")).split(" ")[1];
      return initialize(line, world);
    }
    paths(message, site);
    var document = message.path("params").path("textDocument");
    if (document.has("text") && document.path("uri").asString().endsWith("/world.ae")) {
      ((ObjectNode) document).put("text", Files.readString(site.resolve("world.ae")));
    }
    return JSON.writeValueAsString(message);
  }

  LspRuntimeCases.Turn project(
      Path repository, Path expected, Path actual, JsonNode scenario, LspRuntimeCases.Turn turn)
      throws IOException {
    if (selected == null) selected = LspRuntimeCases.selected(scenario);
    var clients = new ArrayList<String>();
    for (String line : turn.client()) {
      if (line.contains("\\ud800")) {
        // The invalid surrogate is a wire-level test. A JSON round trip would turn it into
        // replacement text before the server could reject it and ask the client to resync.
        String uri = JSON.readTree(line).path("params").path("textDocument").path("uri").asString();
        String root = actual.toUri().toASCIIString();
        clients.add(line.replace(uri, root + FixtureWorld.visible(uri.substring(root.length()))));
        continue;
      }
      var message = (ObjectNode) JSON.readTree(client(line, actual));
      accept(message, actual);
      clients.add(JSON.writeValueAsString(message));
    }
    var replies = new ArrayList<String>();
    for (String line : turn.server()) {
      replies.add(projectReply(repository, expected, actual, line));
    }
    // One turn can contain both the first reply naming a snapshot and a request for it.
    for (int index = 0; index < clients.size(); index++) {
      String line = clients.get(index);
      if (!line.contains("\"snapshot\":\"")) continue;
      var message = (ObjectNode) JSON.readTree(line);
      var params = (ObjectNode) message.path("params");
      String id = params.path("snapshot").asString("");
      if (snapshots.containsKey(id)) {
        params.put("snapshot", snapshots.get(id));
        clients.set(index, JSON.writeValueAsString(message));
      }
    }
    return new LspRuntimeCases.Turn(
        clients, replies, turn.disk(), turn.compile(), turn.legacyRetained());
  }

  private String projectReply(Path repository, Path expected, Path actual, String line)
      throws IOException {
    var message = (ObjectNode) JSON.readTree(line);
    paths(message, actual);
    var result = message.path("result");
    if (message.path("params") instanceof ObjectNode params && params.has("versions")) {
      projectVersions(params);
    }
    for (JsonNode diagnostic : message.path("params").path("diagnostics")) {
      projectDiagnostic((ObjectNode) diagnostic);
    }
    for (JsonNode symbol : result) {
      if (symbol.has("location") && symbol.has("kind")) qualify(symbol, "name");
    }
    if (result.path("contents") instanceof ObjectNode contents) {
      String value = contents.path("value").asString();
      contents.put(
          "value",
          prose(value)
              .replace(" in wall.ae", " in bay/wall.ae")
              .replace("doorway, written later", "bay.doorway, written later"));
    }
    if (result.has("generation") && result.has("registry") && result.has("snapshot")) {
      selected =
          new LspRuntimeInitialSnapshot.Selected(
              !result.path("snapshot").isNull(), !result.path("registry").isNull());
    }
    if (result.has("versions")) projectResult(repository, expected, (ObjectNode) result);
    return JSON.writeValueAsString(message);
  }

  /// Only the catalog's typed element names carry an assembly qualifier. Source-level examples and
  /// correction candidates keep their local spelling. In particular, data_files lists spellings
  /// relative to the member's data directory.
  private void projectDiagnostic(ObjectNode diagnostic) {
    var data = (ObjectNode) diagnostic.path("data");
    String code = diagnostic.path("code").asString();
    String name = data.path("name").asString("");
    String message = prose(diagnostic.path("message").asString());
    boolean summaryLabel =
        data.has("primaryLabel")
            && diagnostic
                .path("message")
                .asString()
                .lines()
                .findFirst()
                .filter(data.path("primaryLabel").asString()::equals)
                .isPresent();
    if (FixtureWorld.ELEMENT_CODES.contains(code)) {
      String catalog = data.path("catalogMessage").asString();
      String qualified = catalog.replaceFirst("\\b" + Pattern.quote(name) + "\\b", "bay." + name);
      data.put("catalogMessage", qualified);
      data.put("name", "bay." + name);
      message = message.replace(catalog, qualified);
      qualify(data.path("root"), "name");
    }
    diagnostic.put("message", message);
    for (JsonNode step : data.path("steps")) {
      if (step.has("text")) ((ObjectNode) step).put("text", prose(step.path("text").asString()));
    }
    for (JsonNode fact : data.path("facts")) {
      String value = fact.path("value").asString();
      switch (fact.path("name").asString()) {
        case "file", "kit" -> ((ObjectNode) fact).put("value", FixtureWorld.visible(value));
        case "element", "target", "depends_on", "candidates" -> {
          if (code.equals("AE3003")) {
            ((ObjectNode) fact).put("value", "bay." + value.replace(", ", ", bay."));
          }
        }
        default -> {}
      }
    }
    if (code.equals("AE3003")) projectReadExplanation(diagnostic, data);
    if (data.path("cause").asString().equals("unreadable_kit")) {
      for (JsonNode fact : data.path("facts")) {
        if (!fact.path("name").asString().equals("kit")) continue;
        String visible = fact.path("value").asString();
        String local = FixtureWorld.original(visible);
        substitute(diagnostic, "message", local, visible);
        for (JsonNode step : data.path("steps")) substitute(step, "text", local, visible);
      }
    }
    if (summaryLabel) {
      data.put(
          "primaryLabel", diagnostic.path("message").asString().lines().findFirst().orElseThrow());
    }
  }

  /// The read explanation names the reader and failed target by identity, while replacement text
  /// and example blocks must stay valid local design source.
  private static void projectReadExplanation(ObjectNode diagnostic, ObjectNode data) {
    for (JsonNode fact : data.path("facts")) {
      String key = fact.path("name").asString();
      if (!Set.of("element", "target", "depends_on").contains(key)) continue;
      String name = fact.path("value").asString();
      String from = "`" + name.substring(4) + "`";
      String to = "`" + name + "`";
      substitute(diagnostic, "message", from, to);
      for (JsonNode step : data.path("steps")) substitute(step, "text", from, to);
      for (JsonNode fix : data.path("fixes")) {
        substitute(fix, "title", from, to);
        substitute(fix, "effect", from, to);
      }
      for (JsonNode related : diagnostic.path("relatedInformation")) {
        substitute(related, "message", from, to);
        if (key.equals("depends_on")) {
          substitute(related, "message", "root cause: " + name.substring(4), "root cause: " + name);
        }
      }
      if (key.equals("element") && !data.path("details").isEmpty()) {
        String detail = data.path("details").get(0).asString();
        if (detail.contains(from)) {
          data.withArray("details")
              .set(0, JSON.getNodeFactory().stringNode(detail.replace(from, to)));
        }
      }
    }
  }

  private static void substitute(JsonNode node, String key, String from, String to) {
    if (node.has(key)) ((ObjectNode) node).put(key, node.path(key).asString().replace(from, to));
  }

  private static String prose(String text) {
    return PATH.matcher(text)
        .replaceAll(match -> "`" + FixtureWorld.visible(match.group(1)) + "`")
        .replace("`ae.lock`", "`world.lock`")
        .replace("`.ae/components/`", "`.ae-world/components/`")
        .replace("`.ae/libraries/`", "`.ae-world/libraries/`");
  }

  private void projectResult(Path repository, Path expected, ObjectNode body) throws IOException {
    String id = body.path("snapshot").asString("");
    if (!id.isEmpty()) {
      if (!snapshots.containsKey(id)) {
        var retained = new HashMap<String, LspRuntimeInitialSnapshot.Buffer>();
        for (var entry : body.path("versions").properties()) {
          String path = FixtureWorld.visible(entry.getKey());
          var buffer = buffers.getOrDefault(path, Map.of()).get(entry.getValue().asInt());
          if (buffer == null) throw new IOException("No open version for " + path);
          retained.put(path, buffer);
        }
        snapshots.put(id, LspRuntimeInitialSnapshot.of(repository, expected, retained, selected));
      }
      body.put("snapshot", snapshots.get(id));
    }
    projectVersions(body);
    for (JsonNode element : body.path("elements")) {
      qualify(element, "name");
      for (JsonNode taken : element.path("taken")) qualify(taken, "by");
    }
    qualify(body.path("element"), "name");
    for (JsonNode run : body.path("runs")) qualify(run, "takenBy");
  }

  private static void projectVersions(ObjectNode body) {
    var original = body.path("versions");
    var versions = body.putObject("versions");
    original
        .properties()
        .forEach(entry -> versions.set(FixtureWorld.visible(entry.getKey()), entry.getValue()));
  }

  private void accept(JsonNode message, Path site) {
    String method = message.path("method").asString("");
    if (!method.startsWith("textDocument/did")) return;
    var params = message.path("params");
    var document = params.path("textDocument");
    String path = site.relativize(Path.of(URI.create(document.path("uri").asString()))).toString();
    if (!method.equals("textDocument/didOpen") && !method.equals("textDocument/didChange")) return;
    int version = document.path("version").asInt();
    String text =
        method.equals("textDocument/didOpen")
            ? document.path("text").asString()
            : params.path("contentChanges").path(0).path("text").asString();
    buffers
        .computeIfAbsent(path, _ -> new HashMap<>())
        .putIfAbsent(version, new LspRuntimeInitialSnapshot.Buffer(text, version));
  }

  private static void qualify(JsonNode node, String key) {
    if (node.has(key)) ((ObjectNode) node).put(key, "bay." + node.path(key).asString());
  }

  private static void paths(JsonNode node, Path site) {
    if (node.isArray()) {
      node.forEach(item -> paths(item, site));
    } else if (node instanceof ObjectNode object) {
      String root = site.toUri().toASCIIString();
      if (object.path("changes") instanceof ObjectNode changes) {
        for (String key : new ArrayList<>(changes.propertyNames())) {
          if (key.startsWith(root)) {
            changes.set(
                root + FixtureWorld.visible(key.substring(root.length())), changes.remove(key));
          }
        }
      }
      for (var entry : object.properties()) {
        String key = entry.getKey();
        JsonNode value = entry.getValue();
        if (key.equals("uri") && value.asString("").startsWith(root)) {
          String path = value.asString().substring(root.length());
          if (!path.isEmpty()) object.put(key, root + FixtureWorld.visible(path));
        } else if (key.equals("path") && value.isString()) {
          object.put(key, FixtureWorld.visible(value.asString()));
        } else {
          paths(value, site);
        }
      }
    }
  }
}

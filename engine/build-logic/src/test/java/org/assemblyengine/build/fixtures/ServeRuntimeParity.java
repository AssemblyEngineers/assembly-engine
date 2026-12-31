package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Compares the saved result of a server print edit with a plan of the same inputs.
final class ServeRuntimeParity implements LspRuntimeReplay.TurnObserver {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final Path site;
  private final Map<String, Buffer> buffers = new TreeMap<>(ReferenceJson::compareCodePoints);
  private final Map<String, JsonNode> diagnostics = new TreeMap<>(ReferenceJson::compareCodePoints);
  private String offered = "";
  private String editedPath = "";
  private boolean editedCompile;

  /// One accepted client buffer and its version.
  record Buffer(String text, int version) {}

  /// Runs the saved-edit comparison after replay has checked every actual transcript turn.
  static void run(
      Path engine, Path fixture, Path site, List<String> command, UnaryOperator<String> expected)
      throws Exception {
    var parity = new ServeRuntimeParity(site);
    LspRuntimeReplay.run(
        engine.getParent(),
        fixture,
        site,
        command,
        LspRuntimeConformance.TIMEOUT,
        LspRuntimeProcess.Observation.ISOLATED,
        expected,
        parity);
    parity.finish(() -> plan(engine, site, command));
  }

  ServeRuntimeParity(Path site) {
    this.site = site;
  }

  /// Tracks accepted full buffers, the actual offered edit, and diagnostics at compile barriers.
  @Override
  public void accept(LspRuntimeCases.Turn turn, List<String> actual) throws IOException {
    for (String line : turn.client()) {
      observeClient(JSON.readTree(line));
    }
    var published = new TreeMap<String, JsonNode>(ReferenceJson::compareCodePoints);
    for (String line : actual) {
      observeServer(JSON.readTree(line), published);
    }
    if (turn.compile()) {
      acceptCompile(published);
    } else if (!published.isEmpty()) {
      throw new IOException("diagnostics outside a compile turn");
    }
  }

  private void observeClient(JsonNode message) throws IOException {
    JsonNode params = message.path("params");
    JsonNode document = params.path("textDocument");
    switch (message.path("method").asString()) {
      case "textDocument/didOpen" ->
          buffers.put(
              path(document.path("uri").asString()),
              new Buffer(document.path("text").asString(), document.path("version").asInt()));
      case "textDocument/didChange" -> {
        String file = path(document.path("uri").asString());
        String text = params.path("contentChanges").get(0).path("text").asString();
        if (!file.equals(editedPath) || !text.equals(offered)) {
          throw new IOException("client change does not apply the offered print edit");
        }
        buffers.put(file, new Buffer(text, document.path("version").asInt()));
      }
      default -> {}
    }
  }

  private void observeServer(JsonNode message, SortedMap<String, JsonNode> published)
      throws IOException {
    JsonNode edit = message.path("result").path("edit");
    if (edit.isObject()) {
      captureEdit(edit);
    }
    if (!message.path("method").asString().equals("textDocument/publishDiagnostics")) {
      return;
    }
    JsonNode params = message.path("params");
    String file = path(params.path("uri").asString());
    Buffer buffer = buffers.get(file);
    if (buffer == null
        ? params.has("version")
        : !params.path("version").isInt() || params.path("version").asInt() != buffer.version()) {
      throw new IOException("diagnostic version differs for " + file);
    }
    if (!published.isEmpty() && ReferenceJson.compareCodePoints(published.lastKey(), file) >= 0) {
      throw new IOException("diagnostic publications are not in path order");
    }
    published.put(file, params);
  }

  private void acceptCompile(Map<String, JsonNode> published) throws IOException {
    // A compile must explicitly clear a previously diagnosed path before it can disappear.
    if (!published.keySet().containsAll(diagnostics.keySet())) {
      throw new IOException("compile omitted a previously diagnosed path");
    }
    diagnostics.clear();
    published.forEach((file, params) -> {
      if (!params.path("diagnostics").isEmpty()) {
        diagnostics.put(file, params);
      }
    });
    if (!editedPath.isEmpty() && buffers.get(editedPath).text().equals(offered)) {
      editedCompile = true;
    }
  }

  /// Applies the single UTF-32 edit to its original buffer, including the untouched suffix.
  private void captureEdit(JsonNode edit) throws IOException {
    JsonNode change = edit.path("documentChanges").get(0);
    String path = path(change.path("textDocument").path("uri").asString());
    Buffer buffer = buffers.get(path);
    JsonNode edits = change.path("edits");
    if (buffer == null
        || edit.path("documentChanges").size() != 1
        || edits.size() != 1
        || change.path("textDocument").path("version").asInt() != buffer.version()) {
      throw new IOException("print edit does not target one open buffer");
    }
    JsonNode replacement = edits.get(0);
    int start = offset(buffer.text(), replacement.path("range").path("start"));
    int end = offset(buffer.text(), replacement.path("range").path("end"));
    if (end < start) {
      throw new IOException("print edit range is reversed");
    }
    editedPath = path;
    offered =
        buffer.text().substring(0, start)
            + replacement.path("newText").asString()
            + buffer.text().substring(end);
  }

  private static int offset(String text, JsonNode position) throws IOException {
    String[] lines = text.split("\n", -1);
    int line = position.path("line").asInt(-1);
    int column = position.path("character").asInt(-1);
    if (line < 0
        || line >= lines.length
        || column < 0
        || column > lines[line].codePointCount(0, lines[line].length())) {
      throw new IOException("print edit position outside buffer");
    }
    int offset = 0;
    for (int index = 0; index < line; index++) {
      offset += lines[index].length() + 1;
    }
    return offset + lines[line].offsetByCodePoints(0, column);
  }

  private String path(String uri) throws IOException {
    Path file = Path.of(URI.create(uri)).normalize();
    if (!file.startsWith(site.normalize())) {
      throw new IOException("diagnostic or edit outside site: " + uri);
    }
    return site.relativize(file).toString().replace('\\', '/');
  }

  /// Supplies actual planner findings after the buffers have been saved.
  interface Planner {
    JsonNode plan() throws Exception;
  }

  /// Saves every open buffer and compares actual planner findings with actual publications.
  void finish(Planner planner) throws Exception {
    if (!editedCompile || editedPath.isEmpty()) {
      throw new IOException("print edit did not reach its compile");
    }
    for (var entry : buffers.entrySet()) {
      Files.writeString(
          site.resolve(entry.getKey()), entry.getValue().text(), StandardCharsets.UTF_8);
    }
    JsonNode findings = planner.plan();
    requireParity(findings);
  }

  /// Groups finding identities by path and compares their order with published diagnostics.
  private void requireParity(JsonNode findings) throws IOException {
    if (!findings.isArray()) {
      throw new IOException("planner findings are not an array");
    }
    Map<String, ArrayNode> grouped = new TreeMap<>(ReferenceJson::compareCodePoints);
    for (JsonNode finding : findings) {
      String path = finding.path("path").asString("site.ae");
      grouped.computeIfAbsent(path, _ -> JSON.createArrayNode()).add(findingIdentity(finding));
    }
    for (var entry : diagnostics.entrySet()) {
      JsonNode params = entry.getValue();
      ArrayNode actual = JSON.createArrayNode();
      params.path("diagnostics").forEach(diagnostic -> actual.add(diagnosticIdentity(diagnostic)));
      if (actual.isEmpty()) {
        continue;
      }
      if (!actual.equals(grouped.remove(entry.getKey()))) {
        throw new IOException("plan findings differ from diagnostics for " + entry.getKey());
      }
    }
    if (!grouped.isEmpty()) {
      throw new IOException("plan findings have no diagnostics: " + grouped);
    }
  }

  private static ObjectNode findingIdentity(JsonNode finding) {
    ObjectNode result = JSON.createObjectNode();
    result.set("code", finding.path("code"));
    for (String key : List.of("cause", "name", "line", "column")) {
      result.set(key, finding.has(key) ? finding.path(key) : JSON.nullNode());
    }
    result.set("message", finding.path("message"));
    result.set("cells", finding.has("cells") ? finding.path("cells") : JSON.createArrayNode());
    result.put("cellsOmitted", finding.path("cells_omitted").asInt(0));
    return result;
  }

  private static ObjectNode diagnosticIdentity(JsonNode diagnostic) {
    ObjectNode result = JSON.createObjectNode();
    result.set("code", diagnostic.path("code"));
    JsonNode data = diagnostic.path("data");
    for (String key : List.of("cause", "name", "line", "column")) {
      result.set(key, data.path(key));
    }
    result.set("message", data.path("catalogMessage"));
    result.set("cells", data.path("cells"));
    result.set("cellsOmitted", data.path("cellsOmitted"));
    return result;
  }

  /// Runs the packaged planner with the selector arguments used by the server process.
  private static JsonNode plan(Path engine, Path site, List<String> serve) throws Exception {
    var command = new ArrayList<>(LspRuntimeConformance.cli(engine));
    command.add("--json");
    command.add("plan");
    command.addAll(List.of("--assembly", "bay"));
    int word = serve.indexOf("serve");
    if (word < 0
        || serve.size() != word + 5
        || !serve.get(word + 1).equals("--snapshot")
        || !serve.get(word + 3).equals("--registry")) {
      throw new IOException("print parity requires both stored selectors");
    }
    command.addAll(serve.subList(word + 1, serve.size()));
    Path output = site.resolveSibling("plan.stdout");
    Path errors = site.resolveSibling("plan.stderr");
    Process process =
        new ProcessBuilder(command)
            .directory(site.toFile())
            .redirectOutput(output.toFile())
            .redirectError(errors.toFile())
            .start();
    if (!process.waitFor(LspRuntimeConformance.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
      process.destroyForcibly();
      throw new IOException("planner timed out");
    }
    if (process.exitValue() > 1) {
      throw new IOException("planner failed: " + Files.readString(errors));
    }
    for (String line : Files.readAllLines(output, StandardCharsets.UTF_8)) {
      JsonNode event = JSON.readTree(line);
      if (event.has("findings")) {
        return event.path("findings");
      }
    }
    throw new IOException("planner produced no findings event");
  }
}

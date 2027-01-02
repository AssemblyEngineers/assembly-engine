package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.lsp.LspProtocol;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// A client transcript. The session may refuse the world before reading even initialize.
final class SharedServeRequests {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final Map<String, JsonNode> requests = new LinkedHashMap<>();

  SharedServeRequests(Path root, String snapshot, String registry, String plan, String job)
      throws IOException {
    var initialize = JSON.createObjectNode().put("rootUri", root.toUri().toString());
    initialize
        .putObject("capabilities")
        .putObject("experimental")
        .putObject("ae")
        .put("status", true);
    initialize
        .putObject("initializationOptions")
        .putObject("ae")
        .put("worldFormat", 2)
        .put("world", "town")
        .put("assembly", "bay");
    requests.put("initialize", initialize);
    editor(root, snapshot, registry, plan);
    worker(job);
    requests.put("shutdown", JSON.getNodeFactory().nullNode());
  }

  private void editor(Path root, String snapshot, String registry, String plan) throws IOException {
    String document =
        JSON.createObjectNode()
            .put("uri", root.resolve("bay/design.ae").toUri().toString())
            .toString();
    String position = "\"position\":{\"line\":0,\"character\":6}";
    String at = "{\"textDocument\":" + document + "," + position;
    for (String method : List.of("completion", "hover", "definition", "prepareRename")) {
      add("textDocument/" + method, at + "}");
    }
    add("textDocument/references", at + ",\"context\":{\"includeDeclaration\":true}}");
    add("textDocument/rename", at + ",\"newName\":\"panel\"}");
    add("textDocument/documentSymbol", "{\"textDocument\":" + document + "}");
    add(
        "textDocument/formatting",
        "{\"textDocument\":" + document + ",\"options\":{\"tabSize\":2,\"insertSpaces\":true}}");
    add(
        "textDocument/codeAction",
        "{\"textDocument\":"
            + document
            + ",\"range\":{\"start\":{\"line\":0,\"character\":0},\"end\":{\"line\":0,\"character\":6}},"
            + "\"context\":{\"diagnostics\":[]}}");
    for (String method :
        List.of("ae/status", "ae/context", "ae/elements", "ae/workspace/settings")) {
      add(method, "{}");
    }
    add("ae/setContext", "{\"snapshot\":\"" + snapshot + "\",\"registry\":\"" + registry + "\"}");
    String target = "{\"path\":\"bay/design.ae\",\"start\":{\"line\":0,\"character\":0}}";
    add("ae/workspace/members", target);
    add(
        "ae/workspace/print",
        "{\"target\":" + target + ",\"member\":\"block\",\"value\":\"minecraft:stone\"}");
    String lock = Fingerprint.of(Files.readAllBytes(root.resolve("world.lock"))).digits();
    add("ae/components/compatibility", "{\"lock\":\"" + lock + "\"}");
    add(
        "ae/receipts/compareRollback",
        "{\"plan_id\":\""
            + plan
            + "\",\"server\":\"sandbox\","
            + "\"snapshot\":\""
            + snapshot
            + "\",\"receipts\":[{\"receipt_id\":\"r-000000000002\","
            + "\"rolls_back\":\"r-000000000001\"}]}");
    scene(snapshot, registry);
    kits();
  }

  private void scene(String snapshot, String registry) {
    // A compile identity is normally supplied by ae/status. Startup may prevent even that reply.
    String compile = "0".repeat(64);
    add(
        "ae/elementCells",
        "{\"path\":\"bay/design.ae\",\"start\":{\"line\":0,\"character\":0},"
            + "\"snapshot\":\""
            + compile
            + "\"}");
    String region = "{\"min\":[0,64,0],\"max\":[15,79,15]}";
    add("ae/scene/designCells", "{\"compile\":\"" + compile + "\",\"region\":" + region + "}");
    add(
        "ae/scene/tiles",
        "{\"assets\":\"assets.zip\",\"compile\":null,\"detail\":0,"
            + "\"layers\":[\"world\"],\"region\":"
            + region
            + ",\"registry\":null,\"snapshot\":\""
            + snapshot
            + "\"}");
    add(
        "ae/scene/probeColumns",
        "{\"snapshot\":\"sha256:"
            + snapshot
            + "\",\"registry\":\"sha256:"
            + registry
            + "\",\"columns\":[{\"x\":0,\"z\":0,\"minY\":64,\"maxY\":79}],"
            + "\"blockIds\":[\"minecraft:stone\"]}");
  }

  private void kits() throws IOException {
    String text =
        JSON.writeValueAsString(
            "kit sample { version = 1 roles = { top = \"minecraft:stone\" } legend = { a = top }"
                + " }\n"
                + "section panel { bay = 1 at = [1,1] rows = [\"a\"] }\n");
    add("ae/workspace/kit", "{\"text\":" + text + "}");
    add("ae/workspace/section", "{\"section\":\"panel\",\"text\":" + text + "}");
    add(
        "ae/workspace/paint",
        "{\"sections\":[{\"name\":\"panel\",\"cells\":[[\"top\"]]}],\"text\":" + text + "}");
    add("ae/workspace/kitHeights", "{\"path\":\"bay/data/names.aekit\"}");
  }

  private void worker(String job) {
    add("ae/job/list", "{}");
    add("ae/job/pending", "{}");
    add(
        "ae/job/start",
        "{\"component\":\"fixture.builders\",\"solver\":\"whole\","
            + "\"target\":{\"path\":\"loft/design.ae\",\"start\":{\"line\":0,\"character\":0}}}");
    for (String method : List.of("result", "cancel", "discard")) {
      add("ae/job/" + method, "{\"job\":\"" + job + "\"}");
    }
    add("ae/tool/list", "{}");
    add(
        "ae/tool/begin",
        "{\"component\":\"fixture.builders\",\"tool\":\"shape\","
            + "\"target\":{\"path\":\"loft/design.ae\",\"start\":{\"line\":0,\"character\":0}}}");
    add(
        "ae/tool/scratch",
        "{\"component\":\"fixture.builders\",\"tool\":\"shape\","
            + "\"path\":\"loft/design.ae\",\"kind\":\"stamp\",\"name\":\"sample\"}");
    String session = "{\"session\":\"1\"";
    String point = session + ",\"handle\":\"edge\",\"index\":0";
    for (String method : List.of("move", "insert")) {
      add("ae/tool/" + method, point + ",\"position\":[1,64,1]}");
    }
    add("ae/tool/remove", point + "}");
    add("ae/tool/pick", session + ",\"pick\":\"targets\",\"elements\":[\"a\"]}");
    add("ae/tool/range", session + ",\"range\":\"size\",\"from\":\"1\",\"to\":\"2\"}");
    String gesture =
        session + ",\"gesture\":{\"type\":\"sequence\",\"points\":[[0,64,0],[1,64,1]]}}";
    add("ae/tool/gesture", gesture);
    add("ae/tool/preview-sequence", gesture);
    add("ae/tool/commit", session + "}");
    add("ae/tool/cancel", session + "}");
  }

  private void add(String method, String params) {
    assertTrue(requests.put(method, JSON.readTree(params)) == null, method);
  }

  /// The three dispatchers share no runtime registry. Compare the wire names they use, including
  /// worker operations, and distinguish the notifications which never have request IDs.
  void checkInventory(Path engine) throws IOException {
    var methods = new TreeSet<String>();
    var names =
        Pattern.compile("\"(initialize|shutdown|(?:ae|textDocument|workspace)/[a-zA-Z/-]+)\"");
    for (String module : Set.of("cli", "lsp", "serve")) {
      try (var files = Files.walk(engine.resolve(module + "/src/main/java"))) {
        for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
          var found = names.matcher(Files.readString(file));
          while (found.find()) methods.add(found.group(1));
        }
      }
    }
    methods.removeAll(
        Set.of(
            "ae/job/",
            "ae/tool/",
            "ae/compile/stopped",
            "ae/worker/stopped",
            "ae/resync",
            "ae/job/progress",
            "ae/tool/preview",
            "textDocument/publishDiagnostics",
            "textDocument/didOpen",
            "textDocument/didChange",
            "textDocument/didSave",
            "textDocument/didClose",
            "workspace/didChangeWatchedFiles"));
    assertEquals(methods, new TreeSet<>(requests.keySet()));
  }

  Map<Integer, String> frame(ByteArrayOutputStream bytes, boolean serve) throws IOException {
    var ids = new LinkedHashMap<Integer, String>();
    for (var request : requests.entrySet()) {
      String method = request.getKey();
      if (!serve && !Set.of("initialize", "shutdown").contains(method)) continue;
      int id = ids.size() + 1;
      ids.put(id, method);
      var call = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", method);
      call.set("params", request.getValue());
      LspProtocol.write(bytes, JSON.writeValueAsBytes(call));
      if (method.equals("initialize")) notify(bytes, "initialized");
    }
    notify(bytes, "exit");
    return ids;
  }

  private static void notify(ByteArrayOutputStream bytes, String method) throws IOException {
    var note = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method);
    if (method.equals("initialized")) note.putObject("params");
    LspProtocol.write(bytes, JSON.writeValueAsBytes(note));
  }
}

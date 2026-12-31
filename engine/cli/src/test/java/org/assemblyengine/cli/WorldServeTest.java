package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.lsp.LspProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;

/// A matching identity cannot authorize a different workspace folder.
class WorldServeTest {
  @TempDir Path root;

  @Test
  void serveKeepsProtocolOutputEmptyForAnInvalidHeaderEvenWithJson() throws IOException {
    createWorld();
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 9 }");
    var output = new ByteArrayOutputStream();
    var error = new ByteArrayOutputStream();
    int status =
        Ae.run(List.of("--json", "serve"), root, new PrintStream(output), new PrintStream(error));
    assertEquals(1, status);
    assertEquals(0, output.size());
    assertTrue(error.toString(StandardCharsets.UTF_8).contains("error[AE2004]"));
  }

  @Test
  void reportsAHeaderFindingBeforeOpeningTheEditor() throws IOException {
    createWorld();
    Files.writeString(root.resolve("world.ae"), "world hall {\n  format = 2\n  language = 9\n}");
    var input = new ByteArrayOutputStream();
    var output = new ByteArrayOutputStream();
    String request =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"rootUri\":\""
            + root.toUri()
            + "\"}}";
    LspProtocol.write(input, request.getBytes(StandardCharsets.UTF_8));
    LspProtocol.write(
        input, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}".getBytes(StandardCharsets.UTF_8));
    var streams =
        new Ae.Output(
            new PrintStream(output, true, StandardCharsets.UTF_8),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
            Ansi.OFF);
    assertEquals(
        1, Ae.run(List.of("lsp"), root, new ByteArrayInputStream(input.toByteArray()), streams));
    var replies = new ByteArrayInputStream(output.toByteArray());
    var response =
        (ReadResult.Accepted) CanonicalJson.read(LspProtocol.read(replies).orElseThrow());
    var error = (JsonObject) ((JsonObject) response.value()).members().get("error");
    assertEquals(new JsonInteger(-32602), error.members().get("code"));
    var message = ((JsonString) error.members().get("message")).value();
    assertTrue(message.contains("AE2004 at world.ae:3:14"), message);
    assertTrue(LspProtocol.read(replies).isEmpty());
  }

  @Test
  void rejectsAChangedFolderBeforeOpeningAnySessionStorage() throws IOException {
    createWorld();
    var input = new ByteArrayOutputStream();
    var output = new ByteArrayOutputStream();
    String request =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"rootUri\":\""
            + root.resolve("bay").toUri()
            + "\","
            + "\"initializationOptions\":{\"ae\":{\"worldFormat\":2,\"world\":\"hall\",\"assembly\":\"bay\"}}}}";
    LspProtocol.write(input, request.getBytes(StandardCharsets.UTF_8));
    LspProtocol.write(
        input, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}".getBytes(StandardCharsets.UTF_8));
    var streams =
        new Ae.Output(
            new PrintStream(output, true, StandardCharsets.UTF_8),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
            Ansi.OFF);
    assertEquals(
        1, Ae.run(List.of("serve"), root, new ByteArrayInputStream(input.toByteArray()), streams));
    var replies = new ByteArrayInputStream(output.toByteArray());
    var response =
        (ReadResult.Accepted) CanonicalJson.read(LspProtocol.read(replies).orElseThrow());
    var error = (JsonObject) ((JsonObject) response.value()).members().get("error");
    assertEquals(new JsonString("Invalid params"), error.members().get("message"));
    assertTrue(LspProtocol.read(replies).isEmpty());
    assertFalse(Files.exists(root.resolve(".ae")));
    assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
  }

  /// The editor can initialize without Studio options, but never gains the Studio job protocol.
  @Test
  void directEditorsValidateExplicitWorldIdentityAndCannotStartJobs() throws IOException {
    createWorld();
    var input = new ByteArrayOutputStream();
    var output = new ByteArrayOutputStream();
    String prefix =
        "{\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{\"rootUri\":\""
            + root.toUri()
            + "\"";
    for (String message :
        List.of(
            prefix
                + ",\"initializationOptions\":{\"ae\":{\"worldFormat\":2,\"world\":\"other\",\"assembly\":\"bay\"}}},\"id\":1}",
            prefix + "},\"id\":2}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}",
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/job/start\",\"params\":{}}",
            "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"shutdown\",\"params\":null}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}")) {
      LspProtocol.write(input, message.getBytes(StandardCharsets.UTF_8));
    }
    var streams =
        new Ae.Output(
            new PrintStream(output, true, StandardCharsets.UTF_8),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
            Ansi.OFF);
    assertEquals(
        0, Ae.run(List.of("lsp"), root, new ByteArrayInputStream(input.toByteArray()), streams));
    var replies = new ByteArrayInputStream(output.toByteArray());
    var responses = new java.util.LinkedHashMap<JsonValue, JsonObject>();
    while (replies.available() > 0) {
      var parsed =
          (ReadResult.Accepted) CanonicalJson.read(LspProtocol.read(replies).orElseThrow());
      var message = (JsonObject) parsed.value();
      if (message.members().containsKey("id")) responses.put(message.members().get("id"), message);
    }
    assertEquals(
        new JsonInteger(-32602),
        ((JsonObject) responses.get(new JsonInteger(1)).members().get("error"))
            .members()
            .get("code"));
    assertTrue(responses.get(new JsonInteger(2)).members().containsKey("result"));
    assertEquals(
        new JsonInteger(-32601),
        ((JsonObject) responses.get(new JsonInteger(3)).members().get("error"))
            .members()
            .get("code"));
    assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
  }

  /// Prepare a valid world without any generated session data.
  private void createWorld() throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
  }
}

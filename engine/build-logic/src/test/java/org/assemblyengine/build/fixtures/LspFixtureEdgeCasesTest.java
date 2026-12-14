package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.reference.ReferenceJson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class LspFixtureEdgeCasesTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();

  @TempDir Path temp;

  @Test
  void malformedTurnCountsAreReportedBeforeNumericConversion() throws IOException {
    Files.createDirectory(temp.resolve("site"));
    Files.writeString(temp.resolve("case.txt"), "Verifies `R-LSP-9`.\n");
    Files.writeString(
        temp.resolve("scenario.json"),
        """
        {"base":[],"turns":[{"client":9223372036854775808,"server":"bad"}]}
        """);
    Files.createFile(temp.resolve("client.jsonl"));
    Files.createFile(temp.resolve("server.jsonl"));

    var findings = LspFixtures.checkCase(REPOSITORY, temp, _ -> JSON.createObjectNode());
    assertEquals(
        List.of("turn message counts must be nonnegative integers"),
        findings.stream().map(Finding::message).toList());
  }

  @Test
  void malformedSelectorTakesPrecedenceOverAnUnresolvedSelector()
      throws IOException, ReferenceJson.Refused {
    Path registry = Files.createDirectories(temp.resolve("site/.ae/registry"));
    String first = "ab" + "1".repeat(62);
    String second = "ab" + "2".repeat(62);
    Files.createFile(registry.resolve(second + ".json"));
    Files.createFile(registry.resolve(first + ".json"));
    Files.writeString(temp.resolve("case.txt"), "Verifies `R-LSP-141`.\n");
    Files.writeString(
        temp.resolve("scenario.json"), "{\"base\":[],\"turns\":[{\"client\":3,\"server\":3}]}\n");
    Files.writeString(
        temp.resolve("client.jsonl"),
        """
        {"id":1,"jsonrpc":"2.0","method":"initialize","params":{"rootUri":"file:///site"}}
        {"id":2,"jsonrpc":"2.0","method":"ae/setContext","params":{"registry":"sha256:ab","snapshot":"ff"}}
        {"id":3,"jsonrpc":"2.0","method":"ae/setContext","params":{"registry":17,"snapshot":"ff"}}
        """);
    var initialized = JSON.createObjectNode().put("id", 1).put("jsonrpc", "2.0");
    initialized.set("result", LspFixtures.capabilities(LspFixtures.Encoding.UTF16));
    String reply =
        new String(
            ReferenceJson.write(ReferenceJson.parse(JSON.writeValueAsBytes(initialized))),
            StandardCharsets.UTF_8);
    String errors =
        """
        {"error":{"code":-32803,"data":{"problems":[{"candidates":[],"cause":"unknown","input":"snapshot","selector":"ff"},{"candidates":["%s","%s"],"cause":"ambiguous","input":"registry","selector":"ab"}]},"message":"Context rejected"},"id":2,"jsonrpc":"2.0"}
        {"error":{"code":-32602,"message":"Invalid params"},"id":3,"jsonrpc":"2.0"}
        """
            .formatted(first, second);
    Files.writeString(temp.resolve("server.jsonl"), reply + "\n" + errors);

    var findings =
        LspFixtures.checkCase(
            REPOSITORY,
            temp,
            _ -> {
              throw new AssertionError("this transcript has no compile barrier");
            });
    assertEquals(List.of(), findings);
  }

  @Test
  void referenceCompletionAndHoverPreserveQuotedAndBareSpellings() throws IOException {
    Files.writeString(temp.resolve("site.ae"), "site hall { uses = [\"fixture.shapes\"] }\n");
    String declaration = "plinth podium { at = { min = [1, 0, 0] max = [1, 0, 0] } level = 1 }\n";
    Files.writeString(temp.resolve("podium.ae"), declaration);
    var editor =
        new LspEditorFixtures(
            new LspEditorFixtures.Inputs(REPOSITORY, temp, LspFixtures.language(REPOSITORY), true));

    JsonNode completion =
        JSON.readTree(
            """
            {"isIncomplete":false,"items":[{"label":"podium","kind":18,"detail":"plinth"}]}
            """);
    for (String quote : List.of("", "\"")) {
      String incomplete = "shadow bust { mode = 0 on = " + quote + "po";
      assertEquals(completion, editorAnswer(editor, "completion", incomplete, incomplete.length()));
    }

    String bare = "shadow bust { mode = 0 on = podium }";
    String quoted = "shadow bust { mode = 0 on = \"podium\" }";
    assertEquals("plinth podium", hoverTitle(editor, bare));
    assertEquals("plinth podium", hoverTitle(editor, quoted));

    Files.writeString(temp.resolve("duplicate.ae"), declaration);
    assertEquals("podium", hoverTitle(editor, bare));
    assertEquals("\"podium\"", hoverTitle(editor, quoted));
  }

  @Test
  void anUnusableLockDoesNotIdentifyAnyJarBytes() throws IOException {
    Files.writeString(
        temp.resolve("case.json"),
        """
        {"requirements":["R-LSP-123"],"events":[
          {"op":"capture","lock":"absent","jar":"original","fingerprint":"absent","generation":"g1","outcome":"empty","required":["g1"]},
          {"op":"capture","lock":"absent","jar":"changed","fingerprint":"absent","generation":"g1","outcome":"empty","required":["g1"]},
          {"op":"capture","lock":"invalid","jar":"absent","fingerprint":"invalid","generation":"g2","outcome":"AE8005:not_a_value","required":["g2"]},
          {"op":"capture","lock":"invalid","jar":"original","fingerprint":"invalid","generation":"g2","outcome":"AE8005:not_a_value","required":["g2"]}
        ]}
        """);

    assertEquals(List.of(), LspLifetimeFixtures.check(temp, Set.of("R-LSP-123"), new HashSet<>()));
  }

  private String hoverTitle(LspEditorFixtures editor, String text) throws IOException {
    return editorAnswer(editor, "hover", text, text.indexOf("podium"))
        .path("contents")
        .path("value")
        .asString();
  }

  private JsonNode editorAnswer(LspEditorFixtures editor, String method, String text, int cursor)
      throws IOException {
    Files.writeString(temp.resolve("edit.ae"), text);
    var request = JSON.createObjectNode().put("method", "textDocument/" + method);
    var params = request.putObject("params");
    params.putObject("position").put("line", 0).put("character", cursor);
    params.putObject("textDocument").put("uri", "file:///site/edit.ae");
    return editor.answer(request);
  }
}

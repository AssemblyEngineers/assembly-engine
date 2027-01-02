package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.workspace.EditorContext;
import org.junit.jupiter.api.Test;

/// Tests initialization site and position encoding selection.
class InitializeTest {
  @Test
  void selectsTheSingleFolderAndPrefersUtf32() {
    var folder = new JsonObject(Map.of("uri", new JsonString(SiteFolder.URI + "/folder")));
    var general =
        new JsonObject(
            Map.of(
                "positionEncodings",
                new JsonArray(List.of(new JsonString("utf-16"), new JsonString("utf-32")))));
    var params =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString("file:///ignored"),
                "workspaceFolders",
                new JsonArray(List.of(folder)),
                "capabilities",
                new JsonObject(Map.of("general", general))));

    assertEquals(
        new Initialize.Selection(
            SiteFolder.PATH.resolve("folder"), Encoding.UTF32, EditorWorkspaceTest.PLAIN_CLIENT),
        Initialize.read(params).orElseThrow());
    assertEquals(
        new JsonString("utf-32"),
        capabilities(Initialize.RenamePreparation.UNSTATED).members().get("positionEncoding"));
  }

  @Test
  void offersRenameOptionsOnlyToAClientThatStatesPrepareSupport() {
    var options = new JsonObject(Map.of("prepareProvider", JsonBoolean.TRUE));
    assertEquals(
        options, capabilities(Initialize.RenamePreparation.STATED).members().get("renameProvider"));
    assertEquals(
        JsonBoolean.TRUE,
        capabilities(Initialize.RenamePreparation.UNSTATED).members().get("renameProvider"));

    assertEquals(Initialize.RenamePreparation.STATED, preparation(JsonBoolean.TRUE));
    // Anything but the value true states nothing.
    for (JsonValue stated : List.of(JsonBoolean.FALSE, new JsonString("true"), JsonNull.NULL)) {
      assertEquals(Initialize.RenamePreparation.UNSTATED, preparation(stated), stated.toString());
    }
    var rename = new JsonObject(Map.of());
    assertEquals(Initialize.RenamePreparation.UNSTATED, preparation("rename", rename));
  }

  private static JsonObject capabilities(Initialize.RenamePreparation preparation) {
    return (JsonObject)
        Initialize.result(Encoding.UTF32, preparation).members().get("capabilities");
  }

  /// What a client whose `textDocument.rename.prepareSupport` is the value states.
  private static Initialize.RenamePreparation preparation(JsonValue support) {
    return preparation("rename", new JsonObject(Map.of("prepareSupport", support)));
  }

  private static Initialize.RenamePreparation preparation(String capability, JsonValue value) {
    var capabilities =
        new JsonObject(Map.of("textDocument", new JsonObject(Map.of(capability, value))));
    var params =
        new JsonObject(
            Map.of("rootUri", new JsonString(SiteFolder.URI), "capabilities", capabilities));
    return Initialize.read(params).orElseThrow().client().rename();
  }

  @Test
  void rejectsInvalidFolderListsAndNonFileUris() {
    var empty =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString(SiteFolder.URI),
                "workspaceFolders",
                new JsonArray(List.of())));
    var nonFile = new JsonObject(Map.of("rootUri", new JsonString("https://example.com/site")));
    var root = new JsonObject(Map.of("rootUri", new JsonString(SiteFolder.URI)));

    assertTrue(Initialize.read(empty).isEmpty());
    assertTrue(Initialize.read(nonFile).isEmpty());
    assertEquals(
        new Initialize.Selection(SiteFolder.PATH, Encoding.UTF16, EditorWorkspaceTest.PLAIN_CLIENT),
        Initialize.read(root).orElseThrow());
  }

  @Test
  void readsTheStartingContextMarkupAndStatusOptIn() {
    var context =
        new JsonObject(
            Map.of("snapshot", new JsonString("sha256:bda5"), "registry", JsonNull.NULL));
    var options = new JsonObject(Map.of("ae", new JsonObject(Map.of("context", context))));
    var hover =
        new JsonObject(
            Map.of(
                "contentFormat",
                new JsonArray(List.of(new JsonString("markdown"), new JsonString("plaintext")))));
    var capabilities =
        new JsonObject(
            Map.of(
                "textDocument",
                new JsonObject(Map.of("hover", hover)),
                "experimental",
                new JsonObject(Map.of("ae", new JsonObject(Map.of("status", JsonBoolean.TRUE))))));
    var params =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString(SiteFolder.URI),
                "initializationOptions",
                options,
                "capabilities",
                capabilities));

    Initialize.Client client = Initialize.read(params).orElseThrow().client();

    assertEquals(
        new EditorContext.Request(
            new EditorContext.Select(new DigestPrefix("bda5")), new EditorContext.Clear()),
        client.context());
    assertEquals(Initialize.Markup.MARKDOWN, client.hover());
    assertEquals(EditorWorkspace.StatusNotifications.SEND, client.status());
  }

  @Test
  void prefersPlaintextWhenTheClientListsItFirstAndRefusesAMalformedContext() {
    var hover =
        new JsonObject(
            Map.of(
                "contentFormat",
                new JsonArray(List.of(new JsonString("plaintext"), new JsonString("markdown")))));
    var plain =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString(SiteFolder.URI),
                "capabilities",
                new JsonObject(Map.of("textDocument", new JsonObject(Map.of("hover", hover))))));
    var badSelector =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString(SiteFolder.URI),
                "initializationOptions",
                new JsonObject(
                    Map.of(
                        "ae",
                        new JsonObject(
                            Map.of(
                                "context",
                                new JsonObject(
                                    Map.of("snapshot", new JsonString("not-a-digest")))))))));

    assertEquals(
        Initialize.Markup.PLAINTEXT, Initialize.read(plain).orElseThrow().client().hover());
    assertTrue(Initialize.read(badSelector).isEmpty());
  }

  @Test
  void retainsDotSegmentsThatMayFollowASymbolicLink() {
    var root = new JsonObject(Map.of("rootUri", new JsonString(SiteFolder.URI + "/link/../other")));

    assertEquals(
        SiteFolder.PATH.resolve("link/../other"), Initialize.read(root).orElseThrow().site());
  }

  @Test
  void confidenceRequiresTheBooleanTrue() {
    for (JsonValue flag : List.of(JsonBoolean.FALSE, JsonNull.NULL, new JsonString("true"))) {
      var ae = new JsonObject(Map.of("fixConfidence", flag));
      var experimental = new JsonObject(Map.of("ae", ae));
      var params =
          new JsonObject(
              Map.of(
                  "rootUri",
                  new JsonString(SiteFolder.URI),
                  "capabilities",
                  new JsonObject(Map.of("experimental", experimental))));
      assertFalse(Initialize.read(params).orElseThrow().client().fixConfidence());
    }
  }

  @Test
  void advertisesExactlyTheFixedCapabilities() {
    String expected =
        "{\"capabilities\":{\"codeActionProvider\":{\"codeActionKinds\":[\"quickfix\"]},\"completionProvider\":{},\"definitionProvider\":true,\"documentFormattingProvider\":true,\"documentSymbolProvider\":true,\"experimental\":{\"ae\":{\"context\":true,\"diagnosticDetails\":true,\"fixConfidence\":true,\"protocol\":1,\"status\":true}},\"hoverProvider\":true,\"positionEncoding\":\"utf-32\",\"referencesProvider\":true,\"renameProvider\":true,\"textDocumentSync\":{\"change\":1,\"openClose\":true,\"save\":true}}}";
    var accepted =
        (ReadResult.Accepted) CanonicalJson.readValue(expected.getBytes(StandardCharsets.UTF_8));

    assertEquals(
        accepted.value(), Initialize.result(Encoding.UTF32, Initialize.RenamePreparation.UNSTATED));
  }
}

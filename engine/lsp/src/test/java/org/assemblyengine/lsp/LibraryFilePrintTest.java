package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorInputs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An editor's print of a data member that names a file of a locked library looks the library's id
/// up in what the compile retained.
class LibraryFilePrintTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));

  @TempDir Path site;

  @Test
  void printsADataMemberThatNamesALibrarysFile() throws Exception {
    // The lowering fixtures' site and its component, with the library of the plan case over it.
    for (Path fixture :
        List.of(
            FIXTURES.resolve("lowering/base/site"),
            FIXTURES.resolve("plan/planned-data-file-library/site"))) {
      lay(fixture);
    }

    try (var client = new FramedEditorClient(EditorInputs.NONE)) {
      client.write(
          json(
              "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"capabilities\":{},\"rootUri\":\""
                  + site.toUri()
                  + "\"}}"));
      client.read();
      client.write(JsonRpc.notification("initialized"));
      client.write(
          json(
              "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/workspace/print\",\"params\":{\"target\":{\"path\":\"reader.ae\",\"start\":{\"line\":0,\"character\":0}},\"member\":\"data\",\"value\":\"fixture.tablets:tablet.txt\"}}"));

      JsonObject response = client.read();
      while (!new JsonInteger(2).equals(response.members().get("id"))) {
        response = client.read();
      }

      var result =
          assertInstanceOf(JsonObject.class, response.members().get("result"), response::toString);
      assertEquals(new JsonString("\"fixture.tablets:tablet.txt\""), result.members().get("text"));
    }
  }

  private void lay(Path fixture) throws IOException {
    try (var paths = Files.walk(fixture)) {
      for (Path source : paths.filter(Files::isRegularFile).toList()) {
        Path target = site.resolve(fixture.relativize(source).toString());
        Files.createDirectories(target.getParent());
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  private static JsonObject json(String text) {
    var read = CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8));
    return (JsonObject) assertInstanceOf(ReadResult.Accepted.class, read).value();
  }
}

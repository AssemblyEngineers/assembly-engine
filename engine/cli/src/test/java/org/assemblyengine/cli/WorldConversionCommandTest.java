package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercise the actual public command words on an original site and its converted world.
class WorldConversionCommandTest {
  @TempDir Path root;
  private final ByteArrayOutputStream errors = new ByteArrayOutputStream();

  /// Redirected logs contain only the checkpoints and the last count.
  @Test
  void limitsUpdatesWhenOnlyStandardErrorIsRedirected() {
    var output = new PrintStream(errors, true, StandardCharsets.UTF_8);
    var redirected = WorldConversionCommand.counter(output);
    for (int done = 1; done <= 501; done++) redirected.reached(done, 501);
    assertEquals("entries 250 of 501\nentries 500 of 501\nentries 501 of 501\n", stderr());
  }

  /// A piped JSON result must stay separate from diagnostics across a checkpoint.
  @Test
  void reportsStationaryInputsAcrossTheCheckpointWithPipedJson() throws IOException {
    Files.writeString(
        root.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.createFile(Files.createDirectories(root.resolve(".ae/index")).resolve("lock"));
    for (int index = 0; index < 246; index++)
      Files.createDirectories(root.resolve("data/item" + index));
    var preview = run(0, "convert", "--assembly", "bay", "--preview", "--json");
    assertEquals(251, inputCount(preview));
    String digest = ((JsonString) preview.members().get("fingerprint")).value();
    run(0, "--json", "convert", "--assembly", "bay", "--confirm", digest);
    assertEquals("entries 250 of 251\nentries 251 of 251\n", stderr());
    var undo = run(0, "--json", "undo-conversion", "--preview");
    String reverse = ((JsonString) undo.members().get("fingerprint")).value();
    run(0, "--json", "undo-conversion", "--confirm", reverse);
    int converted = inputCount(undo);
    assertTrue(stderr().endsWith("entries " + converted + " of " + converted + "\n"));
  }

  /// Confirmations are operation-specific, and a later edit blocks a file-only undo.
  @Test
  void previewsConfirmsAndRefusesAChangedWorld() throws IOException {
    Files.writeString(
        root.resolve("site.ae"),
        """
        site hall {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, -64, 0] max = [63, 319, 63] }
        }
        """);
    var preview = run(0, "convert", "--assembly", "bay", "--preview", "--json");
    assertSamePreview(preview, run(0, "--json", "convert", "--assembly", "bay", "--preview"));
    assertFalse(Files.exists(root.resolve(".ae")));
    String digest = ((JsonString) preview.members().get("fingerprint")).value();
    int inputs = inputCount(preview);
    assertEquals("", stderr());
    assertTrue(
        invoke(0, "convert", "--assembly", "bay", "--preview")
            .startsWith("entries " + inputs + "\n"));
    assertEquals("", stderr());
    run(1, "convert", "--assembly", "bay", "--confirm", "stale", "--json");
    assertEquals("", stderr());
    run(0, "convert", "--assembly", "bay", "--confirm", digest, "--json");
    assertEquals("entries " + inputs + " of " + inputs + "\n", stderr());
    assertTrue(Files.isRegularFile(root.resolve("world.ae")));
    assertEquals(
        """
        assembly bay {
          dimension = "minecraft:overworld"
          bounds = { min = [0, -64, 0] max = [63, 319, 63] }
        }
        """,
        Files.readString(root.resolve("bay/assembly.ae")));
    invoke(0, "fmt", "--check");
    var undo = run(0, "undo-conversion", "--preview", "--json");
    invoke(0, "fmt");
    assertSamePreview(undo, run(0, "--json", "undo-conversion", "--preview"));
    String reverse = ((JsonString) undo.members().get("fingerprint")).value();
    int converted = inputCount(undo);
    assertTrue(invoke(0, "undo-conversion", "--preview").startsWith("entries " + converted + "\n"));
    assertEquals("", stderr());
    Files.writeString(root.resolve("bay/part.ae"), "cells extra {}");
    run(1, "undo-conversion", "--confirm", reverse);
    assertEquals("", stderr());
    assertTrue(Files.isRegularFile(root.resolve("bay/part.ae")));
    Files.delete(root.resolve("bay/part.ae"));
    run(0, "undo-conversion", "--confirm", reverse);
    assertEquals("entries " + converted + " of " + converted + "\n", stderr());
    assertTrue(Files.isRegularFile(root.resolve("site.ae")));
    assertFalse(Files.exists(root.resolve(".ae-world")));
    var recovery = run(0, "recover", "--json");
    assertEquals(recovery, run(0, "--json", "recover"));
    assertEquals("", stderr());
  }

  /// Recovery fails before it can produce a result, so the failure itself must use JSON.
  @Test
  void reportsMissingRootAsOneJsonFailureWithEitherFlagPosition() throws IOException {
    Files.delete(root);
    var global = run(4, "--json", "recover");
    assertEquals(new JsonString("failed"), global.members().get("event"));
    assertEquals(
        new JsonString("io"), ((JsonObject) global.members().get("fault")).members().get("kind"));
    assertEquals("", stderr());
    assertEquals(global, run(4, "recover", "--json"));
    assertEquals("", stderr());
  }

  /// Available space can change between invocations without changing the preview.
  private static void assertSamePreview(JsonObject first, JsonObject second) {
    assertEquals(first.members().get("preview"), second.members().get("preview"));
    assertEquals(first.members().get("fingerprint"), second.members().get("fingerprint"));
    for (var result : List.of(first, second)) {
      var fields = result.members();
      assertEquals(JsonNull.NULL, fields.get("server"));
      assertEquals(new JsonArray(List.of()), fields.get("client_refusals"));
      var space = fields.get("free_bytes");
      assertTrue(
          space == JsonNull.NULL || (space instanceof JsonInteger bytes && bytes.value() >= 0));
    }
  }

  private static int inputCount(JsonObject result) {
    var preview = (JsonObject) result.members().get("preview");
    assertEquals(
        new JsonString(Fingerprint.of(preview).text()), result.members().get("fingerprint"));
    return ((JsonObject) preview.members().get("inputs")).members().size();
  }

  private String stderr() {
    return errors.toString(StandardCharsets.UTF_8);
  }

  /// Require a single canonical object and the result's matching exit status.
  private JsonObject run(int status, String... words) {
    var text = invoke(status, words);
    assertTrue(text.endsWith("\n"));
    return (JsonObject)
        ((ReadResult.Accepted)
                CanonicalJson.read(
                    text.substring(0, text.length() - 1).getBytes(StandardCharsets.UTF_8)))
            .value();
  }

  /// Keep diagnostics separate so a progress update cannot hide in the JSON stream.
  private String invoke(int status, String... words) {
    errors.reset();
    var arguments = new java.util.ArrayList<>(List.of(words));
    if (!arguments.getFirst().equals("fmt")) {
      arguments.add(arguments.getFirst().equals("--json") ? 1 : 0, "world");
    }
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    var error = new PrintStream(errors, true, StandardCharsets.UTF_8);
    assertEquals(status, Ae.run(arguments, root, output, error), stderr());
    return bytes.toString(StandardCharsets.UTF_8);
  }
}

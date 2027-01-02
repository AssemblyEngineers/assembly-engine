package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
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
    var format =
        (ReadResult.Accepted)
            CanonicalJson.read(Files.readAllBytes(root.resolve(".ae-world/format.json")));
    assertEquals(new JsonArray(List.of()), ((JsonObject) format.value()).members().get("features"));
    assertEquals("entries 250 of 251\nentries 251 of 251\n", stderr());
    var undo = run(0, "--json", "undo-conversion", "--preview");
    String reverse = ((JsonString) undo.members().get("fingerprint")).value();
    run(0, "--json", "undo-conversion", "--confirm", reverse);
    int converted = inputCount(undo);
    assertTrue(stderr().endsWith("entries " + converted + " of " + converted + "\n"));
  }

  @Test
  void refusesAnUnclosedSiteHeaderAtTheEndOfTheFile() throws IOException {
    String source =
        """
        site hillside {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0,0,0] max = [1,1,1] }
        """;
    Files.writeString(root.resolve("site.ae"), source);
    var text = invoke(1, "convert", "--assembly", "teahouse", "--preview");
    assertTrue(
        text.contains(
            "Refusal at site.ae  AE1001 (line 5, column 1) Expected `}` to close `hillside`."),
        text);
    assertTrue(text.contains("help: Add the missing `}`"), text);
    assertFalse(text.contains("--confirm"), text);
    var result = run(1, "convert", "--assembly", "teahouse", "--preview", "--json");
    assertSamePreview(result, run(1, "--json", "convert", "--assembly", "teahouse", "--preview"));
    var preview = (JsonObject) result.members().get("preview");
    var refusals = (JsonArray) preview.members().get("refusals");
    assertEquals(1, refusals.elements().size());
    var refusal = (JsonObject) refusals.elements().getFirst();
    var reason = ((JsonString) refusal.members().get("reason")).value();
    assertEquals(
        Map.of("path", new JsonString("site.ae"), "reason", new JsonString(reason)),
        refusal.members());
    assertTrue(text.contains("Refusal at site.ae  " + reason + "\n"), text);
    assertEquals(new JsonArray(List.of()), preview.members().get("moves"));
    assertEquals(new JsonArray(List.of()), preview.members().get("create"));
    assertEquals(new JsonArray(List.of()), preview.members().get("remove"));
    assertEquals(1, inputCount(result));
    String digest = ((JsonString) result.members().get("fingerprint")).value();
    assertEquals(
        "refused. site.ae  " + reason + "\n",
        invoke(1, "convert", "--assembly", "teahouse", "--confirm", digest));
    assertEquals(
        new JsonObject(
            Map.of(
                "status",
                new JsonString("refused"),
                "reason",
                new JsonString("site.ae  " + reason))),
        run(1, "convert", "--assembly", "teahouse", "--confirm", digest, "--json"));
    assertEquals("", stderr());
    try (var files = Files.list(root)) {
      assertEquals(List.of(root.resolve("site.ae")), files.toList());
    }
    assertEquals(source, Files.readString(root.resolve("site.ae")));
  }

  @Test
  void refusesOtherHeaderFindingsBeforeCreatingLocks() throws IOException {
    var header = root.resolve("site.ae");
    Files.write(header, new byte[] {(byte) 0xff});
    assertHeaderRefusal("AE1001 (line 1, column 1)");
    Files.writeString(header, "world hall {}");
    assertHeaderRefusal("AE2002 (line 1, column 1)");
    Files.writeString(header, "site hall {}");
    assertHeaderRefusal("AE2003 (line 1, column 1)");
    Files.writeString(header, "");
    assertHeaderRefusal("AE2001 (line 1, column 1)");
    Files.writeString(header, "site hall {}\nsite other {}");
    assertHeaderRefusal("AE2001 (line 2, column 1)");
  }

  private void assertHeaderRefusal(String finding) {
    var text = invoke(1, "convert", "--assembly", "bay", "--preview");
    assertTrue(text.contains("Refusal at site.ae  " + finding), text);
    assertFalse(text.contains("--confirm"), text);
    assertTrue(invoke(1, "convert", "--assembly", "bay", "--confirm", "stale").contains(finding));
    assertEquals("", stderr());
    assertFalse(Files.exists(root.resolve(".ae")));
    assertFalse(Files.exists(root.resolve("world.ae")));
  }

  @Test
  void undoConfirmationKeepsTheWorldOpenRefusal() throws IOException {
    Files.writeString(root.resolve("world.ae"), "");
    String reason = "Expected exactly one world block.";
    assertEquals("refused. " + reason + "\n", invoke(1, "undo-conversion", "--confirm", "stale"));
    assertEquals(
        new JsonObject(
            Map.of("status", new JsonString("refused"), "reason", new JsonString(reason))),
        run(1, "undo-conversion", "--confirm", "stale", "--json"));
    assertEquals("", stderr());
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
    var text = invoke(0, "convert", "--assembly", "bay", "--preview");
    assertTrue(text.startsWith("entries " + inputs + "\n"));
    assertTrue(text.contains("Files moved 0, created 5, removed 1\n"), text);
    assertTrue(text.contains("No blocks or server records will change."));
    assertTrue(
        text.contains(
            "Undo restores files only and ends at the first change to the world's files, including a design edit. Opening the world doesn't count."));
    assertTrue(text.contains("Warning at .ae  Plan comparison requires"));
    assertTrue(text.endsWith("ae world convert --assembly bay --confirm " + digest + "\n"));
    assertEquals("", stderr());
    assertEquals(
        "refused. Preview changed. Review it again.\n",
        invoke(1, "convert", "--assembly", "bay", "--confirm", "stale"));
    assertEquals("", stderr());
    assertEquals(
        "converted. The converted world is ready.\n",
        invoke(0, "convert", "--assembly", "bay", "--confirm", digest));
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
    var restore = invoke(0, "undo-conversion", "--preview");
    assertTrue(restore.startsWith("entries " + converted + "\n"));
    assertTrue(
        restore.contains(
            "Undo ends at the first change to the world's files, including a design edit. Opening the world doesn't count."));
    assertTrue(restore.endsWith("ae world undo-conversion --confirm " + reverse + "\n"));
    assertEquals("", stderr());
    Files.writeString(root.resolve("bay/part.ae"), "cells extra {}");
    var blocked = invoke(1, "undo-conversion", "--preview");
    assertTrue(blocked.contains("Refusal at bay/part.ae  Changed since conversion."), blocked);
    assertFalse(blocked.contains("--confirm"));
    assertEquals(
        "refused. Preview changed. Review it again.\n",
        invoke(1, "undo-conversion", "--confirm", reverse));
    assertEquals("", stderr());
    assertTrue(Files.isRegularFile(root.resolve("bay/part.ae")));
    Files.delete(root.resolve("bay/part.ae"));
    assertEquals(
        "restored. Original files restored. Blocks and server records are unchanged.\n",
        invoke(0, "undo-conversion", "--confirm", reverse));
    assertEquals("entries " + converted + " of " + converted + "\n", stderr());
    assertTrue(Files.isRegularFile(root.resolve("site.ae")));
    assertFalse(Files.exists(root.resolve(".ae-world")));
    var recovery = run(0, "recover", "--json");
    assertEquals(recovery, run(0, "--json", "recover"));
    assertEquals("", stderr());
  }

  /// Directory summaries keep a plan and a receipt readable regardless of the number of files.
  @Test
  void groupsTheRealInventoryInBothDirections() throws IOException {
    root = Files.createDirectory(root.resolve("Site with spaces"));
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    var fixture =
        (ReadResult.Accepted)
            CanonicalJson.readValue(Files.readAllBytes(fixtures.resolve("worlds/doorway.json")));
    var inputs = (JsonObject) ((JsonObject) fixture.value()).members().get("input");
    for (var input : inputs.members().entrySet()) {
      Path base = fixtures.resolve(input.getKey());
      Path target = root.resolve(((JsonString) input.getValue()).value());
      Files.createDirectories(target);
      try (var paths = Files.walk(base)) {
        for (Path path : paths.filter(p -> !p.equals(base)).toList()) {
          Files.copy(path, target.resolve(base.relativize(path)));
        }
      }
    }
    Files.createDirectories(root.resolve(".ae/scene/empty"));
    Files.createDirectories(root.resolve("data/solved"));
    Files.createFile(Files.createDirectories(root.resolve(".ae/index")).resolve("lock"));
    Files.createFile(root.resolve(".ae/solver-store-accept.lock"));
    var preview = invoke(0, "convert", "--assembly", "bay", "--preview");
    assertTrue(preview.contains("Root " + root.toRealPath() + "\n"), preview);
    assertTrue(preview.contains("Move ./ -> bay/ (1 file)"), preview);
    assertTrue(
        preview.contains("Move .ae/plans/ -> .ae-world/history/legacy/plans/ (4 files)"), preview);
    assertTrue(preview.contains("Move receipts/ -> .ae-world/history/entries/"), preview);
    assertTrue(preview.contains("Move data/solved/ -> bay/data/solved/"), preview);
    assertTrue(preview.contains("Stay in place .ae/index/"), preview);
    assertFalse(preview.contains("manifest.json"));
    assertFalse(preview.contains("doorway.ae"));
    String command = preview.lines().toList().getLast();
    String prefix = "ae world convert --assembly bay --confirm ";
    assertTrue(command.startsWith(prefix), command);
    assertFalse(command.contains(root.toString()));
    invoke(0, "convert", "--assembly", "bay", "--confirm", command.substring(prefix.length()));
    var undo = invoke(0, "undo-conversion", "--preview");
    assertTrue(undo.contains("Move .ae-world/history/entries/ -> receipts/"), undo);
    assertTrue(undo.contains("Move .ae-world/history/legacy/plans/ -> .ae/plans/ (4 files)"), undo);
    assertTrue(undo.contains("created 1,"), undo);
    for (var text : List.of(preview, undo)) {
      assertTrue(text.contains("Stay in place .ae/index/lock\n"), text);
      assertTrue(text.contains("Stay in place .ae/solver-store-accept.lock\n"), text);
    }
  }

  /// A host observation can block a text confirmation without changing the JSON status.
  @Test
  void reportsInsufficientSpaceOnlyAsATextRefusal() throws IOException {
    Files.writeString(
        root.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    var fields =
        new TreeMap<>(run(0, "convert", "--assembly", "bay", "--preview", "--json").members());
    fields.put("free_bytes", new JsonInteger(10));
    var result = new JsonObject(fields);
    var event = new Event.WorldConversion(result, 5, 11, Optional.empty());
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    var sink = new EventSink(Rendering.TEXT, InputStream.nullInputStream(), output, output);
    assertEquals(ExitCode.REFUSED, WorldConversionCommand.report(sink, event));
    String text = bytes.toString(StandardCharsets.UTF_8);
    assertTrue(text.contains("Refusal at . Insufficient staging space.\n"), text);
    assertFalse(text.contains("--confirm"));
    bytes.reset();
    assertEquals(ExitCode.FINISHED, WorldConversionCommand.report(sink.asJson(), event));
    assertEquals(
        new String(CanonicalJson.write(result), StandardCharsets.UTF_8) + "\n",
        bytes.toString(StandardCharsets.UTF_8));
  }

  @Test
  void reportsEachConflictingPathWithoutOfferingConfirmation() throws IOException {
    Files.writeString(
        root.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    var text = invoke(1, "convert", "--assembly", "bay", "--preview");
    assertTrue(text.contains("Refusal at bay  Conflicting path or unfinished operation.\n"), text);
    assertTrue(
        text.contains("Refusal at .ae-world  Conflicting path or unfinished operation.\n"), text);
    assertTrue(text.contains("Conversion is blocked"));
    assertFalse(text.contains("--confirm"));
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

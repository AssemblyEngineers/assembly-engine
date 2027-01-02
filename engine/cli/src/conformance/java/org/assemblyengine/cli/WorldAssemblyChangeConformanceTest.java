package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.Schema;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Exercise both assembly changes through the public command line.
class WorldAssemblyChangeConformanceTest {
  private static final String ADD =
      "world add-assembly --assembly loft --dimension minecraft:overworld"
          + " --min 0,16,0 --max 15,31,15";
  private static final String DROP = "world drop-protections --assembly bay";
  private static final String APPLY = "ae apply <plan> --servers <file> --server <name>";
  private final ObjectMapper json = new ObjectMapper();
  @TempDir Path root;
  private Schema schema;

  @BeforeEach
  void createWorld() throws IOException {
    schema =
        SolveConformanceTest.schema(
            "world-assembly-change.schema.json",
            List.of("world-format.schema.json", "protections.schema.json"));
    var created =
        CaseFiles.run(
            List.of(
                "world",
                "create",
                "hall",
                "--assembly",
                "bay",
                "--dimension",
                "minecraft:overworld",
                "--min",
                "0,0,0",
                "--max",
                "15,15,15"),
            root);
    assertEquals(0, created.status(), created::printed);
  }

  private static CaseFiles.Run run(Path directory, String words, int expected) {
    var result = CaseFiles.run(List.of(words.split(" ")), directory);
    assertEquals(expected, result.status(), result::printed);
    return result;
  }

  /// Check the wire bytes and recompute the fingerprint independently of the next command.
  private JsonObject report(String words, int status) throws IOException {
    var result = run(root, words, status);
    var node = json.readTree(result.out());
    var errors = schema.validate(node);
    assertTrue(errors.isEmpty(), errors::toString);
    var bytes = result.out().stripTrailing().getBytes(StandardCharsets.UTF_8);
    var parsed = assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(bytes));
    var data = assertInstanceOf(JsonObject.class, parsed.value());
    assertEquals(
        new String(CanonicalJson.write(data), StandardCharsets.UTF_8) + "\n", result.out());
    var preview = (JsonObject) data.members().get("preview");
    assertEquals(new JsonString(root.toAbsolutePath().toString()), preview.members().get("root"));
    if (status == 0) {
      assertEquals(
          new JsonString(Fingerprint.of(preview).text()), data.members().get("fingerprint"));
    } else {
      assertFalse(data.members().containsKey("next"));
      assertFalse(data.members().containsKey("fingerprint"));
    }
    return data;
  }

  private static String next(JsonObject data) {
    return ((JsonString) data.members().get("next")).value();
  }

  private static String fingerprint(JsonObject data) {
    return ((JsonString) data.members().get("fingerprint")).value();
  }

  @Test
  void openingAnOrdinaryWorldLeavesItsFilesUntouched() throws IOException {
    var before = CaseFiles.read(root);
    var inspection = run(root, "world inspect --json", 0);
    var world = json.readTree(inspection.out());
    assertEquals("world", world.path("kind").asString());
    assertEquals(0, world.path("features").size());
    assertEquals(1, world.path("assemblies").size());
    assertTrue(inspection.err().isEmpty(), inspection::printed);
    CaseFiles.assertSameFiles(before, CaseFiles.read(root));
  }

  @Test
  void confirmsTheDisplayedFirstAndLaterAdditions() throws IOException {
    var before = CaseFiles.read(root);
    var text = run(root, ADD + " --preview", 0);
    var first = report("--json " + ADD + " --preview", 0);
    CaseFiles.assertSameFiles(before, CaseFiles.read(root));
    assertTrue(text.out().contains("Deleting an element used to leave its blocks standing"));
    assertTrue(text.out().contains("Undoing a conversion will be refused"));
    assertTrue(text.out().contains("ae plan --assembly bay --snapshot <hash> --registry <hash>"));
    assertTrue(text.out().contains(APPLY));
    assertTrue(text.out().endsWith(next(first) + "\n"));
    assertEquals(JsonBoolean.FALSE, first.members().get("confirmed"));
    assertEquals("ae " + ADD + " --confirm " + fingerprint(first), next(first));
    var added = report(next(first).substring(3) + " --json", 0);
    assertEquals(first.members().get("preview"), added.members().get("preview"));
    assertEquals(JsonBoolean.TRUE, added.members().get("confirmed"));
    assertFalse(added.members().containsKey("next"));
    assertTrue(Files.exists(root.resolve("loft/assembly.ae")));
    var format = root.resolve(".ae-world/format.json");
    var declaration = Files.readString(format);
    assertEquals("{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}", declaration);
    var afterFirst = CaseFiles.read(root);
    for (var path : List.of("world.ae", "bay/assembly.ae")) {
      assertArrayEquals(before.get(path), afterFirst.get(path), path);
    }
    var later = report(ADD.replace("loft", "deck") + " --preview --json", 0);
    CaseFiles.assertSameFiles(afterFirst, CaseFiles.read(root));
    var confirmed = run(root, next(later).substring(3), 0);
    assertTrue(confirmed.out().contains("Added assembly."));
    assertTrue(confirmed.err().isEmpty());
    assertEquals(declaration, Files.readString(format));
    var afterLater = CaseFiles.read(root);
    assertNotNull(afterLater.remove("deck/assembly.ae"));
    CaseFiles.assertSameFiles(afterFirst, afterLater);
    var world = json.readTree(run(root, "world inspect --json", 0).out());
    assertEquals("world", world.path("kind").asString());
    var assemblies = world.path("assemblies");
    assertEquals(3, assemblies.size());
    assertEquals("bay", assemblies.path(0).path("name").asString());
    assertEquals("deck", assemblies.path(1).path("name").asString());
    assertEquals("loft", assemblies.path(2).path("name").asString());
    report(ADD + " --preview --json", 1);
  }

  @Test
  void removesOnlyTheAbsentAssemblyProtections() throws IOException {
    report(DROP + " --preview --json", 1);
    Files.writeString(
        root.resolve("bay/guard.ae"), "protection guard { box = { min = [5,1,1] max = [5,1,1] } }");
    var first = report(ADD + " --preview --json", 0);
    report(next(first).substring(3) + " --json", 0);
    report(DROP + " --preview --json", 1);
    CaseFiles.delete(root.resolve("bay"));
    var before = CaseFiles.read(root);
    var preview = report(DROP + " --preview --json", 0);
    var text = run(root, DROP + " --preview", 0);
    CaseFiles.assertSameFiles(before, CaseFiles.read(root));
    assertTrue(text.out().contains("Planning"));
    assertTrue(text.out().contains("Server"));
    assertTrue(text.out().contains(APPLY));
    assertTrue(text.out().endsWith(next(preview) + "\n"));
    report(DROP + " --confirm " + fingerprint(first) + " --json", 1);
    var removed = report(next(preview).substring(3) + " --json", 0);
    assertEquals(preview.members().get("preview"), removed.members().get("preview"));
    assertEquals(APPLY, next(removed));
    assertEquals(JsonBoolean.TRUE, removed.members().get("confirmed"));
    assertEquals(
        "{\"protections\":[],\"site\":\"hall\"}",
        Files.readString(root.resolve(".ae-world/protections.json")));
    report(DROP + " --preview --json", 1);
  }

  @Test
  void rejectsInvalidArgumentsAndChangedPreviewsWithoutPublishing() throws IOException {
    var before = CaseFiles.read(root);
    for (var words :
        List.of(
            ADD,
            DROP,
            ADD + " --preview --confirm stale",
            DROP + " --preview --confirm stale",
            ADD + " --preview --features published_values",
            DROP + " --preview --features published_values",
            ADD.replace("loft", "index") + " --preview",
            ADD.replace("minecraft:overworld", "invalid") + " --preview",
            ADD.replace("0,16,0", "0,32,0") + " --preview",
            ADD + " --confirm",
            DROP + " --assembly loft --preview")) {
      run(root, words, 2);
    }
    report(ADD + " --confirm stale --json", 1);
    var preview = report(ADD + " --preview --json", 0);
    run(root.resolve("bay"), next(preview).substring(3), 1);
    CaseFiles.assertSameFiles(before, CaseFiles.read(root));
    Files.writeString(
        root.resolve("bay/guard.ae"), "protection guard { box = { min = [5,1,1] max = [5,1,1] } }");
    var changed = run(root, next(preview).substring(3), 1);
    assertTrue(changed.out().contains("ae " + ADD + " --preview"), changed::printed);
    assertFalse(Files.exists(root.resolve("loft")));
  }

  @Test
  void escapesTheRootAndRefusalInTextWhileRetainingTheExactJson() throws IOException {
    var directory = root.resolve("line\tbreak");
    Files.createDirectory(directory);
    for (var name : List.of("world.ae", "bay", ".ae-world")) {
      Files.move(root.resolve(name), directory.resolve(name));
    }
    var text = run(directory, ADD + " --preview", 0);
    assertTrue(text.out().contains("line\\tbreak"), text::printed);
    assertFalse(text.out().contains("line\tbreak"), text::printed);
    var data = json.readTree(run(directory, ADD + " --preview --json", 0).out());
    assertEquals(directory.toString(), data.path("preview").path("root").asString());
    var confirmation = data.path("next").asString().substring(3);
    run(directory, confirmation, 0);
    var refusal = run(directory, DROP + " --preview", 1);
    assertTrue(refusal.out().contains("line\\tbreak"), refusal::printed);
    assertFalse(refusal.out().contains("line\tbreak"), refusal::printed);
  }

  @Test
  void refusesInconsistentEnvelopes() throws IOException {
    var result = run(root, ADD + " --preview --json", 0);
    var data = (ObjectNode) json.readTree(result.out());
    data.remove("next");
    assertFalse(schema.validate(data).isEmpty());
    data.put("next", "ae world add-assembly");
    ((ObjectNode) data.path("preview").path("inputs")).remove("design");
    assertFalse(schema.validate(data).isEmpty());
    var refusal = (ObjectNode) json.readTree(run(root, DROP + " --preview --json", 1).out());
    refusal.put("fingerprint", "sha256:" + "0".repeat(64));
    assertFalse(schema.validate(refusal).isEmpty());
  }
}

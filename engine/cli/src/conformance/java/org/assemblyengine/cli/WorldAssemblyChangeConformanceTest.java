package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.Schema;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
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
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.plan.ActivationFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Exercise the real parser and dispatch with two commands installed only on a fresh test root.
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
    var line = new Ae().commandLine();
    var world = line.getSubcommands().get("world");
    world.addSubcommand("add-assembly", new WorldAssemblyCommand.Add());
    world.addSubcommand("drop-protections", new WorldAssemblyCommand.Drop());
    var invocation = Invocation.parse(List.of(words.split(" ")), line);
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var output =
        new Ae.Output(
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8),
            Ansi.OFF);
    int status =
        Ae.run(
            invocation,
            directory,
            InputStream.nullInputStream(),
            output,
            Engine.COMPONENT_READ_TIMEOUT,
            null);
    var result =
        new CaseFiles.Run(
            status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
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

  /// Use the normal command line for recovery and retry, including the final format move.
  @Test
  void publicSettlementRecoversEveryActivationPrefix(@TempDir Path work) throws IOException {
    checkActivationPrefixes(root, work);
  }

  /// An imported history adds companions, heads, a replacement manifest and a scope removal.
  @Test
  void publicSettlementRecoversImportedHistoryAtEveryStep(@TempDir Path work) throws IOException {
    var world = Files.createDirectory(work.resolve("imported"));
    var fixtures = PendingSolveSite.FIXTURES;
    CaseFiles.copy(fixtures.resolve("plan-directory/door-and-floor-removed"), world);
    CaseFiles.copy(
        fixtures.resolve("receipt/doorway-twice/receipts/r-000000000001"),
        world.resolve("receipts/r-000000000001"));
    CaseFiles.copy(fixtures.resolve("index/merged-doorway/index"), world.resolve("index"));
    WorldHistoryCases.install(world);
    Files.delete(world.resolve("bay/doorway.ae"));
    PendingSolveSite.installSnapshot(world.resolve(".ae-world"));
    checkActivationPrefixes(world, work);
    var head = ".ae-world/ownership/heads/r-000000000001.json";
    Files.writeString(world.resolve(head), "{}");
    var before = CaseFiles.read(world);
    var refusal = CaseFiles.run(List.of("--json", "world", "settle"), world);
    assertEquals(1, refusal.status(), refusal::printed);
    assertTrue(refusal.printed().contains("\"code\":\"AE4407\""), refusal::printed);
    assertTrue(refusal.printed().contains("\"path\":\"" + head + "\""), refusal::printed);
    assertTrue(refusal.printed().contains("history head differs from checked evidence"));
    assertTrue(refusal.printed().contains("ae world settle"));
    CaseFiles.assertSameFiles(before, CaseFiles.read(world));
  }

  private void checkActivationPrefixes(Path world, Path work) throws IOException {
    var original = Files.createDirectory(work.resolve("original"));
    CaseFiles.copy(world, original);
    var preview = run(world, "--json " + ADD + " --preview", 0);
    var confirmation = json.readTree(preview.out()).path("next").asString();
    run(world, confirmation.substring(3) + " --json", 0);
    var expected = CaseFiles.read(world);
    int targets = 0;
    for (int installed = 0; installed <= targets; installed++) {
      var interrupted = Files.createDirectory(work.resolve("world-" + installed));
      CaseFiles.copy(original, interrupted);
      targets = ActivationFixture.interrupt(interrupted, installed);
      var before = CaseFiles.read(interrupted);
      var inspection = CaseFiles.run(List.of("world", "inspect"), interrupted);
      assertEquals(0, inspection.status(), inspection::printed);
      assertTrue(inspection.out().contains("ae world settle"), inspection::printed);
      var nested = CaseFiles.run(List.of("world", "settle"), interrupted.resolve("bay"));
      assertEquals(1, nested.status(), nested::printed);
      assertTrue(nested.printed().contains("ae world settle"), nested::printed);
      var conversion = CaseFiles.run(List.of("world", "recover"), interrupted);
      assertEquals(1, conversion.status(), conversion::printed);
      assertTrue(conversion.printed().contains("ae world settle"), conversion::printed);
      CaseFiles.assertSameFiles(before, CaseFiles.read(interrupted));
      var recovered = CaseFiles.run(List.of("world", "settle"), interrupted);
      assertEquals(0, recovered.status(), recovered::printed);
      assertEquals("World settled.\n", recovered.out());
      CaseFiles.assertSameFiles(expected, CaseFiles.read(interrupted));
      var retry = CaseFiles.run(List.of("world", "settle"), interrupted);
      assertEquals(0, retry.status(), retry::printed);
      assertEquals("Nothing to do.\n", retry.out());
      var jsonRetry = CaseFiles.run(List.of("--json", "world", "settle"), interrupted);
      assertEquals(0, jsonRetry.status(), jsonRetry::printed);
      assertEquals(
          """
          {"command":"world settle","event":"started"}
          {"event":"finished","result":"idle"}
          """,
          jsonRetry.out());
      CaseFiles.assertSameFiles(expected, CaseFiles.read(interrupted));
    }
  }

  @Test
  void refusesDamagedOrCompetingActivationBeforeTheFirstMove() throws IOException {
    ActivationFixture.interrupt(root, 0);
    for (var path :
        List.of(
            ".ae-world/.activation-next/header/assembly.ae",
            ".ae-world/.activation-pending",
            ".ae-world/.publish-pending",
            ".ae-world/.protection-shares-pending",
            ".ae-world/ownership/pending.json")) {
      var file = root.resolve(path);
      var original = Files.exists(file) ? Files.readAllBytes(file) : null;
      Files.writeString(file, "{}");
      var before = CaseFiles.read(root);
      var refusal = CaseFiles.run(List.of("--json", "world", "settle"), root);
      assertEquals(1, refusal.status(), refusal::printed);
      assertTrue(refusal.printed().contains("ae world settle"), refusal::printed);
      CaseFiles.assertSameFiles(before, CaseFiles.read(root));
      if (original == null) Files.delete(file);
      else Files.write(file, original);
    }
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
    var later = report(ADD.replace("loft", "deck") + " --preview --json", 0);
    var confirmed = run(root, next(later).substring(3), 0);
    assertTrue(confirmed.out().contains("Added assembly."));
    assertTrue(confirmed.err().isEmpty());
    assertEquals(declaration, Files.readString(format));
    assertTrue(Files.exists(root.resolve("deck/assembly.ae")));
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
  void refusesInconsistentEnvelopesAndKeepsThePublicCommandsClosed() throws IOException {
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
    for (var words : List.of(ADD, DROP)) {
      var publicRun = CaseFiles.run(List.of(("--json " + words + " --preview").split(" ")), root);
      assertEquals(2, publicRun.status(), publicRun::printed);
      assertTrue(publicRun.printed().contains("unknown_command"), publicRun::printed);
    }
  }
}

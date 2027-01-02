package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.UsageCause;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The Studio handshake is one canonical object and leaves the selected directory untouched.
class WorldInspectTest {
  @TempDir Path root;

  @Test
  void writesTheExactContractResponseWithoutOpeningAJobOrLock() throws IOException {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "worlds", "doorway.json");
    var parsed = (ReadResult.Accepted) CanonicalJson.readValue(Files.readAllBytes(fixture));
    var fields = ((JsonObject) parsed.value()).members();
    var files = ((JsonObject) fields.get("expected")).members();
    for (String path : List.of("world.ae", "bay/assembly.ae")) {
      Path target = root.resolve(path);
      Files.createDirectories(target.getParent());
      Files.writeString(target, ((JsonString) files.get(path)).value());
    }
    Files.createDirectories(root.resolve(".ae-world/ownership"));
    for (String path : List.of(".ae-world/format.json", ".ae-world/ownership/scope.json")) {
      Files.write(root.resolve(path), CanonicalJson.write(files.get(path)));
    }
    assertArrayEquals(CanonicalJson.write(fields.get("inspect")), inspect());
    assertArrayEquals(
        CanonicalJson.write(fields.get("inspect")), inspect("--json", "world", "inspect"));
    try (var entries = Files.walk(root)) {
      assertEquals(8, entries.count());
    }
  }

  @Test
  void reportsOnlyTheFeaturesRequiredByThisWorld() throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    var format = root.resolve(".ae-world/format.json");
    Files.writeString(
        format, "{\"features\":[\"published_values\"],\"format\":2,\"world\":\"hall\"}");
    var fields = response().members();
    var features = new JsonArray(List.of(new JsonString("published_values")));
    assertEquals(features, fields.get("features"));
    assertEquals(features, ((JsonObject) fields.get("engine")).members().get("features"));
    Files.writeString(format, Files.readString(format).replace("published_values", "future"));
    assertEquals(new JsonString("invalid"), response().members().get("kind"));
  }

  @Test
  void reservesHelpForText() {
    assertInstanceOf(
        Invocation.Help.class, Invocation.parse(List.of("world", "inspect", "--help")));
    var unknown =
        assertInstanceOf(
            Invocation.Usage.class,
            Invocation.parse(List.of("--json", "world", "inspect", "--help")));
    assertEquals(UsageCause.UNKNOWN_OPTION.text(), unknown.finding().cause().text());
  }

  @Test
  void settlesFromAnAssemblyWithoutStartingATransaction() throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    assertEquals(
        0, Ae.run(List.of("--json", "world", "settle"), root.resolve("bay"), output, output));
    assertEquals(
        "{\"command\":\"world settle\",\"event\":\"started\"}\n{\"event\":\"finished\"}\n",
        bytes.toString(StandardCharsets.UTF_8));
    assertTrue(Files.notExists(root.resolve(".ae-world/history/entries")));
    assertTrue(Files.notExists(root.resolve("bay/.ae-world")));
    assertTrue(Files.notExists(root.resolve(".ae")));
    assertEquals(JsonNull.NULL, response().members().get("settlement"));
  }

  @Test
  void refusesInterruptedActivationWithoutOfferingRecoveryOrChangingFiles() throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    var format = root.resolve(".ae-world/format.json");
    var declaration = "{\"features\":[],\"format\":2,\"world\":\"hall\"}";
    Files.writeString(format, declaration);
    var path = ".ae-world/.activation-pending";
    var marker = Files.writeString(root.resolve(path), "pending");
    var verdict = response().members();
    var reason = "This version of ae cannot recover an interrupted activation.";
    assertEquals(new JsonString("invalid"), verdict.get("kind"));
    assertEquals(new JsonString(path), verdict.get("path"));
    assertEquals(new JsonString(reason), verdict.get("reason"));
    assertEquals(JsonNull.NULL, verdict.get("operation"));
    assertEquals(JsonNull.NULL, verdict.get("settlement"));
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    assertEquals(1, Ae.run(List.of("--json", "world", "settle"), root, output, output));
    var refusal = bytes.toString(StandardCharsets.UTF_8);
    assertTrue(refusal.contains(path), refusal);
    assertTrue(refusal.contains(reason), refusal);
    assertEquals("pending", Files.readString(marker));
    assertEquals(declaration, Files.readString(format));
    try (var files = Files.list(format.getParent())) {
      assertEquals(List.of(marker, format), files.sorted().toList());
    }
  }

  @Test
  void routesSharedPublicationSettlementFromAnAssemblyAndRefusesADamagedDecision()
      throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    var path = ".ae-world/.protection-shares-pending";
    var marker = root.resolve(path);
    Files.writeString(marker, "broken");
    Files.createFile(root.resolve(".ae-world/.publish.lock"));
    var inspection = response().members();
    assertEquals(new JsonString(path), inspection.get("path"));
    assertEquals(new JsonString("publish"), inspection.get("operation"));
    assertEquals(new JsonString("ae world settle"), inspection.get("settlement"));
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    var command = List.of("--json", "world", "settle");
    assertEquals(1, Ae.run(command, root.resolve("bay"), output, output));
    var refusal = bytes.toString(StandardCharsets.UTF_8);
    assertTrue(refusal.contains("\"code\":\"AE4407\""), refusal);
    assertTrue(refusal.contains("\"path\":\"" + path + "\""), refusal);
    assertTrue(refusal.contains("publication marker"), refusal);
    assertEquals("broken", Files.readString(marker));
    var competing = ".ae-world/ownership/pending.json";
    Files.writeString(root.resolve(competing), "{}");
    bytes.reset();
    assertEquals(1, Ae.run(command, root.resolve("bay"), output, output));
    refusal = bytes.toString(StandardCharsets.UTF_8);
    assertTrue(refusal.contains("\"code\":\"AE4407\""), refusal);
    assertTrue(refusal.contains("\"path\":\"" + competing + "\""), refusal);
    assertTrue(refusal.contains("Another operation is pending"), refusal);
    Files.delete(root.resolve(competing));
    Files.delete(marker);
    bytes.reset();
    assertEquals(0, Ae.run(command, root.resolve("bay"), output, output));
    assertTrue(bytes.toString(StandardCharsets.UTF_8).contains("\"event\":\"finished\""));
    assertTrue(Files.notExists(root.resolve("bay/.ae-world")));
    assertTrue(Files.notExists(root.resolve(".ae-world/history/entries")));
  }

  @Test
  void reportsUnsettledWorkWithoutRecoveringIt() throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world/ownership"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    String pending = ".ae-world/ownership/pending.json";
    Files.writeString(root.resolve(pending), "{}");
    var response = response().members();
    assertEquals(new JsonString("world"), response.get("kind"));
    assertEquals(new JsonString("index"), response.get("operation"));
    assertEquals(new JsonString(pending), response.get("path"));
    assertEquals(new JsonString("ae world settle"), response.get("settlement"));
    assertEquals("{}", Files.readString(root.resolve(pending)));
    assertTrue(Files.notExists(root.resolve(".ae-world/ownership/lock")));
  }

  @Test
  void distinguishesAnOriginalHeaderFromAnUnrelatedOrCompetingRoot() throws IOException {
    assertEquals(new JsonString("invalid"), response().members().get("kind"));
    Files.writeString(
        root.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    var original = response().members();
    assertEquals(new JsonString("convertible"), original.get("kind"));
    assertEquals(new JsonString("hall"), original.get("world"));
    assertEquals(new JsonString("site.ae"), original.get("path"));
    assertEquals(JsonNull.NULL, original.get("settlement"));
    String guidance =
        "This folder is a site from ae 0.5. This version works with worlds. "
            + "Run ae world convert --assembly <name> --preview to see what would change; "
            + "<name> is a name you choose for the design.";
    assertEquals(new JsonString(guidance), original.get("reason"));
    assertEquals("site.ae " + guidance + "\n", infoRefusal());
    assertTrue(Files.notExists(root.resolve(".ae-world")));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    assertEquals(new JsonString("invalid"), response().members().get("kind"));
    assertEquals("site.ae Competing site and world headers.\n", infoRefusal());
  }

  @Test
  void infoRefusesPartialAndNestedWorldsBeforeReadingServers() throws IOException {
    Files.writeString(root.resolve("servers.json"), "invalid");
    Files.createDirectory(root.resolve(".ae-world"));
    assertTrue(infoRefusal().startsWith(".ae-world "));
    Files.delete(root.resolve(".ae-world"));
    Path child = Files.createDirectory(root.resolve("bay"));
    Files.writeString(child.resolve("assembly.ae"), "");
    assertTrue(infoRefusal().startsWith("bay/assembly.ae "));
    Files.delete(child.resolve("assembly.ae"));
    Files.writeString(child.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    assertTrue(infoRefusal().startsWith("bay/world.ae "));
    Files.delete(child.resolve("world.ae"));
    Files.writeString(child.resolve("site.ae"), "site hall { language = 1 }");
    assertTrue(infoRefusal().startsWith("bay/site.ae "));
  }

  @Test
  void infoChecksConversionFencesEvenWithoutAHeader() throws IOException {
    Files.writeString(root.resolve("servers.json"), "invalid");
    Path sibling =
        Files.createDirectory(root.resolveSibling("." + root.getFileName() + ".ae-conversion"));
    try {
      assertEquals(
          sibling.getFileName() + " Interrupted operation. Run ae world recover.\n", infoRefusal());
    } finally {
      Files.delete(sibling);
    }
  }

  private String infoRefusal() {
    var errors = new ByteArrayOutputStream();
    var output = new PrintStream(errors, true, StandardCharsets.UTF_8);
    var arguments = List.of("info", "--servers", "servers.json", "--server", "check");
    assertEquals(1, Ae.run(arguments, root, output, output));
    return errors.toString(StandardCharsets.UTF_8);
  }

  @Test
  void reportsTheJournalDirectionBeforeReadingEitherHeader() throws IOException {
    String sibling = "." + root.getFileName() + ".ae-conversion";
    Path journal = root.resolveSibling(sibling).resolve("journal.json");
    Files.createDirectories(journal.getParent());
    try {
      Files.writeString(root.resolve(".ae-conversion"), sibling);
      for (String operation : List.of("convert", "undo")) {
        Files.writeString(journal, "{\"direction\":\"" + operation + "\"}");
        var response = response().members();
        assertEquals(new JsonString("interrupted"), response.get("kind"));
        assertEquals(new JsonString(operation), response.get("operation"));
        assertEquals(new JsonString(".ae-conversion"), response.get("path"));
        assertEquals(new JsonString("ae world recover"), response.get("settlement"));
      }
    } finally {
      Files.deleteIfExists(journal);
      Files.deleteIfExists(journal.getParent());
    }
  }

  private JsonObject response() throws IOException {
    return (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(inspect())).value();
  }

  private byte[] inspect() {
    return inspect("world", "inspect", "--json");
  }

  private byte[] inspect(String... arguments) {
    var output = new ByteArrayOutputStream();
    var errors = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of(arguments),
            root,
            new PrintStream(output, true, StandardCharsets.UTF_8),
            new PrintStream(errors, true, StandardCharsets.UTF_8));
    assertEquals(0, status, errors.toString(StandardCharsets.UTF_8));
    assertEquals(0, errors.size());
    String text = output.toString(StandardCharsets.UTF_8);
    assertTrue(text.endsWith("\n"));
    return text.substring(0, text.length() - 1).getBytes(StandardCharsets.UTF_8);
  }
}

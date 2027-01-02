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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Planning must resolve the assembly before touching an ownership lock or selecting stored files.
class WorldPlanCommandTest {
  @TempDir Path root;

  @Test
  void linkedWorldParentsNeverWriteIntoAnOriginalStore() throws IOException {
    create();
    var legacy = Files.createDirectories(root.resolve(".ae/plans"));
    var plans = root.resolve(".ae-world/plans");
    Files.createSymbolicLink(plans, legacy);
    assertEquals(1, plan(root, "bay"));
    assertFalse(Files.exists(root.resolve(".ae-world/ownership")));
    try (var files = Files.list(legacy)) {
      assertEquals(0, files.count());
    }
    Files.delete(plans);
    Files.createDirectory(plans);
    Files.createSymbolicLink(plans.resolve(".publish"), legacy);
    assertEquals(1, plan(root, "bay"));
    assertFalse(Files.exists(root.resolve(".ae-world/ownership")));
  }

  @Test
  void headerErrorsUseTheSameExplanationsAsDesigns() throws IOException {
    create();
    var header = "bay/assembly.ae";
    String assembly =
        "assembly bay {\n  dimension = \"minecraft:overworld\"\n  bounds = { min = [0,0,0] }\n}";
    Files.writeString(root.resolve(header), assembly);
    var missing = headerError("plan", "AE2003", header + ":3:3", "bounds = { min = [0,0,0] }");
    assertTrue(missing.contains("`max = [x, y, z]` inside the box"), missing);
    Files.writeString(root.resolve(header), assembly.replace("dimension", "dimensoin"));
    var unknown = headerError("solve", "AE2003", header + ":2:3", "dimensoin =");
    assertTrue(unknown.contains("`dimension`"), unknown);
    Files.writeString(root.resolve(header), assembly.replace("0,0,0]", "0,0,0"));
    headerError("plan", "AE1001", header + ":3:27", "bounds = { min = [0,0,0 }");
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2\n  language = 9\n}");
    var language = headerError("solve", "AE2004", "world.ae:2:14", "language = 9");
    assertTrue(language.contains("language = 1"), language);
    Files.writeString(root.resolve("world.ae"), "world hall {}\nworld other {}");
    headerError("plan", "AE2007", "world.ae:2:1", "world other {}");
    failedJson(List.of("--json", "solve", "--assembly", "bay", "--stale"));
    Files.writeString(
        root.resolve("world.ae"),
        "world hall { format = 2 language = 1\n  uses = [\"one\", \"one\"]\n}");
    headerError("solve", "AE2006", "world.ae:2:18", "uses = [\"one\", \"one\"]");
    Files.writeString(root.resolve("world.ae"), "assembly hall {}");
    var wrongBlock = headerError("plan", "AE2002", "world.ae:1:1", "assembly hall {}");
    assertTrue(wrongBlock.contains("`world`"), wrongBlock);
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 }");
    var missingLanguage =
        headerError("solve", "AE2003", "world.ae:1:1", "world hall { format = 2 }");
    assertTrue(missingLanguage.contains("is missing `language`"), missingLanguage);
    assertTrue(missingLanguage.contains("language = 1"), missingLanguage);
  }

  private String headerError(String command, String code, String location, String source) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var arguments =
        command.equals("plan")
            ? List.of("plan", "--assembly", "bay", "--snapshot", "ab", "--registry", "cd")
            : List.of("solve", "--assembly", "bay", "--stale");
    int status = Ae.run(arguments, root, new PrintStream(out), new PrintStream(err));
    var text = err.toString(StandardCharsets.UTF_8);
    assertEquals(1, status, text);
    assertTrue(text.contains("error[" + code + "]"), text);
    assertTrue(text.contains(location), text);
    assertTrue(text.contains(source), text);
    assertTrue(text.contains("^"), text);
    assertTrue(text.contains("help:"), text);
    return text;
  }

  @Test
  void headerAdviceShowsValidValuesAndBothDuplicateCorners() throws IOException {
    create();
    String path = "bay/assembly.ae";
    Files.writeString(
        root.resolve(path),
        """
        assembly bay { dimension = "minecraft:overworld"
          bounds = { min = [0,0,0]
            max = [1,1,1]
            max = [2,2,2] } }
        """);
    var duplicate = headerError("plan", "AE2003", path + ":4:5", "max = [2,2,2]");
    assertTrue(duplicate.contains("2 times"), duplicate);
    assertTrue(duplicate.contains(path + ":3:5"), duplicate);
    assertTrue(duplicate.contains("max = [1,1,1]"), duplicate);
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 }");
    var format = headerError("plan", "AE2003", "world.ae:1:1", "world hall { language = 1 }");
    assertTrue(format.contains("format = 2"), format);
    Files.writeString(
        root.resolve("world.ae"), "world hall { format = 2 language = 1 uses = [one] }");
    var uses = headerError("solve", "AE2004", "world.ae:1:46", "uses = [one]");
    assertTrue(uses.contains("component ids"), uses);
    assertTrue(uses.contains("uses = [\"example.shapes\"]"), uses);
  }

  @Test
  void invalidWorldsAndForeignAssembliesEmitOneTerminalJsonEvent() throws IOException {
    create();
    failedJson(List.of("--json", "solve", "--assembly", "other", "--stale"));
    failedJson(
        List.of("--json", "plan", "--assembly", "other", "--snapshot", "ab", "--registry", "cd"));
    Files.delete(root.resolve(".ae-world/format.json"));
    failedJson(
        List.of("--json", "plan", "--assembly", "bay", "--snapshot", "ab", "--registry", "cd"));
    failedJson(List.of("--json", "query", "--snapshot", "ab", "--min", "0,0,0", "--max", "1,1,1"));
    failedJson(List.of("--json", "info", "--servers", "servers.json", "--server", "local"));
    assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
    assertFalse(Files.exists(root.resolve(".ae-world/ownership")));
  }

  /// Root selection fails before work starts and produces a single terminal object.
  private void failedJson(List<String> arguments) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status = Ae.run(arguments, root, new PrintStream(out), new PrintStream(err));
    var text = out.toString(StandardCharsets.UTF_8);
    assertEquals(1, status, text);
    assertEquals("", err.toString(StandardCharsets.UTF_8));
    assertEquals(1, text.lines().count());
    assertTrue(text.contains("\"event\":\"failed\""), text);
    assertTrue(text.contains("\"fault\":"), text);
  }

  @Test
  void refusesOriginalRootsAndForeignAssembliesWithoutWriting() throws IOException {
    Files.writeString(root.resolve("site.ae"), "site hall { language = 1 }");
    assertEquals(1, plan(root, "bay"));
    assertFalse(Files.exists(root.resolve(".ae")));
    Files.delete(root.resolve("site.ae"));
    create();
    assertEquals(1, plan(root, "other"));
    assertFalse(Files.exists(root.resolve(".ae-world/ownership")));
    assertFalse(Files.exists(root.resolve(".ae")));
  }

  @Test
  void solveSelectsOnlyQualifiedTargetsInTheOpenedWorld() throws IOException {
    create();
    Files.writeString(
        root.resolve("bay/part.ae"),
        "cells bay.part { box = { min = [0,0,0] max = [0,0,0] } block = \"minecraft:stone\" }");
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    var child = root.resolve("bay");
    assertEquals(
        0,
        Ae.run(List.of("solve", "--assembly", "bay", "--stale"), child, output, output),
        bytes.toString(StandardCharsets.UTF_8));
    assertEquals(2, Ae.run(List.of("solve", "--stale"), child, output, output));
    for (String target : List.of("part", "bay.part", "other.part")) {
      var arguments =
          List.of(
              "solve",
              "--assembly",
              "bay",
              target,
              "--component",
              "fixture.parts",
              "--solver",
              "sample");
      assertEquals(
          1, Ae.run(arguments, child, output, output), bytes.toString(StandardCharsets.UTF_8));
    }
    for (String target : List.of("part", "other.part")) {
      var arguments =
          List.of("solve", target, "--component", "fixture.parts", "--solver", "sample");
      assertEquals(
          target.equals("part") ? 2 : 1,
          Ae.run(arguments, child, output, output),
          bytes.toString(StandardCharsets.UTF_8));
    }
    assertFalse(Files.exists(root.resolve(".ae")));
    assertFalse(Files.exists(child.resolve(".ae")));
    assertFalse(Files.exists(root.resolve(".ae-world/jobs")));
  }

  @Test
  void fixesQualifiedDesignsWithoutWritingOutsideTheAssembly() throws IOException {
    create();
    var file = root.resolve("bay/part.ae");
    Files.writeString(
        file,
        "cells bay.part { box = { min = [0,0,0] max = [0,0,0] } block = \"minecraft:stone\" }");
    var outside = Files.writeString(root.resolve("other.ae"), "cells sample {}");
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    assertEquals(
        0,
        Ae.run(List.of("fix"), root.resolve("bay"), output, output),
        bytes.toString(StandardCharsets.UTF_8));
    assertTrue(Files.readString(file).contains("cells bay.part {"));
    assertEquals("cells sample {}", Files.readString(outside));
    assertEquals(0, Ae.run(List.of("fmt", "--check"), root, output, output));
  }

  @Test
  void fixesOnlyMemberColonsInTheSelectedAssembly() throws IOException {
    create();
    var file = root.resolve("bay/part.ae");
    Files.writeString(
        file,
        "# a note: 🌱\r\npulse bay.first { label : \"a:b\" }\r\npulse second { size: 2 }\r\n");
    var outside = Files.writeString(root.resolve("other.ae"), "pulse other { size: 3 }");
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);

    assertEquals(
        0, Ae.run(List.of("fix"), root, output, output), bytes.toString(StandardCharsets.UTF_8));
    String fixed = Files.readString(file);
    assertTrue(fixed.contains("# a note: 🌱"), fixed);
    assertTrue(fixed.contains("label = \"a:b\""), fixed);
    assertTrue(fixed.contains("size = 2"), fixed);
    assertEquals("pulse other { size: 3 }", Files.readString(outside));
    assertEquals(0, Ae.run(List.of("fix"), root, output, output));
    assertEquals(fixed, Files.readString(file));
  }

  @Test
  void fixReportsBothMissingValuesInOneFileWithoutWriting() throws IOException {
    create();
    String source = "pulse first { pitch = }\npulse second { pitch = }\n";
    var file = Files.writeString(root.resolve("bay/part.ae"), source);
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);

    assertEquals(1, Ae.run(List.of("fix"), root, output, output));
    String refusal = bytes.toString(StandardCharsets.UTF_8);
    assertEquals(
        List.of(" --> bay/part.ae:1:15", " --> bay/part.ae:2:16"),
        refusal.lines().filter(line -> line.contains(" --> ")).toList(),
        refusal);
    assertEquals(
        2,
        refusal
            .lines()
            .filter(line -> line.equals("error[AE1001]: `pitch` needs a value."))
            .count(),
        refusal);
    assertEquals(source, Files.readString(file));
  }

  @Test
  void refusesTheWholeRunWhenASecondFileStillHasBadSyntax() throws IOException {
    create();
    var first = Files.writeString(root.resolve("bay/a.ae"), "pulse first { size: 1 }");
    var second = Files.writeString(root.resolve("bay/b.ae"), "pulse second { size = 1/0 }");
    var output = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);

    assertEquals(1, Ae.run(List.of("fix"), root, output, output));
    assertEquals("pulse first { size: 1 }", Files.readString(first));
    assertEquals("pulse second { size = 1/0 }", Files.readString(second));
  }

  @Test
  void refusesAColonInTheAssemblyHeaderWithoutWritingTheDesign() throws IOException {
    create();
    var header = root.resolve("bay/assembly.ae");
    String broken = Files.readString(header).replace("dimension =", "dimension:");
    Files.writeString(header, broken);
    var file = Files.writeString(root.resolve("bay/a.ae"), "pulse first { size: 1 }");
    var output = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);

    assertEquals(1, Ae.run(List.of("fix"), root, output, output));
    assertEquals(broken, Files.readString(header));
    assertEquals("pulse first { size: 1 }", Files.readString(file));
  }

  @Test
  void formatsQualifiedDesignsAndOnlyTheSelectedWorldFiles() throws IOException {
    create();
    var file = root.resolve("bay/part.ae");
    Files.writeString(file, "cells bay.part {}");
    var outside = Files.writeString(root.resolve("other.ae"), "cells sample {}");
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    assertEquals(
        0,
        Ae.run(List.of("fmt"), root.resolve("bay"), output, output),
        bytes.toString(StandardCharsets.UTF_8));
    assertEquals("cells bay.part {}\n", Files.readString(file));
    assertEquals("cells sample {}", Files.readString(outside));
    assertEquals(0, Ae.run(List.of("fmt", "--check"), root, output, output));
  }

  @Test
  void scenePruningUsesOnlyTheWorldStore() throws IOException {
    create();
    Path scene = Files.createDirectories(root.resolve(".ae-world/scene/tiles"));
    Path old = Files.createDirectories(root.resolve(".ae/scene/tiles"));
    String digest = "a".repeat(64);
    Path kept = Files.writeString(scene.resolve(digest + ".json"), "kept");
    Path removed = Files.writeString(scene.resolve("discard.json"), "discard");
    Path retained = Files.writeString(old.resolve("discard.json"), "original");
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    assertEquals(
        0,
        Ae.run(List.of("prune", "scene", "--keep", digest), root.resolve("bay"), output, output),
        bytes.toString(StandardCharsets.UTF_8));
    assertTrue(
        bytes.toString(StandardCharsets.UTF_8).contains(".ae-world/scene/tiles/discard.json"));
    assertTrue(Files.notExists(removed));
    assertEquals("kept", Files.readString(kept));
    assertEquals("original", Files.readString(retained));
  }

  @Test
  void indexVerificationUsesTheWorldLockFromAChildDirectory() throws IOException {
    create();
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    assertEquals(
        0,
        Ae.run(List.of("index", "verify"), root.resolve("bay"), output, output),
        bytes.toString(StandardCharsets.UTF_8));
    assertTrue(Files.exists(root.resolve(".ae-world/ownership/lock")));
    assertFalse(Files.exists(root.resolve("bay/index")));
    assertFalse(Files.exists(root.resolve("index")));
  }

  @Test
  void historyCommandsReadTheSelectedWorldEvenFromItsAssembly() throws IOException {
    create();
    String receipt = "r-000000000001";
    for (var command :
        List.of(
            List.of("check", receipt, "--snapshot", "abcd"),
            List.of("rollback", receipt, "--servers", "servers.json", "--server", "test"))) {
      var bytes = new ByteArrayOutputStream();
      var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
      int result = Ae.run(command, root.resolve("bay"), output, output);
      String message = bytes.toString(StandardCharsets.UTF_8);
      assertEquals(command.getFirst().equals("check") ? 0 : 1, result, message);
      assertTrue(message.contains(".ae-world/history/entries/" + receipt), message);
      assertFalse(Files.exists(root.resolve(".ae-world/history/entries")));
      assertFalse(Files.exists(root.resolve("bay/.ae")));
    }
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    assertEquals(
        1,
        Ae.run(
            List.of("apply", "p-abcd", "--servers", "servers.json", "--server", "test"),
            root.resolve("bay"),
            output,
            output),
        bytes.toString(StandardCharsets.UTF_8));
    assertFalse(Files.exists(root.resolve(".ae-world/history/entries")));
    assertFalse(Files.exists(root.resolve(".ae")));
    assertFalse(Files.exists(root.resolve("bay/.ae")));
  }

  @Test
  void publishesTheSameCellsInOrderAndReusesTheWorldPlan() throws IOException {
    create();
    Path fixture = PlanHashTest.ONE_BOX;
    Files.copy(fixture.resolve("floor.ae"), root.resolve("bay/floor.ae"));
    for (String kind : List.of("snapshots", "registry")) {
      Path target = Files.createDirectory(root.resolve(".ae-world").resolve(kind));
      try (var entries = Files.list(fixture.resolve(".ae").resolve(kind))) {
        Path file = entries.toList().getFirst();
        Files.copy(file, target.resolve(file.getFileName()));
      }
    }
    Path expected = fixture.resolve(".ae/plans/p-fa33de085ac59a25");
    Path plans = root.resolve(".ae-world/plans");
    String cells = "cells/c.0.0.json";
    String expectedCells =
        Files.readString(expected.resolve(cells))
            .replace("\"element\":\"floor\"", "\"element\":\"bay.floor\"");
    String first = publish(root.resolve("bay"));
    Path plan = plans.resolve(first);
    assertEquals(256, expectedCells.split("\"element\":\"bay.floor\"", -1).length - 1);
    assertEquals(expectedCells, Files.readString(plan.resolve(cells)));
    assertEquals(-1L, Files.mismatch(expected.resolve("order.json"), plan.resolve("order.json")));
    String manifest = Files.readString(plan.resolve("manifest.json"));
    assertTrue(manifest.contains("\"world\":\"hall\""));
    assertTrue(manifest.contains("\"assembly\":\"bay\""));
    assertTrue(manifest.contains("\"format\":2"));
    assertEquals(first, publish(root));
    assertEquals(manifest, Files.readString(plan.resolve("manifest.json")));
    assertEquals(expectedCells, Files.readString(plan.resolve(cells)));
    assertFalse(Files.exists(root.resolve(".ae")));
    assertFalse(Files.exists(root.resolve("bay/.ae")));

    Path entry = Files.createDirectories(root.resolve(".ae-world/history/entries/r-1"));
    Files.writeString(entry.resolve("receipt.json"), "{}");
    var failure = new ByteArrayOutputStream();
    var output = new PrintStream(failure, true, StandardCharsets.UTF_8);
    int result = Ae.run(arguments(), root, output, output);
    String message = failure.toString(StandardCharsets.UTF_8);
    assertEquals(4, result, message);
    assertTrue(message.contains(".ae-world: reading pending work"), message);
    assertEquals(manifest, Files.readString(plan.resolve("manifest.json")));
  }

  /// Read the published identity from the world store after a successful command.
  private String publish(Path directory) throws IOException {
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    int result = Ae.run(arguments(), directory, output, output);
    assertEquals(0, result, bytes.toString(StandardCharsets.UTF_8));
    try (var entries = Files.list(root.resolve(".ae-world/plans"))) {
      var plans = entries.filter(path -> path.getFileName().toString().startsWith("p-")).toList();
      assertEquals(1, plans.size());
      return plans.getFirst().getFileName().toString();
    }
  }

  private static List<String> arguments() {
    return List.of("plan", "--assembly", "bay", "--snapshot", "bda553", "--registry", "0fd2c7");
  }

  @Test
  void requiresAnAssemblyAndRefusesUnsettledWorkFromAChildDirectory() throws IOException {
    create();
    var output = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    assertEquals(
        2, Ae.run(List.of("plan", "--snapshot", "ab", "--registry", "cd"), root, output, output));
    Path pending = root.resolve(".ae-world/ownership/pending.json");
    Files.createDirectories(pending.getParent());
    Files.writeString(pending, "{}");
    assertEquals(1, plan(root.resolve("bay"), "bay"));
    assertEquals("{}", Files.readString(pending));
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
    assertFalse(Files.exists(root.resolve("bay/.ae")));
  }

  /// Start with only the mandatory files.
  private void create() throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
  }

  private static int plan(Path directory, String assembly) {
    var output = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    return Ae.run(
        List.of("plan", "--assembly", assembly, "--snapshot", "ab", "--registry", "cd"),
        directory,
        output,
        output);
  }
}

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.SharedPlanReport;
import org.assemblyengine.engine.world.WorldPlanning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Start with an already enabled world. Planning cannot enable the feature itself.
class SharedPlanCommandTest {
  @TempDir Path root;

  /// Supply the exact protection inventory for the first assembly only.
  static void sharedWorld(Path root) throws IOException {
    PlanHashTest.oneBoxWorld(root);
    var store = root.resolve(".ae-world");
    Files.writeString(
        store.resolve("format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    var share =
        new JsonObject(
            Map.of(
                "dimension", new JsonString("minecraft:overworld"),
                "protections", new JsonArray(List.of())));
    var fields =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "format", new JsonInteger(1),
                "world", new JsonString("hall"),
                "shares", new JsonObject(Map.of("bay", share)),
                "published",
                    new JsonObject(Map.of("bay", new JsonString(Fingerprint.of(share).text())))));
    fields.put("fingerprint", new JsonString(Fingerprint.of(new JsonObject(fields)).text()));
    Files.write(
        store.resolve("protection-shares.json"), CanonicalJson.write(new JsonObject(fields)));
    Files.writeString(store.resolve("protections.json"), "{\"protections\":[],\"site\":\"hall\"}");
    Files.createDirectory(root.resolve("loft"));
    Files.writeString(
        root.resolve("loft/assembly.ae"),
        Files.readString(root.resolve("bay/assembly.ae")).replace("bay", "loft"));
    Files.writeString(
        root.resolve("loft/cells.ae"),
        "cells tile { box = { min = [1,0,1] max = [1,0,1] } block = \"minecraft:dirt\" }");
  }

  @Test
  void publishesThePreviewedStagesForTheSelectedAssembly() throws IOException {
    sharedWorld(root);
    yieldBay();
    var selected = WorldLayout.discoverAssembly(root.resolve("bay"), "loft");
    var preview =
        WorldPlanning.run(
            selected,
            new DigestPrefix("bda553"),
            new DigestPrefix("0fd2c7"),
            OptionalInt.of(1),
            SharedPlanReport.Mode.PREVIEW,
            () -> {
              throw new AssertionError("A preview cannot publish.");
            },
            _ -> {});
    assertFalse(preview.refused(), preview.text());
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
    assertFalse(Files.exists(root.resolve(".ae-world/ownership")));
    assertFalse(preview.details().members().containsKey("path"));
    var event = json("loft", 0);
    var fields = event.members();
    assertEquals(Set.of("event", "findings", "next", "path", "plan_id", "review"), fields.keySet());
    assertEquals(new JsonString("finished"), fields.get("event"));
    assertEquals(preview.details().members().get("plan_id"), fields.get("plan_id"));
    assertEquals(preview.details().members().get("review"), fields.get("review"));
    var id = ((JsonString) fields.get("plan_id")).value();
    assertEquals(new JsonString(".ae-world/plans/" + id), fields.get("path"));
    assertEquals(
        new JsonString("ae apply " + id + " --servers <file> --server <name>"), fields.get("next"));
    var plan = root.resolve(".ae-world/plans").resolve(id);
    assertTrue(Files.exists(plan.resolve("claims.json")));
    assertTrue(Files.exists(plan.resolve("stages.json")));
    assertTrue(Files.exists(plan.resolveSibling(id + ".coverage.json")));
    assertTrue(Files.readString(plan.resolve("manifest.json")).contains("\"assembly\":\"loft\""));
    var review = ((JsonObject) fields.get("review")).members();
    assertEquals(JsonBoolean.FALSE, review.get("blocking"));
    assertEquals(
        Set.of(
            "dimension",
            "blocking",
            "findings",
            "unplanned_assemblies",
            "take_outs",
            "cells",
            "proposals"),
        review.keySet());
    var finding = (JsonObject) ((JsonArray) review.get("findings")).elements().getFirst();
    assertEquals(new JsonString("AE4402"), finding.members().get("code"));
    assertEquals(new JsonString("bay.floor"), finding.members().get("element"));
    assertEquals(
        new JsonArray(List.of(new JsonInteger(1), new JsonInteger(0), new JsonInteger(1))),
        finding.members().get("at"));
    assertEquals(1, ((JsonArray) review.get("cells")).elements().size());
    assertTrue(run("loft", false, 0).contains("planned: .ae-world/plans/" + id));
  }

  @Test
  void showsAConflictWithoutSuggestingApply() throws IOException {
    sharedWorld(root);
    var event = json("bay", 0);
    var review = ((JsonObject) event.members().get("review")).members();
    assertEquals(JsonBoolean.TRUE, review.get("blocking"));
    assertEquals(
        new JsonArray(List.of(new JsonString("loft"))), review.get("unplanned_assemblies"));
    assertEquals(
        new JsonString("ae plan --assembly bay --snapshot <hash> --registry <hash> --stage 1"),
        event.members().get("next"));
    var text = run("bay", false, 0);
    assertTrue(text.contains("error[AE4401]"), text);
    assertTrue(text.contains("bay.floor") && text.contains("loft.tile"), text);
    assertTrue(text.contains("This plan blocks apply."), text);
    assertFalse(text.contains("ae apply"), text);
  }

  @Test
  void distinguishesTheDesignWinnerFromTheProposedBlock() throws IOException {
    sharedWorld(root);
    yieldBay();
    var text = run("bay", false, 0);
    assertTrue(text.contains("warning[AE4402]"), text);
    assertTrue(
        text.contains("Design loft.tile minecraft:dirt, proposed bay.floor minecraft:stone"), text);
  }

  @Test
  void showsTheActualSourceOfARefusedDesign() throws IOException {
    sharedWorld(root);
    Files.writeString(root.resolve("loft/cells.ae"), "cells tile {\n  box = [1, 2, }\n");
    var text = run("bay", false, 1);
    assertTrue(text.contains("loft/cells.ae:2:"), text);
    assertTrue(text.contains("box = [1, 2, }"), text);
    assertTrue(text.contains("^"), text);
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
  }

  @Test
  void keepsTheEffectiveStandingOfADowngradedPlanFinding() throws IOException {
    sharedWorld(root);
    Files.delete(root.resolve("bay/floor.ae"));
    Files.delete(root.resolve("loft/cells.ae"));
    var fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    var base = fixtures.resolve("plan-directory/door-and-floor-removed/.ae");
    for (var kind : List.of("snapshots", "registry")) {
      try (var files = Files.list(base.resolve(kind))) {
        var file = files.toList().getFirst();
        Files.copy(file, root.resolve(".ae-world").resolve(kind).resolve(file.getFileName()));
      }
    }
    var header = root.resolve("bay/assembly.ae");
    Files.writeString(header, Files.readString(header).replace("[0,0,0]", "[0,-1,0]"));
    Files.copy(
        fixtures.resolve("plan/downgrade-floating-cut/site/doorway.ae"),
        root.resolve("bay/doorway.ae"));
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    var status =
        Ae.run(
            List.of("plan", "--assembly", "bay", "--snapshot", "7bdb", "--registry", "f72c"),
            root,
            output,
            output);
    var text = bytes.toString(StandardCharsets.UTF_8);
    assertEquals(0, status, text);
    assertTrue(text.contains("warning[AE4090]"), text);
    assertTrue(text.contains("cells hollow {"), text);
    assertFalse(text.contains("This plan blocks apply."), text);
  }

  @Test
  void refusesUnknownAssembliesAndDamagedEvidenceWithoutPublishing() throws IOException {
    sharedWorld(root);
    var unknown = json("other", 1);
    assertEquals(new JsonString("failed"), unknown.members().get("event"));
    var path = ".ae-world/protection-shares.json";
    Files.delete(root.resolve(path));
    var refusal = json("bay", 1).members();
    assertEquals(new JsonString("refused"), refusal.get("event"));
    assertEquals(new JsonString(path), refusal.get("path"));
    assertTrue(((JsonString) refusal.get("message")).value().contains("AE4407"));
    assertFalse(refusal.containsKey("plan_id"));
    assertFalse(refusal.containsKey("next"));
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
  }

  private void yieldBay() throws IOException {
    Files.writeString(
        root.resolve("world.ae"),
        "world hall { format = 2 language = 1 } yields bay { to = [loft] }");
  }

  private JsonObject json(String assembly, int status) {
    var lines = run(assembly, true, status).lines().toList();
    assertEquals(assembly.equals("other") ? 1 : 2, lines.size());
    var result = CanonicalJson.read(lines.getLast().getBytes(StandardCharsets.UTF_8));
    return (JsonObject) ((ReadResult.Accepted) result).value();
  }

  private String run(String assembly, boolean json, int status) {
    var arguments = new ArrayList<String>();
    if (json) arguments.add("--json");
    arguments.addAll(
        List.of(
            "plan",
            "--assembly",
            assembly,
            "--snapshot",
            "bda553",
            "--registry",
            "0fd2c7",
            "--stage",
            "1"));
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    int actual = Ae.run(arguments, root.resolve("bay"), output, output);
    var text = bytes.toString(StandardCharsets.UTF_8);
    assertEquals(status, actual, text);
    return text;
  }
}

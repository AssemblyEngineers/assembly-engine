package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Check the public command boundary, claim files, history heads and pending decision schemas.
class SharedClaimsConformanceTest {
  @Test
  void previewsAndRefusesAnInvalidFingerprintWithoutChangingTheWorld(@TempDir Path root)
      throws IOException {
    Path store = PendingSolveSite.installWorld(root, "");
    var add =
        List.of(
            "--json",
            "world",
            "add-assembly",
            "--assembly",
            "loft",
            "--dimension",
            "minecraft:overworld",
            "--min",
            "0,80,0",
            "--max",
            "15,95,15");
    var before = CaseFiles.read(root);
    var preview = new ArrayList<>(add);
    preview.add("--preview");
    var result = CaseFiles.run(preview, root);
    assertEquals(0, result.status(), result::printed);
    assertTrue(result.out().contains("\"confirmed\":false"), result::printed);
    CaseFiles.assertSameFiles(before, CaseFiles.read(root));

    var confirm = new ArrayList<>(add);
    confirm.addAll(List.of("--confirm", "0".repeat(64)));
    var refusal = CaseFiles.run(confirm, root);
    assertEquals(1, refusal.status(), refusal::printed);
    assertTrue(refusal.out().contains("Invalid fingerprint"), refusal::printed);
    assertFalse(refusal.out().contains("\"fingerprint\":"), refusal::printed);
    CaseFiles.assertSameFiles(before, CaseFiles.read(root));
    assertFalse(Files.exists(root.resolve("loft")));
    assertFalse(Files.exists(store.resolve(".activation-next")));
  }

  @Test
  void distinguishesHeadFilesFromDimensionNamespacesInPendingChanges() throws IOException {
    var schema = SolveConformanceTest.schema("index-pending.schema.json", List.of());
    var path = Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims", "heads.jsonl");
    var rows = Files.readAllLines(path);
    var json = new ObjectMapper();
    var apply = rows.get(4).replace("minecraft/overworld/", "heads/overworld/");
    var removal = rows.get(8).replace("minecraft/overworld/", "heads/overworld/");
    var ordinary = (ObjectNode) json.readTree(apply);
    ordinary.remove("before");
    ordinary.remove("prepared");
    var files = (ObjectNode) ordinary.get("files");
    files.remove("heads/r-000000000001.json");
    files.remove("heads/overworld/r.0.0/c.0.0.claims.json");
    assertTrue(schema.validate(ordinary).isEmpty());
    assertTrue(schema.validate(json.readTree(apply)).isEmpty());
    assertTrue(schema.validate(json.readTree(removal)).isEmpty());
    assertTrue(
        schema
            .validate(
                json.readTree(rows.get(8).replace("minecraft/overworld/", "accepted/overworld/")))
            .isEmpty());
    var missing = json.readTree(removal);
    ((ObjectNode) missing.get("files")).remove("heads/a-000000000001.json");
    assertFalse(schema.validate(missing).isEmpty());
    var removed = json.readTree(removal);
    ((ObjectNode) removed.get("files")).putNull("heads/a-000000000001.json");
    assertFalse(schema.validate(removed).isEmpty());
  }

  @Test
  void validatesHeadShapeIndependentlyOfClaimAvailability() throws IOException {
    var schema =
        SolveConformanceTest.schema(
            "index-head.schema.json", List.of("index-manifest.schema.json"));
    var path = Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims", "heads.jsonl");
    var rows = Files.readAllLines(path);
    var json = new ObjectMapper();
    var apply = rows.get(2);
    var acceptance = rows.get(6);
    var earlier = apply.replaceFirst("\"claims\":\"[^\"]+\"", "\"claims\":null");
    for (var head : List.of(apply, acceptance, earlier, earlier.replace("true", "false"))) {
      assertTrue(schema.validate(json.readTree(head)).isEmpty(), head);
    }
    for (var invalid :
        List.of(
            apply.replace("true", "false"),
            apply.replace("r-000000000001", "a-000000000001"),
            acceptance.replace(
                "\"request\":null", "\"request\":\"" + "sha256:" + "0".repeat(64) + "\""),
            acceptance.replace(
                "\"chunks\":[\"minecraft/overworld/r.0.0/c.0.0.own\"]", "\"chunks\":[]"),
            apply.replace(".own", ".claims.json"),
            apply.replace("sha256:", "SHA256:"),
            apply.replace("\"world\":", "\"extra\":1,\"world\":"))) {
      assertFalse(schema.validate(json.readTree(invalid)).isEmpty(), invalid);
    }
  }

  @Test
  void requiresBothLinkTablesOnlyForSharedHistory() throws IOException {
    var manifest = SolveConformanceTest.schema("index-manifest.schema.json");
    var head =
        SolveConformanceTest.schema(
            "index-head.schema.json", List.of("index-manifest.schema.json"));
    var path = Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims", "heads.jsonl");
    var rows = Files.readAllLines(path);
    var json = new ObjectMapper();
    for (var number : List.of(2, 6)) {
      var record = (ObjectNode) json.readTree(rows.get(number));
      assertTrue(head.validate(record).isEmpty());
      record.remove("previous");
      assertFalse(head.validate(record).isEmpty());
    }
    for (var number : List.of(3, 7)) {
      var record = (ObjectNode) json.readTree(rows.get(number));
      assertTrue(manifest.validate(record).isEmpty());
      var links = record.remove("last");
      assertFalse(manifest.validate(record).isEmpty());
      record.remove(List.of("features", "claims", "heads"));
      assertTrue(manifest.validate(record).isEmpty());
      record.set("last", links);
      assertFalse(manifest.validate(record).isEmpty());
    }
  }

  @Test
  void settlementCannotPublishAnInterruptedActivation(@TempDir Path root) throws IOException {
    Path store = PendingSolveSite.installWorld(root, "");
    Files.writeString(store.resolve(".activation-pending"), "pending");
    var before = CaseFiles.read(root);
    var refusal = CaseFiles.run(List.of("--json", "world", "settle"), root);
    assertEquals(1, refusal.status(), refusal.printed());
    assertTrue(refusal.printed().contains(".ae-world/.activation-pending"), refusal::printed);
    CaseFiles.assertSameFiles(before, CaseFiles.read(root));
  }

  @Test
  void acceptsCanonicalPlanReceiptAndChunkAndRejectsMalformedEvidence() throws IOException {
    var schema =
        SolveConformanceTest.schema(
            "shared-claims.schema.json",
            List.of(
                "world-format.schema.json",
                "plan-cells.schema.json",
                "plan-manifest.schema.json",
                "receipt.schema.json"));
    var path = Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims", "first.jsonl");
    var rows = Files.readAllLines(path);
    assertEquals(3, rows.size());
    var json = new ObjectMapper();
    var plan = rows.getFirst();
    var receipt = rows.get(1);
    for (var invalid :
        List.of(
            receipt.replace("\"states\":", "\"unused\":"),
            receipt.replace("[1,1,1,0,1]", "[1,1,1,0]"),
            receipt.replace("[1,1,1,0,1]", "[1,1,1,0,1,0]"),
            receipt.replace("[1,1,1,0,1]", "[1,1,1,-1,1]"),
            receipt.replace("[1,1,1,0,1]", "{\"after\":null,\"at\":[1,1,1],\"before\":null}"),
            receipt.replace("\"unit\":null", "\"unit\":[[1,1,1]]"),
            plan.replace("\"states\":", "\"unused\":"),
            plan.replace("\"comparisons\":", "\"unused\":"),
            plan.replace("[1,1,1,0,1,1]", "[1,1,1,0,1]"),
            plan.replace("[1,1,1,0,1,1]", "[1,1,1,0,1,1,1]"),
            plan.replace("[1,1,1,0,1,1]", "[1,1,1,0,1,0]"),
            plan.replace("[1,1,1,0,1,1]", "[1,1,1,-1,1,1]"),
            plan.replace("[1,1,1,0,1,1]", "{\"at\":[1,1,1]}"),
            plan.replace("\"unit\":null", "\"unit\":[[1,1,1]]"),
            plan.replace("\"source\":null", "\"source\":\"r-000000000001\""),
            plan.replace("\"stage\":0", "\"stage\":-1"),
            plan.replace("\"stage\":0", "\"before\":null,\"stage\":0"),
            plan.replace("\"comparisons\":", "\"roles\":{},\"comparisons\":"),
            rows.getLast().replace("\"unit\":[[1,1,1]]", "\"unit\":null"))) {
      assertFalse(schema.validate(json.readTree(invalid)).isEmpty(), invalid);
    }
    var paired = receipt.replace("\"unit\":null", "\"unit\":[[1,1,1],[2,1,1]]");
    assertTrue(schema.validate(json.readTree(paired)).isEmpty());
    var supported =
        receipt
            .replace("\"supports\":[]", "\"supports\":[[1,0,1]]")
            .replace(
                "\"claims\":[{",
                "\"claims\":[{\"conditions\":[{\"blocks\":[],\"non_free\":true,\"same_owner\":false,\"side\":\"down\",\"sturdy\":false}],");
    assertTrue(schema.validate(json.readTree(supported)).isEmpty());
    var badCondition = supported.replace("\"sturdy\":false", "\"sturdy\":true");
    assertFalse(schema.validate(json.readTree(badCondition)).isEmpty());
    for (String row : rows.subList(1, 3)) {
      var missing = row.replace("\"source\":\"r-000000000001\"", "\"source\":null");
      assertFalse(schema.validate(json.readTree(missing)).isEmpty());
    }
    var proposed = plan.replace("\"unit\":null", "\"unit\":[[1,1,1],[2,1,1]]");
    assertTrue(schema.validate(json.readTree(proposed)).isEmpty());
    var duplicate =
        rows.getFirst()
            .replace("\"yields\":[]", "\"yields\":[[\"amber\",\"blue\"],[\"amber\",\"blue\"]]");
    assertFalse(schema.validate(json.readTree(duplicate)).isEmpty());
    for (String row : rows) {
      assertInstanceOf(
          ReadResult.Accepted.class, CanonicalJson.read(row.getBytes(StandardCharsets.UTF_8)));
      var errors = schema.validate(json.readTree(row));
      assertTrue(errors.isEmpty(), errors::toString);
      for (String invalid :
          List.of(
              row.replace("\"shared_claims\"", "\"published_values\""),
              row.replace("\"amber.a\"", "\"a\""),
              row.replace("\"supports\":[]", "\"supports\":[[1,1,1],[1,1,1]]"),
              row.replace("\"refresh\":null,", ""),
              row.replace("\"role\":\"test:soil\"", "\"role\":null"),
              row.replace("\"amber/dabs.ae\",1,5", "\"amber/dabs.ae\",0,5"),
              row.replace("\"world\":", "\"extra\":null,\"world\":"))) {
        assertFalse(schema.validate(json.readTree(invalid)).isEmpty(), invalid);
      }
    }
  }
}

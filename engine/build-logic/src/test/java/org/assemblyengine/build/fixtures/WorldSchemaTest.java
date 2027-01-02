package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.Schema;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Standalone documents distinguish original local identities from format 2 world identities.
class WorldSchemaTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String HASH = "sha256:" + "a".repeat(64);

  @Test
  void manifestNamesAndPathsFollowItsFormat() throws Exception {
    var schema = schema("plan-manifest");
    var world =
        (ObjectNode)
            JSON.readTree(
                """
                {"blocking":false,"dimension":"minecraft:overworld","elements":["front"],
                 "files":{"order.json":"%1$s","registry.json":"%1$s"},
                 "info":{"engine":{"build":"%1$s"},"snapshot":"%1$s"},"model":"%1$s",
                 "plan_id":"p-0123456789abcdef","roles":{},"data_files":["data/front.bin"]}
                """
                    .formatted(HASH));
    assertTrue(schema.validate(world).isEmpty());
    world.put("format", 2).put("world", "hall").put("assembly", "bay");
    assertFalse(schema.validate(world).isEmpty());
    world.putArray("elements").add("bay.front");
    assertFalse(schema.validate(world).isEmpty());
    world
        .putArray("data_files")
        .add(".ae-world/libraries/" + "b".repeat(64) + "/data/input.bin")
        .add("bay/data/solved/front.bin");
    world.putArray("releases").add("bay.back");
    world.put("released_through", 1);
    assertTrue(schema.validate(world).isEmpty());
    for (String field : new String[] {"format", "world", "assembly"}) {
      var incomplete = world.deepCopy();
      incomplete.remove(field);
      assertFalse(schema.validate(incomplete).isEmpty(), field);
    }
    world.putArray("releases").add("back");
    assertFalse(schema.validate(world).isEmpty());
  }

  @Test
  void bindingRowsRequireQualifiedDistinctPairs() throws Exception {
    var schema = schema("solution-bindings");
    var table = JSON.createObjectNode();
    assertTrue(schema.validate(table).isEmpty());
    var row = table.putObject("data/solved/front.bin").put("file", HASH);
    var pairs = row.putArray("bindings");
    pairs.addArray().add("bay.front").add("shape");
    assertTrue(schema.validate(table).isEmpty());
    pairs.addArray().add("bay.front").add("shape");
    assertFalse(schema.validate(table).isEmpty());
    pairs.removeAll().addArray().add("front").add("shape");
    assertFalse(schema.validate(table).isEmpty());
  }

  @Test
  void importedScopeIsQualifiedAndCanOnlyBeRemovedByAnIndexChange() throws Exception {
    var scope = schema("scope");
    var imported = JSON.createObjectNode().put("manifest", HASH);
    imported.putObject("elements").put("bay.front", 1);
    assertTrue(scope.validate(imported).isEmpty());
    imported.putObject("elements").put("front", 1);
    assertFalse(scope.validate(imported).isEmpty());

    var pending = schema("index-pending");
    var change = JSON.createObjectNode().put("after", HASH);
    var files = change.putObject("files").put("manifest.json", HASH).putNull("scope.json");
    assertTrue(pending.validate(change).isEmpty());
    files.put("scope.json", HASH);
    assertFalse(pending.validate(change).isEmpty());
  }

  @Test
  void sharedAcceptanceUpdatesBothFilesWithoutNamingAReceipt() throws Exception {
    var pending = schema("index-pending");
    var change = JSON.createObjectNode().put("after", HASH);
    var files = change.putObject("files").put("manifest.json", HASH);
    String chunk = "minecraft/overworld/r.0.0/c.0.0";
    files.putNull(chunk + ".own").putNull(chunk + ".claims.json");
    assertFalse(pending.validate(change).isEmpty());
    files.put("accepted/a-000000000001.json", HASH);
    assertFalse(pending.validate(change).isEmpty());
    change.put("before", HASH);
    files.put("heads/a-000000000001.json", HASH);
    assertTrue(pending.validate(change).isEmpty());
    change.put("receipt", "r-000000000001");
    assertFalse(pending.validate(change).isEmpty());
    change.remove("receipt");
    files.putNull("accepted/a-000000000001.json");
    assertFalse(pending.validate(change).isEmpty());
  }

  @Test
  void sharedPendingChangesRetainNumericalHistoryAndCanRemoveAnEmptyCompanion() throws Exception {
    var pending = schema("index-pending");
    var change =
        JSON.createObjectNode()
            .put("after", HASH)
            .put("prepared", HASH)
            .put("receipt", "r-000000000001");
    var files = change.putObject("files").put("manifest.json", HASH);
    String chunk = "minecraft/overworld/r.0.0/c.0.0";
    files.put(chunk + ".own", HASH).putNull(chunk + ".claims.json");
    assertFalse(pending.validate(change).isEmpty());
    change.put("before", HASH);
    files.put("heads/r-000000000001.json", HASH);
    assertTrue(pending.validate(change).isEmpty());
    files.putNull(chunk + ".own");
    assertTrue(pending.validate(change).isEmpty());
    files.remove(chunk + ".own");
    files.remove(chunk + ".claims.json");
    assertTrue(pending.validate(change).isEmpty());
    files.remove("heads/r-000000000001.json");
    assertFalse(pending.validate(change).isEmpty());
    change.put("rolls_back", "r-000000000001").put("receipt", "r-000000000002");
    files.put("heads/r-000000000002.json", HASH);
    assertTrue(pending.validate(change).isEmpty());
    files.putNull(chunk + ".own").putNull(chunk + ".claims.json");
    assertTrue(pending.validate(change).isEmpty());
    change.remove("prepared");
    assertFalse(pending.validate(change).isEmpty());
    change.remove("rolls_back");
    change.put("prepared", HASH);
    files.put(chunk + ".own", HASH).put("scope.json", HASH);
    assertFalse(pending.validate(change).isEmpty());
    files.remove("scope.json");
    change.remove("prepared");
    assertFalse(pending.validate(change).isEmpty());
  }

  @Test
  void sharedWritesRequireRollbackOrderEvenWhenTheTransactionFailed() throws Exception {
    var schema = schema("receipt");
    var receipt =
        JSON.createObjectNode()
            .put("format", 2)
            .put("world", "hall")
            .put("assembly", "bay")
            .put("kind", "apply")
            .put("plan_id", "p-0123456789abcdef")
            .put("receipt_id", "r-000000000001")
            .put("server", "sandbox")
            .put("state", "failed")
            .put("request", HASH);
    assertTrue(schema.validate(receipt).isEmpty());
    receipt.putArray("features").add("shared_claims");
    receipt.put("claims", HASH);
    assertFalse(schema.validate(receipt).isEmpty());
    receipt.putArray("rollback_order").add(0);
    assertTrue(schema.validate(receipt).isEmpty());
  }

  @Test
  void inspectionPathsShareOneNamespace() throws Exception {
    var schema = schema("inspection-record");
    String id = "p-0123456789abcdef";
    var record =
        JSON.createObjectNode().put("by", "reader").put("plan_id", id).put("snapshot", HASH);
    var renders = record.putArray("renders");
    for (String root : new String[] {".ae", ".ae-world", ".ae-world/history/legacy"}) {
      renders
          .removeAll()
          .addObject()
          .put("file", root + "/plans/" + id + "/renders/top.before.png")
          .put("hash", HASH);
      assertTrue(schema.validate(record).isEmpty(), root);
    }
    renders
        .addObject()
        .put("file", ".ae-world/plans/" + id + "/renders/top.after.png")
        .put("hash", HASH);
    assertFalse(schema.validate(record).isEmpty());
  }

  private static Schema schema(String name) throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var reading = ContractSchemas.load(repository, name + ".schema.json");
    assertTrue(reading.findings().isEmpty(), reading.findings().toString());
    return reading.loaded().orElseThrow().schema();
  }
}

package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.ConversionFixture;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks the receipt sequence and the status projection across the conversion boundary.
class WorldReceiptTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String HASH = "sha256:" + "a".repeat(64);
  private static final String ENTRY = ".ae-world/history/entries/r-000000000001/receipt.json";
  private static final ReceiptStore.Review REVIEW = new ReceiptStore.Review(Optional.empty());

  @TempDir Path root;

  @BeforeEach
  void create() throws IOException {
    Files.createDirectories(root.resolve("part"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world sample { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("part/assembly.ae"),
        "assembly part { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"sample\"}");
  }

  private static StoredReceipt prepare(ReceiptStore store) throws IOException {
    var inputs =
        new ReceiptStore.IndexOnlyInputs(
            PLAN,
            "sandbox",
            "minecraft:overworld",
            List.of(new StoredReceipt.ConfirmChunk(0, 0)),
            List.of());
    return store.prepareIndexOnly(inputs, REVIEW);
  }

  private static List<StoredReceipt> checked(ReceiptStore store) throws IOException {
    return switch (store.read()) {
      case Reading.Accepted<List<StoredReceipt>>(var receipts) -> receipts;
      case Reading.Refused<List<StoredReceipt>>(var refusal) -> throw new AssertionError(refusal);
    };
  }

  @Test
  void releaseLabelsSurviveRecoveryAndNeverChangeThePrefix() throws IOException {
    var layout = WorldLayout.open(root);
    var store = new ReceiptStore(layout);
    try (var _ = IndexFiles.lock(layout)) {
      var receipt = prepare(store);
      String release = store.aeVersion(receipt);
      assertEquals(ReceiptVersion.current(), release);
      assertFalse(release.isBlank());
      String bytes = Files.readString(root.resolve(ENTRY));
      String field = "\"ae_version\":\"" + release + "\",";
      assertTrue(bytes.contains(field));
      String prefix = Fingerprint.of(store.prefixReceipt(receipt)).text();
      Files.writeString(root.resolve(ENTRY), bytes.replace(field, ""));
      assertEquals("unknown", store.aeVersion(receipt));
      assertEquals(prefix, Fingerprint.of(store.prefixReceipt(receipt)).text());
      Files.writeString(root.resolve(ENTRY), bytes.replace(field, "\"ae_version\":\"1.2.3\","));
      var reopened = new ReceiptStore(WorldLayout.open(root));
      assertEquals(List.of(receipt), checked(reopened));
      assertEquals(prefix, Fingerprint.of(reopened.prefixReceipt(receipt)).text());
      var done = reopened.complete(receipt, new StoredReceipt.Status.Done(Optional.empty()));
      var indexed = reopened.markIndexed(done, HASH);
      assertEquals("1.2.3", reopened.aeVersion(indexed));
      assertEquals(List.of(indexed), checked(reopened));
      assertFalse(reopened.prefixReceipt(indexed).members().containsKey("ae_version"));
    }
  }

  @Test
  void answeredFailuresKeepTheirPreparingRelease() throws IOException {
    var layout = WorldLayout.open(root);
    var store = new ReceiptStore(layout);
    try (var _ = IndexFiles.lock(layout)) {
      var receipt =
          store.prepare(
              ReceiptStoreTestSupport.PLAN,
              ReceiptStoreTestSupport.SERVER,
              List.of(),
              ReceiptStoreTestSupport::request);
      var failed = store.complete(receipt, new StoredReceipt.Status.FailedUnanswered());
      assertEquals(ReceiptVersion.current(), store.aeVersion(failed));
      assertEquals(List.of(failed), checked(store));
    }
  }

  @Test
  void worldReceiptRequiresBothIdentitiesAndKeepsThePreparedId() throws IOException {
    var layout = WorldLayout.open(root);
    var store = new ReceiptStore(layout);
    try (var _ = IndexFiles.lock(layout)) {
      var receipt = prepare(store);
      assertEquals(List.of(receipt), checked(store));
      assertEquals("r-000000000001", receipt.id());
      assertFalse(Files.exists(root.resolve(".ae")));
      String bytes = Files.readString(root.resolve(ENTRY));
      assertTrue(bytes.contains("\"assembly\":\"part\""));
      assertTrue(bytes.contains("\"format\":2"));
      assertTrue(bytes.contains("\"world\":\"sample\""));
      Files.writeString(root.resolve(ENTRY), bytes.replace("sample", "other"));
      assertTrue(store.read() instanceof Reading.Refused<?>);
    }
  }

  @Test
  void completedReversalProjectsAnImportedApplyWithoutEditingTheOldEvidence() throws IOException {
    var old = new ReceiptStore(root);
    var done = new StoredReceipt.Status.Done(Optional.empty());
    var applied = old.markIndexed(old.complete(prepare(old), done), HASH);
    byte[] original =
        Files.readAllBytes(root.resolve("receipts/" + applied.id() + "/receipt.json"));
    Files.createDirectories(root.resolve(".ae-world/history"));
    Files.move(root.resolve("receipts"), root.resolve(".ae-world/history/entries"));
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":0,\"archive\":\""
            + HASH
            + "\",\"assembly\":\"part\",\"manifest\":null,\"plans\":{},\"receipts\":1},\"world\":\"sample\"}");
    var layout = WorldLayout.open(root);
    ConversionFixture.recordWithoutArchive(layout);
    var store = new ReceiptStore(layout);
    try (var _ = IndexFiles.lock(layout)) {
      assertEquals(List.of(applied), checked(store));
      assertEquals("unknown", store.aeVersion(applied));
      var extras = new ReceiptStore.RollbackExtras(List.of(), REVIEW);
      var reversal = store.prepareUnsentRollback(applied, "sandbox", extras);
      assertEquals("r-000000000002", reversal.id());
      var complete = store.complete(reversal, done);
      var projected = store.markRolledBack(applied, complete);
      assertArrayEquals(original, Files.readAllBytes(root.resolve(ENTRY)));
      var indexed = store.markIndexed(complete, HASH);
      assertEquals(ReceiptVersion.current(), store.aeVersion(indexed));
      assertEquals(List.of(projected, indexed), checked(store));
      assertArrayEquals(original, Files.readAllBytes(root.resolve(ENTRY)));
      assertEquals(oldPrefix(original), store.prefixReceipt(projected));
    }
  }

  private static JsonValue oldPrefix(byte[] bytes) {
    return ((ReadResult.Accepted) CanonicalJson.read(bytes)).value();
  }
}

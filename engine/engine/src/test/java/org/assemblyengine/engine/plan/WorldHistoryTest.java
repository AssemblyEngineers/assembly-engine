package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.ConversionFixture;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.ownership.OriginalHistory;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks solved-history prefix identity after qualification of the old owner and acceptance.
class WorldHistoryTest {
  private static final String DIMENSION = "minecraft:overworld";
  private static final Position AT = new Position(0, 0, 0);
  @TempDir Path root;

  @Test
  void theOldPrefixIncludesTheOriginalAcceptanceAndTheCheckedRequest() throws IOException {
    var site = new OriginalSite(root);
    var cell = PlanData.write(AT, PlanData.STONE, PlanData.DIRT, "grade");
    var plan = site.plan(DIMENSION, List.of(cell), List.of(), List.of(), 0);
    site.apply(plan.request(OptionalInt.empty()).orElseThrow(), Map.of(), 1);
    site.accept(AT, PlanData.DIRT, PlanData.AIR);
    var old =
        OriginalHistory.open(
            root, ElementWrites.Reads.of(root), DIMENSION, 100, _ -> Optional.of(PlanData.AIR));
    var before = old.prefix().orElseThrow();
    assertEquals(1, before.acceptances());
    var layout = moveEvidence(plan.planId());
    var projected =
        OriginalHistory.open(
            layout, ElementWrites.Reads.of(layout), DIMENSION, 100, _ -> Optional.of(PlanData.AIR));
    assertEquals(before, projected.prefix().orElseThrow());
    assertTrue(projected.contains(before));
    assertEquals(old.answer(AT), projected.answer(AT));
    var receipts =
        ((Reading.Accepted<List<org.assemblyengine.engine.receipt.StoredReceipt>>)
                new ReceiptStore(layout).read())
            .value();
    Path acceptance = layout.store().resolve("ownership/accepted/a-000000000001.json");
    Files.writeString(acceptance, Files.readString(acceptance).replace("grade", "other"));
    assertTrue(IndexReader.whole(layout, receipts) instanceof Reading.Refused<?>);
  }

  /// Move the checked evidence as a conversion would, retaining original fingerprints.
  private WorldLayout moveEvidence(String id) throws IOException {
    Path store = root.resolve(".ae-world");
    Files.createDirectories(root.resolve("part"));
    Files.createDirectories(store.resolve("history/legacy"));
    Files.move(root.resolve(".ae/plans"), store.resolve("history/legacy/plans"));
    Files.move(root.resolve("receipts"), store.resolve("history/entries"));
    Files.move(root.resolve("index"), store.resolve("ownership"));
    String manifest =
        Fingerprint.of(Files.readAllBytes(store.resolve("ownership/manifest.json"))).text();
    String plan =
        Fingerprint.of(
                Files.readAllBytes(store.resolve("history/legacy/plans/" + id + "/manifest.json")))
            .text();
    Files.writeString(root.resolve("world.ae"), "world sample { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("part/assembly.ae"),
        "assembly part { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        store.resolve("format.json"),
        "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":1,\"archive\":\""
            + plan
            + "\",\"assembly\":\"part\",\"manifest\":\""
            + manifest
            + "\",\"plans\":{\""
            + id
            + "\":\""
            + plan
            + "\"},\"receipts\":1},\"world\":\"sample\"}");
    Files.writeString(
        store.resolve("ownership/scope.json"),
        "{\"elements\":{\"part.grade\":1},\"manifest\":\"" + manifest + "\"}");
    var layout = WorldLayout.open(root);
    ConversionFixture.recordWithoutArchive(layout);
    return layout;
  }
}

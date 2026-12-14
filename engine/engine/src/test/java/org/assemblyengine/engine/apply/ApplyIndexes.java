package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Ownership index arrangements shared by apply tests.
final class ApplyIndexes {
  private ApplyIndexes() {}

  // Gives the site a done apply receipt of another cell, merged into an index whose only entry is
  // the role `core:base` as given.
  static void indexHolding(Path site, String planId, IndexManifest.Role base) throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var cell = new Cell(new Position(5, 0, 0), air, stone);

    StoredReceipt done =
        IndexSites.done(
            site,
            planId,
            id ->
                new TransactionRequest(
                    planId + ":" + id,
                    "minecraft:overworld",
                    1728600,
                    Map.of(),
                    List.of(List.of(cell))));

    var roles = new TreeMap<String, IndexManifest.Role>(Map.of("core:base", base));
    IndexSites.hold(
        site, done, new IndexManifest(new TreeMap<>(), roles, 1, 2, new TreeMap<>(), ""));
  }
}

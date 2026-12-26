package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what a plan reads of the index after a saved solve asked it, beside what it reads alone.
class StoreReadsTest {
  private static final String OVERWORLD = "minecraft:overworld";
  private static final Chunk WRITTEN = Chunk.of(OVERWORLD, new Position(0, 0, 0));
  private static final Chunk EMPTY = Chunk.of(OVERWORLD, new Position(32, 0, 0));

  @TempDir Path site;

  private void oneRecord() throws IOException {
    var stone = new IndexSites.Block(0, 0, 0, "minecraft:stone", Map.of(), Optional.empty());
    IndexSites.applied(
        site,
        "p-0000000000000001",
        OVERWORLD,
        Map.of(),
        List.of(new IndexSites.Share("x", Optional.empty(), List.of(stone))),
        IndexSites.Merge.MERGED);
  }

  private static IndexReader.PlanScope scope(Chunk... chunks) {
    return new IndexReader.PlanScope(List.of(chunks), OVERWORLD, Set.of("x"));
  }

  @Test
  void aPlanReadsNoChunkFileThatASavedSolveRead() throws IOException {
    oneRecord();
    var reads = new StoreReads(site);
    var receipts = reads.receipts().orElseThrow();
    assertTrue(reads.index(receipts, OVERWORLD).isPresent());
    Files.write(site.resolve("index/" + WRITTEN.path()), new byte[] {1});

    assertInstanceOf(Reading.Accepted.class, reads.forPlan(receipts, scope(WRITTEN)));
    Reading<IndexView> alone = new StoreReads(site).forPlan(receipts, scope(WRITTEN));
    assertInstanceOf(Reading.Refused.class, alone);
  }

  @Test
  void aPlanStillRefusesAFileThatTheManifestDoesNotList() throws IOException {
    oneRecord();
    var reads = new StoreReads(site);
    var receipts = reads.receipts().orElseThrow();
    assertTrue(reads.index(receipts, OVERWORLD).isPresent());
    Path stray = site.resolve("index/" + EMPTY.path());
    Files.createDirectories(stray.getParent());
    Files.write(stray, new byte[] {1});

    assertInstanceOf(Reading.Refused.class, reads.forPlan(receipts, scope(WRITTEN, EMPTY)));
  }
}

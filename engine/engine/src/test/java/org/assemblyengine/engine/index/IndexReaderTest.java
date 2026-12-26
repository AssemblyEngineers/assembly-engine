package org.assemblyengine.engine.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.apply.IndexVerifier;
import org.assemblyengine.engine.command.IndexVerified;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what a partial read takes of the index beside a whole one: the manifest and the chunk files
/// of its set alone, and no index while a change is pending. The refusals of each rule are the
/// cases of `engine/conformance/fixtures/index/`, which `IndexConformanceTest` reads.
class IndexReaderTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final Chunk NEAR = Chunk.of("minecraft:overworld", new Position(0, 0, 0));
  private static final Chunk FAR = Chunk.of("minecraft:overworld", new Position(32, 0, 0));

  @TempDir Path site;

  private static IndexView accepted(Reading<IndexView> reading) {
    return ((Reading.Accepted<IndexView>) reading).value();
  }

  private static Refusal refused(Reading<IndexView> reading) {
    return ((Reading.Refused<IndexView>) reading).refusal();
  }

  // Merges an apply of one cell in each of two chunks.
  private void twoChunks() throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var unit =
        List.of(
            new Cell(new Position(0, 0, 0), air, stone),
            new Cell(new Position(32, 0, 0), air, stone));

    StoredReceipt done =
        IndexSites.done(
            site,
            PLAN,
            id ->
                new TransactionRequest(
                    PLAN + ":" + id, "minecraft:overworld", 1728600, Map.of(), List.of(unit)));

    IndexSites.merge(site, done, IndexSites.plan(PLAN, new ReceiptStore(site).request(done), "x"));
  }

  private List<StoredReceipt> receipts() throws IOException {
    return ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(site).read()).value();
  }

  @Test
  void readsOnlyTheChunkFilesOfItsSetSoABrokenFileOutsideItDoesNotRefuse() throws IOException {
    twoChunks();
    Files.write(site.resolve("index/" + FAR.path()), new byte[] {1});

    var part = accepted(IndexReader.part(site, receipts(), List.of(NEAR)));

    assertEquals(List.of(NEAR.path()), List.copyOf(part.chunks().keySet()));
    assertEquals(1, part.recordCount());

    var refused = refused(IndexReader.part(site, receipts(), List.of(NEAR, FAR)));

    assertEquals(Cause.FINGERPRINT_MISMATCH, refused.cause());
    assertEquals("index/" + FAR.path(), refused.file().orElseThrow());
    assertEquals(Cause.FINGERPRINT_MISMATCH, refused(IndexReader.whole(site, receipts())).cause());
  }

  // Merges an apply of one cell in the dimension, after those already merged.
  private void oneCellIn(String dimension) throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var unit = List.of(new Cell(new Position(0, 0, 0), air, stone));

    StoredReceipt done =
        IndexSites.done(
            site,
            PLAN,
            id ->
                new TransactionRequest(
                    PLAN + ":" + id, dimension, 1728600, Map.of(), List.of(unit)));

    IndexSites.merge(site, done, IndexSites.plan(PLAN, new ReceiptStore(site).request(done), "x"));
  }

  @Test
  void readsEveryChunkFileOfTheDimensionBesideItsSetAndNoFileOfAnotherDimension()
      throws IOException {
    twoChunks();
    oneCellIn("minecraft:the_nether");
    Chunk nether = Chunk.of("minecraft:the_nether", new Position(0, 0, 0));
    // The nether's file is broken, so a read that took it would refuse.
    Files.write(site.resolve("index/" + nether.path()), new byte[] {1});

    var part =
        accepted(IndexReader.partWithDimension(site, receipts(), List.of(), "minecraft:overworld"));

    // Both overworld files, though the set given was empty, and not the nether's.
    assertEquals(List.of(NEAR.path(), FAR.path()), List.copyOf(part.chunks().keySet()));
    assertEquals(2, part.recordCount());

    // The set given is read besides, in any dimension.
    var withNether =
        refused(
            IndexReader.partWithDimension(
                site, receipts(), List.of(nether), "minecraft:overworld"));

    assertEquals(Cause.FINGERPRINT_MISMATCH, withNether.cause());
  }

  @Test
  void refusesAPartOfADimensionWhenOneOfItsChunkFilesIsBroken() throws IOException {
    twoChunks();
    Files.write(site.resolve("index/" + FAR.path()), new byte[] {1});

    var refused =
        refused(
            IndexReader.partWithDimension(site, receipts(), List.of(NEAR), "minecraft:overworld"));

    assertEquals(Cause.FINGERPRINT_MISMATCH, refused.cause());
    assertEquals("index/" + FAR.path(), refused.file().orElseThrow());
  }

  @Test
  void extendsAPartByTheChunkFilesItLacksAndReadsNoneAgain() throws IOException {
    twoChunks();
    var near = accepted(IndexReader.part(site, receipts(), List.of(NEAR)));

    var both = accepted(IndexReader.extend(site, receipts(), near, List.of(NEAR, FAR)));

    assertEquals(List.of(NEAR.path(), FAR.path()), List.copyOf(both.chunks().keySet()));
    assertEquals(2, both.recordCount());

    // Both files are broken now. Only the one that the part lacks is read, and refused.
    Files.write(site.resolve("index/" + NEAR.path()), new byte[] {1});
    Files.write(site.resolve("index/" + FAR.path()), new byte[] {1});
    var refused = refused(IndexReader.extend(site, receipts(), near, List.of(NEAR, FAR)));

    assertEquals("index/" + FAR.path(), refused.file().orElseThrow());
  }

  // Lays the index out as an earlier build did: every chunk file named `.own.gz` and the manifest
  // listing it by that name.
  private void oldLayout() throws IOException {
    twoChunks();
    Path manifest = site.resolve("index/manifest.json");
    Files.writeString(
        manifest,
        Files.readString(manifest, StandardCharsets.UTF_8).replace(".own\"", ".own.gz\""),
        StandardCharsets.UTF_8);

    for (Chunk chunk : List.of(NEAR, FAR)) {
      Path file = site.resolve("index/" + chunk.path());
      Files.move(file, file.resolveSibling(file.getFileName() + ".gz"));
    }
  }

  @Test
  void refusesAWholeReadOfAnIndexWhoseChunkFilesAreGzipFiles() throws IOException {
    oldLayout();

    var refused = refused(IndexReader.whole(site, receipts()));

    assertEquals(Cause.WRONG_FILES, refused.cause());
    assertEquals("index", refused.file().orElseThrow());
    assertEquals("index/" + NEAR.path() + ".gz is not a file of the index", refused.reason());
  }

  @Test
  void refusesAPartialReadOfAnIndexWhoseManifestListsGzipFiles() throws IOException {
    oldLayout();

    for (Reading<IndexView> reading :
        List.of(
            IndexReader.part(site, receipts(), List.of(NEAR)),
            IndexReader.partWithDimension(site, receipts(), List.of(), "minecraft:overworld"))) {
      var refused = refused(reading);

      assertEquals(Cause.INVALID_MEMBERS, refused.cause());
      assertEquals("index/manifest.json", refused.file().orElseThrow());
      assertTrue(refused.reason().contains("is not a chunk path"), refused.reason());
    }
  }

  @Test
  void refusesTheIndexWhileAChangeIsPendingWholeOrInPart() throws IOException {
    twoChunks();
    Files.writeString(site.resolve(".ae/index/pending.json"), "{}", StandardCharsets.UTF_8);

    for (Reading<IndexView> reading :
        List.of(
            IndexReader.whole(site, receipts()), IndexReader.part(site, receipts(), List.of()))) {
      var refused = refused(reading);
      assertEquals(
          new Refusal(Cause.PENDING, refused.reason(), Optional.of(".ae/index/pending.json")),
          refused);
      assertEquals(Code.INDEX, refused.finding(Code.INDEX).code());
      assertEquals(Cause.PENDING, refused.finding(Code.INDEX).cause());
    }
  }

  @Test
  void acceptsASiteWithNoIndexAsAnEmptyOne() throws IOException {
    var view = accepted(IndexReader.whole(site, List.of()));

    assertFalse(view.exists());
    assertEquals(0, view.recordCount());
    assertEquals(IndexManifest.empty(), view.manifest());
    assertEquals(Optional.empty(), view.manifest().writtenBy());
    assertEquals(1, view.manifest().nextElement());
    assertEquals(1, view.manifest().nextRole());
    assertThrows(IllegalStateException.class, view.manifest()::bytes);
  }

  @Test
  void verifiesTheReceiptOfAWrittenManifest() throws IOException {
    twoChunks();

    assertEquals(
        new Outcome.Done<>(new IndexVerified(2, Optional.of("r-000000000001"), 2)),
        new IndexVerifier(site).verify());
  }
}

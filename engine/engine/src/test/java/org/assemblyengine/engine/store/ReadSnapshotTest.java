package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what the reader of a stored snapshot returns for a file it accepts: every member `ae plan`
/// reads, and each chunk as it is stored, whether read in full or not.
class ReadSnapshotTest {
  @TempDir Path site;
  private static final Path SNAPSHOT =
      Path.of(
          System.getProperty("assembly.fixtureRoot"),
          "snapshot-store",
          "snapshot",
          ".ae",
          "snapshots",
          "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");

  @Test
  void returnsTheBoxTheHeightAndEveryChunkOfAnAcceptedSnapshot() throws IOException {
    byte[] file = Files.readAllBytes(SNAPSHOT);

    var accepted =
        assertInstanceOf(
            SnapshotLoad.class,
            assertInstanceOf(
                    Reading.Accepted.class,
                    StoreReader.readSnapshot(SNAPSHOT.getFileName().toString(), file))
                .value());

    assertEquals(StoreReader.digest(file), accepted.digest());
    var snapshot = assertInstanceOf(StoredSnapshot.class, accepted.snapshot());
    assertEquals(".ae/snapshots/" + SNAPSHOT.getFileName(), accepted.path());
    assertEquals("minecraft:overworld", snapshot.dimension());
    assertEquals(-64, snapshot.minY());
    assertEquals(384, snapshot.height());
    assertEquals(new Snapshot.Area(0, 0, 4, 1), snapshot.box());
    var chest =
        new Content.WithPayload(
            "minecraft:chest",
            Map.of("facing", "north", "type", "single", "waterlogged", "false"),
            "CgAACQAFSXRlbXMAAAAAAAA=");
    assertEquals(
        List.of(
            new SnapshotChunk.Ok(
                new ChunkPos(0, 0),
                List.of(
                    new Content.Plain("minecraft:bedrock", Map.of()),
                    new Content.Plain("minecraft:stone", Map.of()),
                    chest,
                    new Content.Plain("minecraft:air", Map.of())),
                List.of(
                    new SnapshotChunk.Run(0, 256),
                    new SnapshotChunk.Run(1, 16128),
                    new SnapshotChunk.Run(2, 1),
                    new SnapshotChunk.Run(3, 81919))),
            new SnapshotChunk.Missing(new ChunkPos(1, 0), ChunkStatus.UNSAFE),
            new SnapshotChunk.Missing(new ChunkPos(2, 0), ChunkStatus.UNGENERATED),
            new SnapshotChunk.Missing(new ChunkPos(3, 0), ChunkStatus.UNREADABLE)),
        snapshot.chunks());
  }

  @Test
  void retainsTheCheckedBytesWithoutSharingTheInputOrOutputArray() throws IOException {
    byte[] file = Files.readAllBytes(SNAPSHOT);
    byte[] expected = file.clone();
    var accepted =
        (SnapshotLoad)
            ((Reading.Accepted<?>)
                    StoreReader.readSnapshot(SNAPSHOT.getFileName().toString(), file))
                .value();

    file[0] = 0;
    accepted.bytes()[0] = 0;

    assertArrayEquals(expected, accepted.bytes());
  }

  @Test
  void refusesAFileUnderAnotherNameAtTheNameStageWithoutReturningASnapshot() throws IOException {
    byte[] file = Files.readAllBytes(SNAPSHOT);

    var refused =
        assertInstanceOf(Reading.Refused.class, StoreReader.readSnapshot("snapshot.json", file));

    assertEquals(Cause.MISNAMED, refused.refusal().cause());
  }

  @Test
  void refusesBytesThatAreNotCanonicalAtTheCanonicalStage() {
    var refused =
        assertInstanceOf(Reading.Refused.class, StoreReader.readSnapshot("x.json", new byte[0]));

    assertEquals(Cause.NOT_CANONICAL, refused.refusal().cause());
  }

  @Test
  void loadsTheAcceptedFileByPrefix() throws Exception {
    String name = copyFixture("snapshot");

    var loaded =
        assertInstanceOf(
            SnapshotLoad.class,
            assertInstanceOf(
                    Outcome.Done.class,
                    new SnapshotStore(site).loadSnapshot(new DigestPrefix(name.substring(0, 5))))
                .value());

    assertEquals(name.substring(0, 64), loaded.digest());
    assertEquals("minecraft:overworld", loaded.snapshot().dimension());
  }

  @Test
  void reportsUnknownAndAmbiguousPrefixes() throws Exception {
    assertFinding("abc", Cause.UNKNOWN, Place.NONE);

    Path directory = Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.writeString(directory.resolve("abc" + "0".repeat(61) + ".json"), "{}");
    Files.writeString(directory.resolve("abc" + "1".repeat(61) + ".json"), "{}");

    assertFinding("abc", Cause.AMBIGUOUS, Place.NONE);
  }

  @Test
  void reportsEachFoundFileRefusalAtItsFileWithTheRequestedPrefix() throws Exception {
    for (var example :
        Map.of(
                "snapshot-not-canonical", Cause.NOT_CANONICAL,
                "snapshot-misnamed", Cause.MISNAMED,
                "snapshot-cells-in-unknown-chunk", Cause.INVALID_MEMBERS,
                "snapshot-chunk-order", Cause.INVALID_CHUNKS)
            .entrySet()) {
      String name = copyFixture(example.getKey());
      String prefix = name.substring(0, 8);
      assertFinding(prefix, example.getValue(), new Place.WholeFile(".ae/snapshots/" + name));
    }
  }

  private void assertFinding(String prefix, Cause cause, Place place) throws Exception {
    var unusable =
        assertInstanceOf(
            Outcome.Refused.class, new SnapshotStore(site).loadSnapshot(new DigestPrefix(prefix)));
    assertEquals(
        List.of(new Finding.Named(Code.STORED_FILE, cause, place, prefix)), unusable.findings());
  }

  private String copyFixture(String fixture) throws IOException {
    Path directory =
        SNAPSHOT
            .getParent()
            .getParent()
            .getParent()
            .getParent()
            .resolve(fixture)
            .resolve(".ae/snapshots");
    Path source = StoredNames.first(directory);

    Path target =
        Files.createDirectories(site.resolve(".ae/snapshots")).resolve(source.getFileName());
    Files.copy(source, target);
    return source.getFileName().toString();
  }
}

package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the stream reader of stored snapshots to the tree reader: the same snapshot for every file
/// the tree reader accepts, nothing for every file it refuses, no object for each run number, and
/// one decode of the same bytes while snapshots are shared.
class SnapshotStreamTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Pattern STORED = Pattern.compile("[0-9a-f]{64}\\.json");
  private static final int CHUNKS = 32;
  private static final int CELLS = 16 * 16 * 16;
  private static final int NUMBERS_PER_CHUNK = 2 * CELLS;
  // Decoding keeps two copies of the file, grows each chunk's number buffer by doubling and keeps
  // the runs as an int and a long per pair, about 27 bytes for each run number of this snapshot. A
  // tree of the same file costs about 164 for each, and a JsonInteger alone is 16, so an object for
  // each number goes past 40.
  private static final int MAX_BYTES_PER_NUMBER = 40;
  private static final String HEADER =
      "],\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":7}";
  private static final String VALID =
      "{\"box\":{\"count_x\":2,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":["
          + "{\"biomes\":{\"palette\":[\"minecraft:plains\"],\"runs\":[0,64]},\"chunk\":[0,0],"
          + "\"palette\":[{\"block\":\"minecraft:air\",\"properties\":{}},"
          + "{\"block\":\"minecraft:chest\",\"payload\":\"CgAACQAFSXRlbXMAAAAAAAA=\","
          + "\"properties\":{\"facing\":\"north\"}}],"
          + "\"runs\":[0,4000,1,96],\"status\":\"ok\"},"
          + "{\"biomes\":{\"palette\":[\"minecraft:desert\"],\"runs\":[0,64]},\"chunk\":[1,0],"
          + "\"palette\":[{\"block\":\"minecraft:stone\",\"properties\":{}}],"
          + "\"runs\":[0,4096],\"status\":\"ok\"}"
          + HEADER;

  @Test
  void readsEveryStoredSnapshotOfTheFixturesAsTheTreeReaderDoes() throws IOException {
    List<Path> files;
    try (Stream<Path> paths = Files.walk(FIXTURES)) {
      files =
          paths
              .filter(Files::isRegularFile)
              .filter(path -> STORED.matcher(path.getFileName().toString()).matches())
              .filter(path -> path.getParent().getFileName().toString().equals("snapshots"))
              .sorted()
              .toList();
    }

    assertFalse(files.isEmpty());
    for (Path file : files) {
      byte[] bytes = Files.readAllBytes(file);
      assertEquals(tree(bytes), SnapshotStream.read(bytes), file.toString());
    }
  }

  @Test
  void readsWhatTheTreeReaderAcceptsAndNothingOfWhatItRefuses() {
    List<String> files =
        List.of(
            VALID,
            VALID.replace("{\"box\"", "{\"a\":1,\"box\""),
            VALID.replace("\"chunk\":[1,0],", "\"chunk\":[1,0],\"extra\":1,"),
            VALID.replace("[0,4096]", "[0,-4096]"),
            VALID.replace("[0,4096]", "[0,4095,1]"),
            VALID.replace("[0,4096]", "[0,\"4096\"]"),
            VALID.replace("[0,4096]", "[]"),
            VALID.replace(",\"runs\":[0,4096]", ""),
            VALID.replace("[0,4096]", "[0,4095]"),
            VALID.replace("[0,4096]", "[1,4096]"),
            VALID.replace("\"palette\":[\"minecraft:desert\"]", "\"palette\":[]"),
            VALID.replace(
                "\"runs\":[0,64]},\"chunk\":[1,0]", "\"runs\":[0,64],\"x\":1},\"chunk\":[1,0]"),
            VALID.replace("\"chunk\":[1,0]", "\"chunk\":[0,0]"),
            VALID.replace("\"status\":\"ok\"}" + HEADER, "\"status\":\"unsafe\"}" + HEADER),
            VALID.replace("\"height\":16", "\"height\":15"),
            VALID.replace("\"count_x\":2", "\"count_x\":3"),
            VALID.replace("{\"box\"", "{ \"box\""),
            VALID.replace(
                "{\"palette\":[\"minecraft:desert\"],\"runs\":[0,64]}", "{\"runs\":[0,64]}"),
            VALID.replace(
                "{\"palette\":[\"minecraft:desert\"],\"runs\":[0,64]}",
                "{\"palette\":[\"minecraft:desert\"]}"),
            VALID.replace("{\"palette\":[\"minecraft:desert\"],\"runs\":[0,64]}", "[0,64]"),
            VALID.replace("{\"palette\":[\"minecraft:desert\"],\"runs\":[0,64]}", "{}"),
            VALID.substring(0, VALID.indexOf("{\"biomes\":{\"palette\":[\"minecraft:desert\"]"))
                + "{\"chunk\":[1,0],\"status\":\"ungenerated\"}"
                + HEADER,
            VALID.substring(0, VALID.indexOf("{\"biomes\":{\"palette\":[\"minecraft:desert\"]"))
                + "{\"chunk\":[1,0],\"palette\":[],\"status\":\"unreadable\"}"
                + HEADER);

    for (String file : files) {
      byte[] bytes = bytes(file);
      assertEquals(tree(bytes), SnapshotStream.read(bytes), file);
    }
    assertTrue(SnapshotStream.read(bytes(VALID)).isPresent());
  }

  @Test
  void decodesRunNumbersWithoutAnObjectForEach() {
    byte[] file = bytes(singleRuns(CHUNKS));
    String name = StoredKind.SNAPSHOT.fileName(StoreReader.digest(file));
    var memory = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    assertTrue(memory.isThreadAllocatedMemoryEnabled());
    StoreReader.readSnapshot(name, bytes(singleRuns(1)));

    // Counts bytes allocated by this thread, not elapsed time, heap occupancy or GC behavior.
    long before = memory.getCurrentThreadAllocatedBytes();
    Reading<SnapshotLoad> read = StoreReader.readSnapshot(name, file);
    long allocated = memory.getCurrentThreadAllocatedBytes() - before;

    long numbers = (long) CHUNKS * NUMBERS_PER_CHUNK;
    assertInstanceOf(Reading.Accepted.class, read);
    assertTrue(
        allocated < numbers * MAX_BYTES_PER_NUMBER,
        () -> allocated + " allocated bytes for " + numbers + " run numbers");
  }

  @Test
  void decodesTheSameBytesOnceForEveryOperation() {
    byte[] file = bytes(VALID);
    String name = StoredKind.SNAPSHOT.fileName(StoreReader.digest(file));

    List<StoredSnapshot> shared =
        DecodedSnapshots.sharing(
            () -> List.of(snapshot(StoreReader.readSnapshot(name, file)), tile(name, file)));
    List<StoredSnapshot> apart =
        List.of(snapshot(StoreReader.readSnapshot(name, file)), tile(name, file));

    assertSame(shared.get(0), shared.get(1));
    assertSame(shared.get(0), apart.get(0));
    assertSame(apart.get(0), apart.get(1));
    assertEquals(tree(file).orElseThrow(), shared.get(0));
  }

  @Test
  void aSessionThatReadManySnapshotsHoldsOnlyTheOneItStillUses() throws Exception {
    var left = new ArrayList<WeakReference<StoredSnapshot>>();
    for (int chunks = 1; chunks <= 12; chunks++) {
      byte[] file = bytes(singleRuns(chunks));
      left.add(new WeakReference<>(tile(name(file), file)));
    }
    byte[] current = bytes(VALID);
    StoredSnapshot used = tile(name(current), current);

    // A collection may leave a reference for the next one, so this asks more than once.
    for (int asked = 0; asked < 50 && !left.stream().allMatch(at -> at.refersTo(null)); asked++) {
      System.gc();
      Thread.sleep(20);
      assertSame(used, tile(name(current), current));
    }

    assertEquals(0, left.stream().filter(at -> !at.refersTo(null)).count());
  }

  private static String name(byte[] file) {
    return StoredKind.SNAPSHOT.fileName(StoreReader.digest(file));
  }

  @Test
  void keepsEachSnapshotUnderTheDigestOfItsOwnBytes() {
    byte[] first = bytes(VALID);
    byte[] second = bytes(singleRuns(2));
    String firstName = StoredKind.SNAPSHOT.fileName(StoreReader.digest(first));
    String secondName = StoredKind.SNAPSHOT.fileName(StoreReader.digest(second));

    List<StoredSnapshot> shared =
        DecodedSnapshots.sharing(() ->
            List.of(
                snapshot(StoreReader.readSnapshot(firstName, first)),
                tile(secondName, second),
                snapshot(StoreReader.readSnapshot(secondName, second)),
                tile(firstName, first)));

    StoredSnapshot firstApart = tree(first).orElseThrow();
    StoredSnapshot secondApart = tree(second).orElseThrow();
    assertEquals(List.of(firstApart, secondApart, secondApart, firstApart), shared);
    assertNotEquals(firstApart, secondApart);
  }

  @Test
  void aSharedDecodeStillRefusesBytesUnderAnotherName() {
    byte[] file = bytes(VALID);
    String name = StoredKind.SNAPSHOT.fileName(StoreReader.digest(file));
    String other = StoredKind.SNAPSHOT.fileName(StoreReader.digest(bytes("{}")));

    Reading<SnapshotLoad> misnamed =
        DecodedSnapshots.sharing(() -> {
          StoreReader.readSnapshot(name, file);
          return StoreReader.readSnapshot(other, file);
        });

    var refused = assertInstanceOf(Reading.Refused.class, misnamed);
    assertEquals(Cause.MISNAMED, refused.refusal().cause());
  }

  /// What the tree reader gives for the bytes: the snapshot it accepts, or nothing.
  private static Optional<StoredSnapshot> tree(byte[] bytes) {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)) {
      return Optional.empty();
    }
    try {
      return Optional.of(SnapshotFile.read(Tree.of(accepted.value(), Cause.INVALID_MEMBERS, "")));
    } catch (Abort _) {
      return Optional.empty();
    }
  }

  private static StoredSnapshot snapshot(Reading<SnapshotLoad> read) {
    return (StoredSnapshot) ((Reading.Accepted<SnapshotLoad>) read).value().snapshot();
  }

  private static StoredSnapshot tile(String name, byte[] bytes) {
    return ((Reading.Accepted<StoredSnapshot>) StoreReader.readTile(name, bytes)).value();
  }

  /// A row of `ok` chunks whose every cell is a run of its own, alternating two blocks.
  private static String singleRuns(int chunks) {
    var file = new StringBuilder("{\"box\":{\"count_x\":");
    file.append(chunks).append(",\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[");
    for (int x = 0; x < chunks; x++) {
      file.append(x == 0 ? "" : ",").append("{\"chunk\":[").append(x).append(",0],");
      file.append("\"palette\":[{\"block\":\"minecraft:air\",\"properties\":{}},");
      file.append("{\"block\":\"minecraft:stone\",\"properties\":{}}],\"runs\":[");
      for (int cell = 0; cell < CELLS; cell++) {
        file.append(cell == 0 ? "" : ",").append(cell % 2).append(",1");
      }
      file.append("],\"status\":\"ok\"}");
    }
    return file.append(HEADER).toString();
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}

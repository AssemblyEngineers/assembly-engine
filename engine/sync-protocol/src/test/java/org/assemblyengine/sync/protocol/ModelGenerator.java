package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;

/// Builds random valid requests and snapshots from a seed, so a failing case is reproducible. Every
/// value it makes satisfies the contract's rules, including the ones the models check across
/// members: symmetric masks, chunks in order, and runs that cover their chunk.
final class ModelGenerator {
  private static final List<String> BLOCKS =
      List.of(
          "minecraft:stone", "minecraft:chest", "mod:a/b", "mod:x.y-z", "minecraft:grass_block");
  private static final List<String> NAMES = List.of("facing", "snowy", "waterlogged", "a_1", "z");
  private static final List<String> VALUES = List.of("north", "true", "false", "0", "up");
  private static final List<String> TAGS = List.of("Items", "Lock", "CustomName", "a", "b");
  private static final List<ChunkStatus> STATUSES = List.of(ChunkStatus.values());
  private static final List<String> DIMENSIONS =
      List.of("minecraft:overworld", "minecraft:the_nether", "mod:dim/1");
  private static final String KEY_CHARACTERS =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789._:-";
  private static final String BASE64_DIGITS =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  private static final long[] EDGE_COORDINATES = {0, 1, -1, 15, 16, Long.MAX_VALUE, Long.MIN_VALUE};
  private static final int COLUMN_CELLS = 256;
  private static final long NO_BIOMES = 0;
  private static final int MAX_CHUNK = 1000;

  private final SplittableRandom random;

  ModelGenerator(long seed) {
    this.random = new SplittableRandom(seed);
  }

  /// A request with up to three units of up to four cells, masks whose transitions are symmetric,
  /// and either purpose.
  TransactionRequest request() {
    var units = new ArrayList<List<Cell>>();
    int unitCount = 1 + random.nextInt(3);
    for (int u = 0; u < unitCount; u++) {
      var cells = new ArrayList<Cell>();
      int cellCount = 1 + random.nextInt(4);
      for (int c = 0; c < cellCount; c++) {
        cells.add(new Cell(position(), content(), content()));
      }
      units.add(cells);
    }
    return new TransactionRequest(
        text(KEY_CHARACTERS, 1, 40),
        pick(DIMENSIONS),
        random.nextLong(Long.MAX_VALUE),
        masks(),
        units,
        random.nextBoolean() ? Purpose.FIDELITY : Purpose.PLAN);
  }

  /// A snapshot of up to nine chunks, each unreadable or read in full.
  Snapshot snapshot() {
    long height = 16L * (1 + random.nextInt(3));
    int countX = 1 + random.nextInt(3);
    int countZ = 1 + random.nextInt(3);
    int cx = random.nextInt(-MAX_CHUNK, MAX_CHUNK);
    int cz = random.nextInt(-MAX_CHUNK, MAX_CHUNK);
    var chunks = new ArrayList<SnapshotChunk>();
    boolean biomed = random.nextBoolean();
    for (int i = 0; i < countX * countZ; i++) {
      var at = new ChunkPos(cx + i % countX, cz + i / countX);
      if (random.nextInt(4) == 0) {
        chunks.add(new SnapshotChunk.Missing(at, STATUSES.get(random.nextInt(STATUSES.size()))));
      } else {
        long biomeCells = biomed ? 4 * height : NO_BIOMES;
        chunks.add(readChunk(at, COLUMN_CELLS * height, biomeCells));
      }
    }
    return new Snapshot(
        pick(DIMENSIONS),
        random.nextLong(Long.MAX_VALUE),
        random.nextInt(-64, 64),
        height,
        new Snapshot.Area(cx, cz, countX, countZ),
        chunks);
  }

  // A palette of distinct contents and runs that cover the cells, and the biomes over the count of
  // biome cells unless that is NO_BIOMES.
  private SnapshotChunk readChunk(ChunkPos at, long cells, long biomeCells) {
    int palette = 1 + random.nextInt(4);
    var contents = new ArrayList<Content>();
    for (int i = 0; i < palette; i++) {
      contents.add(new Content.Plain("minecraft:b" + i, properties()));
    }
    List<SnapshotChunk.Run> runs = runs(palette, cells);

    Optional<Biomes> biomes = Optional.empty();
    if (biomeCells != NO_BIOMES) {
      int biomePalette = 1 + random.nextInt(3);
      var ids = new ArrayList<String>();
      for (int i = 0; i < biomePalette; i++) {
        ids.add("minecraft:biome_" + i);
      }
      biomes = Optional.of(new Biomes(ids, runs(biomePalette, biomeCells)));
    }
    return new SnapshotChunk.Ok(at, contents, SnapshotRuns.copyOf(runs), biomes);
  }

  // Runs over a total that use the palette in order: the first runs introduce the palette entries,
  // and the rest pick any entry but the one before.
  private List<SnapshotChunk.Run> runs(int palette, long total) {
    int runCount = palette == 1 ? 1 : palette + random.nextInt(4);
    long[] counts = composition(total, runCount);
    var runs = new ArrayList<SnapshotChunk.Run>();
    int previous = -1;
    for (int k = 0; k < runCount; k++) {
      int index = k < palette ? k : random.nextInt(palette);
      while (index == previous) {
        index = random.nextInt(palette);
      }
      runs.add(new SnapshotChunk.Run(index, counts[k]));
      previous = index;
    }
    return runs;
  }

  // The parts of a total, each at least 1, in random sizes.
  private long[] composition(long total, int parts) {
    long[] counts = new long[parts];
    long remaining = total;
    for (int k = 0; k < parts - 1; k++) {
      long left = parts - 1L - k;
      counts[k] = 1 + random.nextLong(remaining - left);
      remaining -= counts[k];
    }
    counts[parts - 1] = remaining;
    return counts;
  }

  private Map<String, Mask> masks() {
    var masks = new LinkedHashMap<String, Mask>();
    int pairs = random.nextInt(3);
    for (int i = 0; i < pairs; i++) {
      String a = BLOCKS.get(2 * i);
      String b = BLOCKS.get(2 * i + 1);
      masks.put(a, mask(List.of(b)));
      masks.put(b, mask(List.of(a)));
    }
    if (random.nextBoolean()) {
      masks.put("minecraft:lonely", mask(List.of()));
    }
    return masks;
  }

  private Mask mask(List<String> transition) {
    var properties = new ArrayList<String>();
    for (String name : NAMES) {
      if (random.nextBoolean()) {
        properties.add(name);
      }
    }
    var fields = new ArrayList<List<String>>();
    int paths = random.nextInt(3);
    for (int i = 0; i < paths; i++) {
      fields.add(List.of(TAGS.get(i), TAGS.get(random.nextInt(TAGS.size()))));
    }
    return new Mask(properties, fields, transition);
  }

  private Content content() {
    String block = pick(BLOCKS);
    return random.nextBoolean()
        ? new Content.Plain(block, properties())
        : new Content.WithPayload(block, properties(), payload());
  }

  private Map<String, String> properties() {
    var properties = new LinkedHashMap<String, String>();
    for (String name : NAMES) {
      if (random.nextInt(3) == 0) {
        properties.put(name, pick(VALUES));
      }
    }
    return properties;
  }

  // Whole groups of four digits, the last with padding half of the time.
  private String payload() {
    var payload = new StringBuilder(text(BASE64_DIGITS, 4, 4).repeat(random.nextInt(1, 5)));
    return switch (random.nextInt(3)) {
      case 0 -> payload.append(text(BASE64_DIGITS, 2, 2)).append("==").toString();
      case 1 -> payload.append(text(BASE64_DIGITS, 3, 3)).append('=').toString();
      default -> payload.toString();
    };
  }

  private Position position() {
    return new Position(coordinate(), coordinate(), coordinate());
  }

  private long coordinate() {
    return random.nextBoolean()
        ? EDGE_COORDINATES[random.nextInt(EDGE_COORDINATES.length)]
        : random.nextLong();
  }

  private String text(String alphabet, int minimum, int maximum) {
    var text = new StringBuilder();
    int length = random.nextInt(minimum, maximum + 1);
    for (int i = 0; i < length; i++) {
      text.append(alphabet.charAt(random.nextInt(alphabet.length())));
    }
    return text.toString();
  }

  private String pick(List<String> choices) {
    return choices.get(random.nextInt(choices.size()));
  }
}

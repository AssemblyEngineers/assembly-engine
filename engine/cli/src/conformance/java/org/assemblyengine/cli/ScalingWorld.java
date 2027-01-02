package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.index.BuiltHistory;

/// A synthetic world of a chosen size, written as a site with one assembly. The same parameters
/// give the same bytes: nothing here reads a clock or draws a random number.
///
/// The terrain is a flat floor of stone, with a slope beside it when a hillside is asked for. The
/// design always holds one `mark`, which lowers to one block, and holds a grid of `node` elements
/// ten wide, each reading the pins of the ones west and north of it, so that moving one node leaves
/// three to solve again however large the grid is.
///
/// @param chunks the chunks the stored snapshot covers at least
/// @param elements the nodes of the grid, each with its pin
/// @param history the blocks that earlier applied plans left beside the design, owned by no element
/// @param hillside the length of each side of the slope in blocks, or zero for none
record ScalingWorld(int chunks, int elements, int history, int hillside) {
  static final String ASSEMBLY = "bay";
  static final int COLUMNS = 10;
  private static final int SPACING = 8;
  private static final int SLOPE_X = 96;
  private static final int FLOOR = 64;
  private static final int SLOPE_RISE = 8;
  private static final int LARGEST_HILLSIDE = 504;
  private static final int TILE_CHUNKS = 32;

  ScalingWorld {
    if (chunks < 1 || elements < 0 || history < 0) {
      throw new IllegalArgumentException("a world needs a chunk and no negative count");
    }
    if (hillside < 0 || hillside > LARGEST_HILLSIDE) {
      throw new IllegalArgumentException("a hillside side is 0 to " + LARGEST_HILLSIDE);
    }
    if (across(chunks) * 16L < spanX(elements, hillside)
        || deep(chunks) * 16L < spanZ(elements, hillside)) {
      throw new IllegalArgumentException("the design does not fit in " + chunks + " chunks");
    }
  }

  /// Where a site was written and the stored inputs that select it.
  record Site(Path root, String snapshot, String registry) {
    List<String> selectors() {
      return List.of("--assembly", ASSEMBLY, "--snapshot", snapshot, "--registry", registry);
    }
  }

  Site write(Path root) throws IOException {
    Path store = Files.createDirectories(root.resolve(".ae-world"));
    Files.createDirectories(root.resolve(ASSEMBLY));
    Files.writeString(
        root.resolve("world.ae"),
        "world town { language = 1 format = 2 uses = [\"" + ScalingComponent.ID + "\"] }");
    Files.writeString(
        root.resolve(ASSEMBLY + "/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0, 64, 0] max = ["
            + (spanX(elements, hillside) - 1)
            + ", "
            + (FLOOR + height() - 1)
            + ", "
            + (spanZ(elements, hillside) - 1)
            + "] } }");
    Files.writeString(root.resolve(ASSEMBLY + "/design.ae"), design());
    Files.writeString(
        store.resolve("format.json"), "{\"features\":[],\"format\":2,\"world\":\"town\"}");
    ScalingComponent.install(root, store);
    Path registries = Files.createDirectories(store.resolve("registry"));
    Files.copy(
        PendingSolveSite.FIXTURES.resolve(
            "snapshot-store/registry-vanilla-physics/.ae/registry/"
                + PendingSolveSite.REGISTRY
                + ".json"),
        registries.resolve(PendingSolveSite.REGISTRY + ".json"));
    var site = new Site(root, snapshot(store), PendingSolveSite.REGISTRY);
    BuiltHistory.write(root, history);
    return site;
  }

  String design() {
    var text = new StringBuilder("mark probe {\n  x = 6\n  z = 6\n}\n");
    for (int index = 0; index < elements; index++) {
      int column = index % COLUMNS;
      int row = index / COLUMNS;
      String place = "  x = " + (column * SPACING + 1) + "\n  z = " + (row * SPACING + 1) + "\n";
      text.append("\npin p").append(index).append(" {\n").append(place).append("}\n");
      text.append("\nnode n").append(index).append(" {\n").append(place);
      text.append("  at = p").append(index).append('\n');
      if (column > 0) text.append("  west = p").append(index - 1).append('\n');
      if (row > 0) text.append("  north = p").append(index - COLUMNS).append('\n');
      text.append("}\n");
    }
    if (hillside > 0) {
      text.append("\nface slope {\n  x = " + SLOPE_X + "\n  side = " + hillside + "\n}\n");
    }
    return text.toString();
  }

  private static int across(int chunks) {
    return (int) Math.ceil(Math.sqrt(chunks));
  }

  private static int deep(int chunks) {
    return Math.ceilDiv(chunks, across(chunks));
  }

  private static int spanX(int elements, int hillside) {
    int grid = elements > 0 ? COLUMNS * SPACING : 16;
    return wholeChunks(hillside > 0 ? SLOPE_X + hillside : grid);
  }

  private static int spanZ(int elements, int hillside) {
    int grid = Math.max(16, Math.ceilDiv(elements, COLUMNS) * SPACING);
    return wholeChunks(Math.max(grid, hillside));
  }

  private static int wholeChunks(int blocks) {
    return Math.ceilDiv(blocks, 16) * 16;
  }

  private int height() {
    return hillside > 0 ? 64 : 16;
  }

  /// Writes the snapshot as a manifest of tiles, whatever its size, so that worlds of every size
  /// are read the same way, and gives the manifest's digest.
  private String snapshot(Path store) throws IOException {
    Path tiles = Files.createDirectories(store.resolve("snapshots"));
    int countX = across(chunks);
    int countZ = deep(chunks);
    var listed = new ArrayList<String>();
    for (int cz = 0; cz < countZ; cz += TILE_CHUNKS) {
      for (int cx = 0; cx < countX; cx += TILE_CHUNKS) {
        int wide = Math.min(TILE_CHUNKS, countX - cx);
        int tall = Math.min(TILE_CHUNKS, countZ - cz);
        String box = box(cx, cz, wide, tall);
        String digest = store(tiles, tile(cx, cz, wide, tall, box));
        listed.add("{\"box\":" + box + ",\"digest\":\"" + digest + "\"}");
      }
    }
    String manifest =
        "{\"dimension\":\"minecraft:overworld\",\"height\":"
            + height()
            + ",\"min_y\":64,\"tick\":1200,\"tiles\":["
            + String.join(",", listed)
            + "]}";
    return store(
        Files.createDirectories(store.resolve("manifests")),
        manifest.getBytes(StandardCharsets.UTF_8));
  }

  private static String store(Path directory, byte[] bytes) throws IOException {
    String digest = Fingerprint.of(bytes).digits();
    Files.write(directory.resolve(digest + ".json"), bytes);
    return digest;
  }

  private static String box(int cx, int cz, int countX, int countZ) {
    return "{\"count_x\":"
        + countX
        + ",\"count_z\":"
        + countZ
        + ",\"cx\":"
        + cx
        + ",\"cz\":"
        + cz
        + "}";
  }

  private byte[] tile(int cx, int cz, int countX, int countZ, String box) {
    var text = new StringBuilder("{\"box\":").append(box).append(",\"chunks\":[");
    String flat = "0,256,1," + 256 * (height() - 1);
    for (int z = cz; z < cz + countZ; z++) {
      for (int x = cx; x < cx + countX; x++) {
        if (x != cx || z != cz) text.append(',');
        text.append("{\"chunk\":[").append(x).append(',').append(z).append("],\"palette\":[");
        text.append("{\"block\":\"minecraft:stone\",\"properties\":{}},");
        text.append("{\"block\":\"minecraft:air\",\"properties\":{}}],\"runs\":[");
        text.append(sloped(x, z) ? runs(x, z) : flat);
        text.append("],\"status\":\"ok\"}");
      }
    }
    text.append("],\"dimension\":\"minecraft:overworld\",\"height\":").append(height());
    text.append(",\"min_y\":64,\"tick\":1200}");
    return text.toString().getBytes(StandardCharsets.UTF_8);
  }

  private boolean sloped(int cx, int cz) {
    return hillside > 0
        && cx * 16 < SLOPE_X + hillside
        && cx * 16 + 16 > SLOPE_X
        && cz * 16 < hillside;
  }

  /// The runs of a chunk under the slope, as pairs of a palette index and a count, in cell order.
  private String runs(int cx, int cz) {
    var pairs = new ArrayList<Integer>();
    int held = 0;
    int count = 0;
    for (int cell = 0; cell < 256 * height(); cell++) {
      int block = cell / 256 <= surface(cx * 16 + cell % 16, cz * 16 + cell / 16 % 16) ? 0 : 1;
      if (block != held) {
        pairs.add(held);
        pairs.add(count);
        held = block;
        count = 0;
      }
      count++;
    }
    pairs.add(held);
    pairs.add(count);
    return pairs.stream().map(String::valueOf).collect(Collectors.joining(","));
  }

  /// The highest layer of stone in a column, counted from the floor.
  private int surface(int x, int z) {
    boolean onSlope = x >= SLOPE_X && x < SLOPE_X + hillside && z < hillside;
    return onSlope ? z / SLOPE_RISE : 0;
  }
}

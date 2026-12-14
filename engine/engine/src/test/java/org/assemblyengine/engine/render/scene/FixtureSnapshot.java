package org.assemblyengine.engine.render.scene;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.sync.protocol.Content;

/// The world layer of a stored snapshot of the scene tiles fixtures, read from its JSON as the
/// snapshot store's format lays it out: each cell of an `ok` chunk within the height has the
/// content its run gives, marked 0, and every other cell has none. It reads the cells without the
/// store's checks of a palette's order, since what it serves is the geometry of the cells and not
/// the request's reading of the store.
final class FixtureSnapshot implements SceneLayer {
  private static final int CHUNK = 16;
  private static final int COLUMNS = 64;
  private static final int WORLD = 0;

  private final byte[] bytes;
  private final long minY;
  private final long height;
  private final long firstX;
  private final long firstZ;
  private final long countX;
  // The cells of each `ok` chunk by its place in the box, row by row from the north.
  private final Map<Long, Chunk> chunks = new TreeMap<>();

  /// An `ok` chunk: its palette, and the first cell of each of its runs with the run's index.
  private static final class Chunk {
    private final List<Content> palette;
    private final long[] starts;
    private final int[] indexes;

    Chunk(List<Content> palette, long[] starts, int[] indexes) {
      this.palette = palette;
      this.starts = starts;
      this.indexes = indexes;
    }

    /// The content of a cell by its place in the chunk's order of cells.
    Content at(long cell) {
      int found = Arrays.binarySearch(starts, cell);
      // A cell inside a run is not its first cell, so the search gives the place after its run.
      return palette.get(indexes[found >= 0 ? found : -found - 2]);
    }
  }

  /// The snapshot of a stored file's bytes.
  FixtureSnapshot(byte[] bytes) {
    this.bytes = bytes.clone();
    var root = (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(bytes)).value();
    var box = (JsonObject) root.members().get("box");
    this.minY = number(root, "min_y");
    this.height = number(root, "height");
    this.firstX = number(box, "cx");
    this.firstZ = number(box, "cz");
    this.countX = number(box, "count_x");

    for (JsonValue item : ((JsonArray) root.members().get("chunks")).elements()) {
      var chunk = (JsonObject) item;
      var place = (JsonArray) chunk.members().get("chunk");
      long cx = ((JsonInteger) place.elements().get(0)).value();
      long cz = ((JsonInteger) place.elements().get(1)).value();
      if (chunk.members().get("status") instanceof JsonString(String status)
          && status.equals("ok")) {
        chunks.put((cz - firstZ) * countX + (cx - firstX), chunk(chunk));
      }
    }
  }

  /// The bytes of the stored file.
  byte[] bytes() {
    return bytes.clone();
  }

  @Override
  public Optional<SceneItem> at(int x, int y, int z) {
    return content(x, y, z).map(content -> new SceneItem.Block(content, WORLD));
  }

  @Override
  public void cells(int tx, int tz, Visitor visitor) {
    for (int y = (int) minY; y < minY + height; y++) {
      for (int z = COLUMNS * tz; z < COLUMNS * tz + COLUMNS; z++) {
        for (int x = COLUMNS * tx; x < COLUMNS * tx + COLUMNS; x++) {
          Optional<Content> content = content(x, y, z);
          if (content.isPresent()) {
            visitor.visit(x, y, z, new SceneItem.Block(content.get(), WORLD));
          }
        }
      }
    }
  }

  /// The count of cells of a tile's columns within the snapshot's height that have no content.
  long unknown(long tx, long tz) {
    long count = 0;
    for (long y = minY; y < minY + height; y++) {
      for (long z = COLUMNS * tz; z < COLUMNS * tz + COLUMNS; z++) {
        for (long x = COLUMNS * tx; x < COLUMNS * tx + COLUMNS; x++) {
          count += content(x, y, z).isEmpty() ? 1 : 0;
        }
      }
    }
    return count;
  }

  private Optional<Content> content(long x, long y, long z) {
    long column = Math.floorDiv(x, CHUNK) - firstX;
    long row = Math.floorDiv(z, CHUNK) - firstZ;
    if (y < minY || y >= minY + height || column < 0 || column >= countX || row < 0) {
      return Optional.empty();
    }

    Chunk chunk = chunks.get(row * countX + column);
    if (chunk == null) {
      return Optional.empty();
    }
    long cell = ((y - minY) * CHUNK + Math.floorMod(z, CHUNK)) * CHUNK + Math.floorMod(x, CHUNK);
    return Optional.of(chunk.at(cell));
  }

  private static Chunk chunk(JsonObject chunk) {
    var palette = new ArrayList<Content>();
    for (JsonValue entry : ((JsonArray) chunk.members().get("palette")).elements()) {
      var content = (JsonObject) entry;
      var properties = new TreeMap<String, String>();
      ((JsonObject) content.members().get("properties"))
          .members()
          .forEach((name, value) -> properties.put(name, ((JsonString) value).value()));
      palette.add(
          new Content.Plain(((JsonString) content.members().get("block")).value(), properties));
    }

    List<JsonValue> runs = ((JsonArray) chunk.members().get("runs")).elements();
    var starts = new long[runs.size() / 2];
    var indexes = new int[runs.size() / 2];
    long next = 0;
    for (int i = 0; i < starts.length; i++) {
      starts[i] = next;
      indexes[i] = (int) ((JsonInteger) runs.get(2 * i)).value();
      next += ((JsonInteger) runs.get(2 * i + 1)).value();
    }
    return new Chunk(palette, starts, indexes);
  }

  private static long number(JsonObject object, String name) {
    return ((JsonInteger) object.members().get(name)).value();
  }
}

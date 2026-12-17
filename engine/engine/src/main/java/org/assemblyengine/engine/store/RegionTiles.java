package org.assemblyengine.engine.store;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.sync.protocol.Snapshot;

/// Cuts the regions of a fetch into tiles on a grid of 32 by 32 chunks that is anchored at the
/// world's origin and not at any region, so that where a tile ends depends on the regions and on
/// nothing the mod does. A tile is the box of the chunks one region shares with one cell of the
/// grid.
public final class RegionTiles {
  private static final int CELL = 32;
  private static final int MAX_TILES = 4_096;

  private RegionTiles() {}

  /// Whether the regions of one fetch are fit for it: no chunk is in two of them, and they cut into
  /// at most 4,096 tiles in all. The tiles are counted from the regions and never cut, so a region
  /// of the whole world is refused at once.
  public static boolean acceptable(List<Region> regions) {
    return disjoint(regions) && count(regions) <= MAX_TILES;
  }

  /// Whether no two regions share a chunk. Regions that share an edge and no chunk are disjoint.
  static boolean disjoint(List<Region> regions) {
    for (int i = 0; i < regions.size(); i++) {
      for (int j = i + 1; j < regions.size(); j++) {
        if (overlap(regions.get(i), regions.get(j))) {
          return false;
        }
      }
    }
    return true;
  }

  private static boolean overlap(Region a, Region b) {
    return a.cx() <= b.lastX() && b.cx() <= a.lastX() && a.cz() <= b.lastZ() && b.cz() <= a.lastZ();
  }

  /// The count of tiles the regions cut into: for each region, the cells of the grid its two sides
  /// cross multiplied together.
  static long count(List<Region> regions) {
    long tiles = 0;
    for (Region region : regions) {
      tiles += cells(region.cx(), region.lastX()) * cells(region.cz(), region.lastZ());
    }
    return tiles;
  }

  private static long cells(long first, long last) {
    return Math.floorDiv(last, CELL) - Math.floorDiv(first, CELL) + 1;
  }

  /// The tiles of the regions in key order, ascending by cz and then by cx, each once. The regions
  /// must be disjoint, which is what keeps two tiles from having one key.
  static List<Snapshot.Area> cut(List<Region> regions) {
    var tiles = new ArrayList<Snapshot.Area>();
    for (Region region : regions) {
      for (long gz = Math.floorDiv(region.cz(), CELL);
          gz <= Math.floorDiv(region.lastZ(), CELL);
          gz++) {
        for (long gx = Math.floorDiv(region.cx(), CELL);
            gx <= Math.floorDiv(region.lastX(), CELL);
            gx++) {
          tiles.add(shared(region, gx, gz));
        }
      }
    }

    tiles.sort(Comparator.comparingInt(Snapshot.Area::cz).thenComparingInt(Snapshot.Area::cx));
    return List.copyOf(tiles);
  }

  /// The box of the chunks a region shares with the cell `(gx, gz)` of the grid.
  private static Snapshot.Area shared(Region region, long gx, long gz) {
    long firstX = Math.max(region.cx(), gx * CELL);
    long lastX = Math.min(region.lastX(), gx * CELL + CELL - 1);
    long firstZ = Math.max(region.cz(), gz * CELL);
    long lastZ = Math.min(region.lastZ(), gz * CELL + CELL - 1);

    return new Snapshot.Area(
        (int) firstX, (int) firstZ, (int) (lastX - firstX + 1), (int) (lastZ - firstZ + 1));
  }

  /// The body of the stream request for the boxes, as canonical JSON. It is built from the values
  /// as they are and not through the protocol's model of a request, so a dimension the server will
  /// refuse is refused by the server, as it is for the single-box request.
  static byte[] request(String dimension, List<Snapshot.Area> boxes) {
    var listed = new ArrayList<JsonValue>();
    for (Snapshot.Area box : boxes) {
      listed.add(box(box));
    }

    return CanonicalJson.write(
        new JsonObject(
            Map.of("boxes", new JsonArray(listed), "dimension", new JsonString(dimension))));
  }

  /// A box as the request and the journal write it.
  static JsonValue box(Snapshot.Area box) {
    return new JsonObject(
        Map.of(
            "count_x", new JsonInteger(box.countX()),
            "count_z", new JsonInteger(box.countZ()),
            "cx", new JsonInteger(box.cx()),
            "cz", new JsonInteger(box.cz())));
  }
}

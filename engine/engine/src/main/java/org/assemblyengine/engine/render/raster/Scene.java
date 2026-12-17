package org.assemblyengine.engine.render.raster;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.jspecify.annotations.Nullable;

/// The cells an image draws and what each is: the frame widened by 8 cells to every side and
/// deepened by 8 cells below, never below the stored snapshot's `min_y`, and nothing above the
/// frame's top. An image draws these cells and no others. Every cell is nothing, unknown, or drawn
/// as one of a few [Drawing]s, and may be a cell of the plan. The scene also holds the counts the
/// entry of `renders.json` records.
public final class Scene {
  /// A cell drawn as nothing: air, or a cell of the plan that the image sets to air.
  static final int NOTHING = 0;

  /// A cell to which the image gives no content, which is drawn as nothing and counted.
  static final int UNKNOWN = 1;

  /// The value of the first drawing; the drawing of a value is the one at the index that many
  /// values later.
  static final int FIRST_DRAWING = 2;

  /// Set in the value of a cell of the plan, of any kind.
  static final int PLAN = 1 << 30;

  /// Set beside [#PLAN] in the value of a `confirm` cell of the plan, whose tint differs from a
  /// `write` or `clear` cell's.
  static final int CONFIRM = 1 << 29;

  /// Set beside [#PLAN] in the value of a `conflict` cell of the plan, whose tint differs from
  /// every other kind's.
  static final int CONFLICT = 1 << 28;

  /// Clears [#PLAN], [#CONFIRM] and [#CONFLICT] from the value of a cell.
  static final int WHAT = CONFLICT - 1;

  private static final int CHUNK_AREA = Coordinates.CHUNK_SIZE * Coordinates.CHUNK_SIZE;
  private static final long REACH = 8;
  private static final int MAX_CELLS = Integer.MAX_VALUE - 8;
  private static final List<String> AIR =
      List.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air");

  /// The counts of the cells of a scene.
  ///
  /// @param unknown the cells of the frame's columns to which the image gives no content
  /// @param unknownMargin the other cells to which it gives none
  /// @param fallbacks the cells drawn as fallbacks
  /// @param planFallbacks the cells at the plan's cells that are drawn as fallbacks
  public record Counts(long unknown, long unknownMargin, long fallbacks, long planFallbacks) {}

  private final Position origin;
  private final int sizeX;
  private final int sizeY;
  private final int sizeZ;
  private final int[] cells;
  private final List<Drawing> drawings;
  private final Counts counts;

  /// A scene of the cells of a box of the given size from its least corner.
  private Scene(Position origin, int[] size, int[] cells, List<Drawing> drawings, Counts counts) {
    this.origin = origin;
    this.sizeX = size[0];
    this.sizeY = size[1];
    this.sizeZ = size[2];
    this.cells = cells;
    this.drawings = List.copyOf(drawings);
    this.counts = counts;
  }

  /// The least corner of the scene, in the plan's coordinates.
  Position origin() {
    return origin;
  }

  /// The count of cells along x.
  int sizeX() {
    return sizeX;
  }

  /// The count of cells along y.
  int sizeY() {
    return sizeY;
  }

  /// The count of cells along z.
  int sizeZ() {
    return sizeZ;
  }

  /// The value of every cell, x fastest, then z, then y, from the origin. The caller must not
  /// change it.
  int[] cells() {
    return cells;
  }

  /// The drawing of a cell's value, which is [#FIRST_DRAWING] or more.
  Drawing drawing(int value) {
    return drawings.get((value & WHAT) - FIRST_DRAWING);
  }

  /// The counts of this scene's cells.
  public Counts counts() {
    return counts;
  }

  /// The scene of an image of a plan with cells. Each cell has the stored snapshot's content, or,
  /// when the image shows the plan, as `after` and `change` do, the plan's `to` where the plan
  /// writes a cell. A `confirm` or `conflict` cell has no `to`, so it keeps the stored snapshot's
  /// content either way. A plan cell of any kind is marked either way, for the count.
  ///
  /// @param image the image kind, which determines whether plan content is shown
  public static Scene build(
      Frame frame,
      SnapshotTiles snapshot,
      List<List<Cell>> units,
      List<PlanReading.Confirm> confirms,
      List<Position> conflicts,
      ImageKind image,
      Function<Content, Drawing> drawingOf) {
    return build(frame, snapshot, units, confirms, conflicts, image, Looks.plain(drawingOf));
  }

  /// The scene of an image of a plan with cells, each cell drawn in the colors of its biome where
  /// the snapshot has one. A cell of the plan has the biome the snapshot gives the cell at its
  /// position, in any image.
  ///
  /// @param looks how a cell with content is drawn, and which biomes decide it
  public static Scene build(
      Frame frame,
      SnapshotTiles snapshot,
      List<List<Cell>> units,
      List<PlanReading.Confirm> confirms,
      List<Position> conflicts,
      ImageKind image,
      Looks looks) {
    Position origin =
        new Position(
            frame.min().x() - REACH,
            Math.max(frame.min().y() - REACH, snapshot.minY()),
            frame.min().z() - REACH);

    int[] size = {
      extent(origin.x(), frame.max().x() + REACH),
      extent(origin.y(), frame.max().y()),
      extent(origin.z(), frame.max().z() + REACH)
    };

    long total = (long) size[0] * size[1] * size[2];
    if (total > MAX_CELLS) {
      throw new EngineFault("scene-fits-an-array", total + " cells are more than one array holds");
    }

    var builder = new Builder(origin, size, new int[(int) total], looks, snapshot);
    builder.fillFromSnapshot(snapshot);
    builder.markPlan(units, image);
    builder.markConfirms(confirms);
    builder.markConflicts(conflicts);

    return builder.finish(frame);
  }

  /// The count of cells from the least to the greatest coordinate inclusive, none when the greatest
  /// is below the least.
  private static int extent(long least, long greatest) {
    return (int) Math.max(0, greatest - least + 1);
  }

  /// Fills the cells of a scene and counts them.
  private static final class Builder {
    // The value of a content in a chunk whose biomes decide its drawing, worked out cell by cell.
    private static final int PENDING = -1;

    private final Position origin;
    private final int[] size;
    private final int[] cells;
    // The value of each content seen with the biomes that decide its drawing, in the order they
    // were first met, so that the values do not depend on any hash order.
    private final Map<Seen, Integer> values = new LinkedHashMap<>();
    private final List<Drawing> drawings = new ArrayList<>();
    private final Looks looks;
    private final SnapshotTiles snapshot;
    // The snapshot's cells and biomes by position, worked out when a cell of the plan first needs
    // a biome.
    private @Nullable SnapshotView view;

    /// A content as a scene draws it: with the biomes that decide its drawing, none for a content
    /// that is drawn the same in every biome.
    private record Seen(Content content, CellBiomes biomes) {}

    /// A builder of the cells of a box, all unknown until set.
    Builder(Position origin, int[] size, int[] cells, Looks looks, SnapshotTiles snapshot) {
      this.origin = origin;
      this.size = size;
      this.cells = cells;
      this.looks = looks;
      this.snapshot = snapshot;

      Arrays.fill(cells, UNKNOWN);
    }

    /// Gives each cell the content of the snapshot, which has content only inside the box of one of
    /// its tiles and its height, and in a chunk that is `ok`, so every other cell stays unknown.
    void fillFromSnapshot(SnapshotTiles snapshot) {
      long top = snapshot.minY() + snapshot.height() - 1;
      long lowest = Math.max(origin.y(), snapshot.minY());
      long highest = Math.min(origin.y() + size[1] - 1, top);

      for (StoredSnapshot tile : snapshot.tiles()) {
        fillFromTile(tile, snapshot.minY(), lowest, highest);
      }
    }

    /// Gives the cells of one tile's box from `lowest` to `highest` the content of the tile.
    private void fillFromTile(StoredSnapshot tile, long minY, long lowest, long highest) {
      Snapshot.Area box = tile.box();
      long firstX = Math.max(Math.floorDiv(origin.x(), Coordinates.CHUNK_SIZE), box.cx());
      long lastX =
          Math.min(
              Math.floorDiv(origin.x() + size[0] - 1, Coordinates.CHUNK_SIZE),
              box.cx() + box.countX() - 1L);
      long firstZ = Math.max(Math.floorDiv(origin.z(), Coordinates.CHUNK_SIZE), box.cz());
      long lastZ =
          Math.min(
              Math.floorDiv(origin.z() + size[2] - 1, Coordinates.CHUNK_SIZE),
              box.cz() + box.countZ() - 1L);

      for (long cz = firstZ; cz <= lastZ; cz++) {
        for (long cx = firstX; cx <= lastX; cx++) {
          int at = Math.toIntExact((cz - box.cz()) * box.countX() + (cx - box.cx()));
          if (lowest <= highest && tile.chunks().get(at) instanceof SnapshotChunk.Ok ok) {
            fillChunk(ok, cx, cz, minY, lowest, highest);
          }
        }
      }
    }

    /// Walks the runs of a chunk, which cover its cells layer by layer from `min_y` up, and in each
    /// layer z and then x ascending, writing the cells of the scene.
    private void fillChunk(
        SnapshotChunk.Ok chunk, long cx, long cz, long minY, long lowest, long highest) {
      var colored = new ChunkBiomes(chunk, looks);
      int[] valueOf = new int[chunk.palette().size()];
      for (int i = 0; i < valueOf.length; i++) {
        // The value of a content that no biome decides, and of one in a chunk with no biomes.
        valueOf[i] =
            colored.decides(i) ? PENDING : valueOf(chunk.palette().get(i), CellBiomes.NONE);
      }

      long firstCell = (lowest - minY) * CHUNK_AREA;
      long endCell = (highest - minY + 1) * CHUNK_AREA;
      long start = 0;

      for (SnapshotChunk.Run run : chunk.runs()) {
        long end = start + run.count();
        int index = run.paletteIndex();

        for (long n = Math.max(start, firstCell); n < Math.min(end, endCell); n++) {
          long x = cx * Coordinates.CHUNK_SIZE + (n & (Coordinates.CHUNK_SIZE - 1));
          long z = cz * Coordinates.CHUNK_SIZE + (n >> 4 & (Coordinates.CHUNK_SIZE - 1));
          long y = minY + n / CHUNK_AREA;
          int value =
              valueOf[index] != PENDING
                  ? valueOf[index]
                  : colored.value(index, n, chunk.palette().get(index), this::valueOf);
          put(x, y, z, value);
        }

        start = end;
      }
    }

    /// The value of a content in the colors of the biomes of the cell it is in.
    int valueOf(Content content, CellBiomes biomes) {
      if (AIR.contains(content.block())) {
        return NOTHING;
      }

      var seen = new Seen(content, biomes);
      Integer known = values.get(seen);
      if (known != null) {
        return known;
      }

      int value = FIRST_DRAWING + drawings.size();
      drawings.add(looks.of(content, biomes));
      values.put(seen, value);

      return value;
    }

    /// Writes a cell if it is in the scene.
    private void put(long x, long y, long z, int value) {
      long dx = x - origin.x();
      long dy = y - origin.y();
      long dz = z - origin.z();

      if (dx >= 0 && dx < size[0] && dy >= 0 && dy < size[1] && dz >= 0 && dz < size[2]) {
        cells[index(dx, dy, dz)] = value;
      }
    }

    private int index(long dx, long dy, long dz) {
      return (int) ((dy * size[2] + dz) * size[0] + dx);
    }

    /// Marks the plan's write cells, and sets their content when the image shows the plan.
    void markPlan(List<List<Cell>> units, ImageKind image) {
      for (List<Cell> unit : units) {
        for (Cell cell : unit) {
          int at = indexOf(cell.at());
          if (at >= 0) {
            int what =
                image != ImageKind.BEFORE ? valueAt(cell.write(), cell.at()) : cells[at] & WHAT;
            cells[at] = what | PLAN;
          }
        }
      }
    }

    /// Marks the plan's confirm cells, keeping the stored snapshot's content in every image.
    void markConfirms(List<PlanReading.Confirm> confirms) {
      for (PlanReading.Confirm confirm : confirms) {
        int at = indexOf(confirm.at());
        if (at >= 0) {
          cells[at] = (cells[at] & WHAT) | PLAN | CONFIRM;
        }
      }
    }

    /// Marks the plan's conflict cells, keeping the stored snapshot's content in every image.
    void markConflicts(List<Position> conflicts) {
      for (Position conflict : conflicts) {
        int at = indexOf(conflict);
        if (at >= 0) {
          cells[at] = (cells[at] & WHAT) | PLAN | CONFLICT;
        }
      }
    }

    /// The index of a cell in the scene, or -1 for a cell outside it, which is not drawn.
    private int indexOf(Position at) {
      long dx = at.x() - origin.x();
      long dy = at.y() - origin.y();
      long dz = at.z() - origin.z();

      if (dx < 0 || dx >= size[0] || dy < 0 || dy >= size[1] || dz < 0 || dz >= size[2]) {
        return -1;
      }

      return index(dx, dy, dz);
    }

    /// The value of a content a plan sets at a position, drawn in the colors of the biomes the
    /// snapshot gives that position and the cell below it.
    private int valueAt(Content content, Position at) {
      Looks.Need need = looks.need(content);
      if (need == Looks.Need.NONE) {
        return valueOf(content, CellBiomes.NONE);
      }

      Optional<String> own = biomeAt(at.x(), at.y(), at.z());
      Optional<String> below =
          need == Looks.Need.OWN_AND_BELOW ? biomeAt(at.x(), at.y() - 1, at.z()) : Optional.empty();
      return valueOf(content, new CellBiomes(own, below));
    }

    /// The biome the snapshot gives a cell, or none.
    private Optional<String> biomeAt(long x, long y, long z) {
      SnapshotView known = view;
      if (known == null) {
        known = new SnapshotView(snapshot);
        view = known;
      }
      return known.biomeAt(new org.assemblyengine.extension.api.space.Position(x, y, z));
    }

    /// Counts every cell of the scene once, the hidden ones among them, and makes the scene.
    Scene finish(Frame frame) {
      long unknown = 0;
      long unknownMargin = 0;
      long fallbacks = 0;
      long planFallbacks = 0;
      int at = 0;

      for (int y = 0; y < size[1]; y++) {
        for (int z = 0; z < size[2]; z++) {
          boolean zInside = within(origin.z() + z, frame.min().z(), frame.max().z());

          for (int x = 0; x < size[0]; x++, at++) {
            int value = cells[at];
            int what = value & WHAT;

            if (what == UNKNOWN) {
              if (zInside && within(origin.x() + x, frame.min().x(), frame.max().x())) {
                unknown++;
              } else {
                unknownMargin++;
              }
            } else if (what >= FIRST_DRAWING && drawings.get(what - FIRST_DRAWING).fallback()) {
              fallbacks++;
              planFallbacks += (value & PLAN) != 0 ? 1 : 0;
            }
          }
        }
      }

      var counts = new Counts(unknown, unknownMargin, fallbacks, planFallbacks);
      return new Scene(origin, size, cells, drawings, counts);
    }

    private static boolean within(long at, long least, long greatest) {
      return at >= least && at <= greatest;
    }
  }
}

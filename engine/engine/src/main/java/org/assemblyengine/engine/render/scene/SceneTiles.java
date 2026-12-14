package org.assemblyengine.engine.render.scene;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntUnaryOperator;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.render.asset.SceneDetail;
import org.assemblyengine.engine.render.asset.SceneDrawing;
import org.assemblyengine.engine.render.asset.SceneDrawings;
import org.assemblyengine.engine.render.asset.SceneQuad;
import org.assemblyengine.engine.render.raster.Face;

/// Builds the quads of a scene tile from the cells of a layer and the drawings of an asset archive:
/// the quads of each cell in the tile's columns, cells in ascending y, then z, then x, less each
/// face whose `cullface` side a neighbor hides, at a level of detail. A neighbor is the cell one
/// step toward the side in the same layer, in the tile's columns or not, and hides the face when
/// one of the quads its drawing keeps at the detail covers the side that faces back and is opaque.
/// A cell that holds water or lava has the quads of its liquid after its own ([LiquidQuads]), which
/// hide nothing.
///
/// A tile is refused when a cell it reads is drawn from models with a number out of range, before
/// any quad is counted, and otherwise when it would hold more than [#MOST_QUADS] quads. The cells
/// it reads are those of its columns and the neighbors outside them of the ones that hold an item.
public final class SceneTiles {
  /// The most quads one tile may hold.
  public static final int MOST_QUADS = 1_048_576;

  // The columns along each edge of a tile, and the units along each edge of a cell.
  private static final int COLUMNS = 64;
  private static final int UNITS = 64;
  private static final int AXES = 3;
  private static final int NO_TEXTURE = -1;

  private final SceneDrawings drawings;

  /// Tiles drawn by these drawings, which hold the asset archive.
  public SceneTiles(SceneDrawings drawings) {
    this.drawings = drawings;
  }

  /// The quads of the tile `(tx, tz)` of a layer at a level of detail, or the reason it is refused.
  public TileQuads build(SceneLayer layer, int tx, int tz, SceneDetail detail) {
    if (readsOutOfRange(layer, tx, tz)) {
      return new TileQuads.Refused(TileQuads.Refusal.MODEL_NUMBER);
    }

    var collector = new Collector(layer, detail);
    layer.cells(tx, tz, collector);
    return collector.count > MOST_QUADS
        ? new TileQuads.Refused(TileQuads.Refusal.TOO_MANY_QUADS)
        : collector.built();
  }

  /// Whether a cell the tile reads is drawn from models with a number out of range: a cell of its
  /// columns, or a neighbor outside them of one that holds an item.
  private boolean readsOutOfRange(SceneLayer layer, int tx, int tz) {
    int west = COLUMNS * tx;
    int north = COLUMNS * tz;
    int east = west + COLUMNS - 1;
    int south = north + COLUMNS - 1;
    boolean[] found = {false};

    layer.cells(
        tx,
        tz,
        (x, y, z, item) ->
            found[0] |=
                outOfRange(item)
                    || (x == west && outOfRange(layer, x - 1, y, z))
                    || (x == east && outOfRange(layer, x + 1, y, z))
                    || (z == north && outOfRange(layer, x, y, z - 1))
                    || (z == south && outOfRange(layer, x, y, z + 1)));
    return found[0];
  }

  /// Whether the layer holds a cell drawn from models with a number out of range here.
  private boolean outOfRange(SceneLayer layer, int x, int y, int z) {
    return layer.at(x, y, z).filter(this::outOfRange).isPresent();
  }

  private boolean outOfRange(SceneItem item) {
    return drawing(item) instanceof SceneDrawing.OutOfRange;
  }

  /// The drawing of what a layer holds at a cell.
  private SceneDrawing drawing(SceneItem item) {
    return switch (item) {
      case SceneItem.Block block -> drawings.of(block.content(), block.biomes());
      case SceneItem.Flat flat -> drawings.flat(flat.tint());
    };
  }

  /// The quads of a tile's cells as they are visited, kept in the arrays of the tile file. It stops
  /// keeping quads once there are more than the bound, and only counts.
  private final class Collector implements SceneLayer.Visitor {
    private final SceneLayer layer;
    private final SceneDetail detail;
    private final Ints marks = new Ints();
    private final Ints shades = new Ints();
    private final Ints textures = new Ints();
    private final Ints tints = new Ints();
    private final Ints translucents = new Ints();
    private final Ints vertices = new Ints();
    private final LiquidQuads liquids;
    // Each texture by the place it first appeared, which the tile's code point order replaces.
    private final Map<String, Integer> seen = new LinkedHashMap<>();
    private int count;

    Collector(SceneLayer layer, SceneDetail detail) {
      this.layer = layer;
      this.detail = detail;
      this.liquids = new LiquidQuads(layer, drawings, detail, SceneTiles.this::drawing);
    }

    @Override
    public void visit(int x, int y, int z, SceneItem item) {
      if (!(drawing(item) instanceof SceneDrawing.Quads quads)) {
        return;
      }

      int[] cell = {x, y, z};
      for (SceneQuad quad : quads.quads(detail)) {
        if (count > MOST_QUADS || hidden(quad, x, y, z)) {
          continue;
        }

        // The quad past the bound is counted and not kept, which is enough to refuse the tile.
        count++;
        if (count <= MOST_QUADS) {
          var look = new Look(item.mark(), quad.shade(), quad.texture(), quad.tint(), false);
          keep(cell, look, quad::number);
        }
      }

      if (item instanceof SceneItem.Block block && count <= MOST_QUADS) {
        liquids.of(x, y, z, block, quad -> addLiquid(cell, block.mark(), quad));
      }
    }

    /// Counts a quad of a cell's liquid and keeps it unless the tile is already past the bound.
    private void addLiquid(int[] cell, int mark, LiquidQuads.Quad quad) {
      if (count > MOST_QUADS) {
        return;
      }

      count++;
      if (count <= MOST_QUADS) {
        var look = new Look(mark, true, quad.texture(), quad.tint(), quad.translucent());
        keep(cell, look, quad::number);
      }
    }

    /// What a kept quad looks like: its mark, whether its side's light shades it, its texture, its
    /// tint, and whether a client draws it blended.
    private record Look(
        int mark, boolean shade, Optional<String> texture, int tint, boolean translucent) {}

    /// Whether the neighbor on the side of a quad's `cullface` hides it.
    private boolean hidden(SceneQuad quad, int x, int y, int z) {
      if (quad.cull().isEmpty()) {
        return false;
      }

      Face side = quad.cull().get();
      int[] step = step(side);
      Optional<SceneItem> neighbor = layer.at(x + step[0], y + step[1], z + step[2]);
      return neighbor
          .map(SceneTiles.this::drawing)
          .filter(drawn ->
              drawn instanceof SceneDrawing.Quads quads && quads.occludes(detail, opposite(side)))
          .isPresent();
    }

    /// Adds a quad of the cell at `(x, y, z)`, its corners moved from the cell's corner to the
    /// world's.
    private void keep(int[] cell, Look look, IntUnaryOperator number) {
      marks.add(look.mark());
      shades.add(look.shade() ? 1 : 0);
      textures.add(look.texture().map(this::textureId).orElse(NO_TEXTURE));
      tints.add(look.tint());
      translucents.add(look.translucent() ? 1 : 0);

      for (int k = 0; k < SceneQuad.NUMBERS / 5; k++) {
        for (int axis = 0; axis < AXES; axis++) {
          vertices.add(UNITS * cell[axis] + number.applyAsInt(5 * k + axis));
        }
        vertices.add(number.applyAsInt(5 * k + 3));
        vertices.add(number.applyAsInt(5 * k + 4));
      }
    }

    private int textureId(String texture) {
      return seen.computeIfAbsent(texture, _ -> seen.size());
    }

    /// The tile, with its textures in code point order and each quad's index changed to match.
    TileQuads.Built built() {
      var names = new ArrayList<>(seen.keySet());
      names.sort(CodePointOrder.INSTANCE);
      int[] index = new int[names.size()];
      for (Map.Entry<String, Integer> texture : seen.entrySet()) {
        index[texture.getValue()] =
            Collections.binarySearch(names, texture.getKey(), CodePointOrder.INSTANCE);
      }

      int[] byQuad = textures.toArray();
      for (int i = 0; i < byQuad.length; i++) {
        byQuad[i] = byQuad[i] == NO_TEXTURE ? NO_TEXTURE : index[byQuad[i]];
      }
      return new TileQuads.Built(
          names,
          marks.toArray(),
          shades.toArray(),
          byQuad,
          tints.toArray(),
          translucents.toArray(),
          vertices.toArray());
    }
  }

  /// The step to the neighbor on a side.
  static int[] step(Face side) {
    return switch (side) {
      case DOWN -> new int[] {0, -1, 0};
      case UP -> new int[] {0, 1, 0};
      case NORTH -> new int[] {0, 0, -1};
      case SOUTH -> new int[] {0, 0, 1};
      case WEST -> new int[] {-1, 0, 0};
      case EAST -> new int[] {1, 0, 0};
    };
  }

  /// The side that faces back across a side.
  static Face opposite(Face side) {
    return switch (side) {
      case DOWN -> Face.UP;
      case UP -> Face.DOWN;
      case NORTH -> Face.SOUTH;
      case SOUTH -> Face.NORTH;
      case WEST -> Face.EAST;
      case EAST -> Face.WEST;
    };
  }

  /// A growable array of `int`.
  private static final class Ints {
    private int[] values = new int[16];
    private int size;

    /// Adds a value at the end, doubling the room when it is full.
    void add(int value) {
      if (size == values.length) {
        values = Arrays.copyOf(values, 2 * size);
      }
      values[size++] = value;
    }

    /// The values added, in order.
    int[] toArray() {
      return Arrays.copyOf(values, size);
    }
  }
}

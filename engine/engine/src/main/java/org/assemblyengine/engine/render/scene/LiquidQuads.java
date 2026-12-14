package org.assemblyengine.engine.render.scene;

import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.engine.render.asset.Liquid;
import org.assemblyengine.engine.render.asset.SceneDetail;
import org.assemblyengine.engine.render.asset.SceneDrawing;
import org.assemblyengine.engine.render.asset.SceneDrawings;
import org.assemblyengine.engine.render.raster.Face;
import org.assemblyengine.sync.protocol.Content;

/// The quads of the liquid a cell holds. A liquid is a box that fills its cell from the bottom to a
/// flat top, with one quad on each side where a neighbor or the cell's own quads make it needless.
/// The top is at a height that reads only the cell and the cell above it, and a side shows the part
/// above a lower neighbor of the same liquid, so a flowing liquid is a staircase with no hole.
final class LiquidQuads {
  // The height of a liquid by level 0 to 7, in units. A level of 8 or more is a falling liquid of a
  // source's amount.
  private static final int[] HEIGHTS = {57, 50, 43, 36, 28, 21, 14, 7};
  private static final int SOURCE_HEIGHT = HEIGHTS[0];
  private static final int FULL = 64;
  private static final int FIRST_FALLING_LEVEL = 8;
  private static final int LAVA_FLAT = 0xCF5C14;
  private static final int NO_TINT = -1;
  private static final int NONE = -1;
  // The corners of a quad, and the numbers of one corner: x, y, z, u and v.
  private static final int CORNERS = 4;
  private static final int NUMBERS = 5;
  // The width of the texture a side shows, half of the flowing texture's, and the height of a
  // whole cell's worth of it, in the units of a texture coordinate.
  private static final int HALF_WIDTH = 512;
  private static final int WHOLE = 1024;
  private static final int V_PER_UNIT = 8;

  private final SceneLayer layer;
  private final SceneDrawings drawings;
  private final SceneDetail detail;
  private final Function<SceneItem, SceneDrawing> drawingOf;

  /// One quad of a cell's liquid, with its twenty numbers relative to the cell.
  static final class Quad {
    // Empty for a quad that has no texture.
    private final String texture;
    private final int tint;
    private final Liquid liquid;
    private final int[] numbers;

    /// A quad of a liquid, which is translucent when the liquid is water.
    Quad(String texture, int tint, Liquid liquid, int[] numbers) {
      this.texture = texture;
      this.tint = tint;
      this.liquid = liquid;
      this.numbers = numbers;
    }

    /// The texture as `ns:path`, or none for a quad of one flat color.
    Optional<String> texture() {
      return texture.isEmpty() ? Optional.empty() : Optional.of(texture);
    }

    /// The tint, or the flat color of a quad with no texture.
    int tint() {
      return tint;
    }

    /// Whether a client draws the quad blended.
    boolean translucent() {
      return liquid == Liquid.WATER;
    }

    /// One of the twenty numbers of the quad.
    int number(int index) {
      return numbers[index];
    }
  }

  /// What lies beside a cell on one of its sides.
  ///
  /// @param liquid the liquid the neighbor holds
  /// @param hides whether the neighbor's own quads cover and are opaque on the side that faces back
  /// @param height the height of the neighbor's liquid, 0 when it does not hold the cell's liquid
  private record Beside(Liquid liquid, boolean hides, int height) {}

  /// The liquid quads of cells of a layer, drawn with these drawings at a level of detail.
  ///
  /// @param drawingOf the drawing of what a layer holds at a cell
  LiquidQuads(
      SceneLayer layer,
      SceneDrawings drawings,
      SceneDetail detail,
      Function<SceneItem, SceneDrawing> drawingOf) {
    this.layer = layer;
    this.drawings = drawings;
    this.detail = detail;
    this.drawingOf = drawingOf;
  }

  /// The liquid a layer's item holds, none for an item that is not a block.
  private static Liquid held(SceneItem item) {
    return item instanceof SceneItem.Block block ? Liquid.of(block.content()) : Liquid.NONE;
  }

  /// Gives the sink the quads of the liquid the cell holds, in the order of the sides, or none for
  /// a cell that holds no liquid.
  void of(int x, int y, int z, SceneItem.Block block, Consumer<Quad> sink) {
    Liquid held = Liquid.of(block.content());
    if (held == Liquid.NONE) {
      return;
    }

    int height = height(x, y, z, block.content());
    SceneDrawing own = drawingOf.apply(block);
    for (Face side : Face.values()) {
      if (own instanceof SceneDrawing.Quads quads && quads.occludes(detail, side)) {
        continue;
      }

      int bottom = bottom(side, held, height, beside(x, y, z, side, held));
      if (bottom != NONE) {
        sink.accept(quad(side, bottom, height, held, block));
      }
    }
  }

  /// What lies on a side of the cell at `(x, y, z)`, which holds a liquid.
  private Beside beside(int x, int y, int z, Face side, Liquid held) {
    int[] step = SceneTiles.step(side);
    int[] at = {x + step[0], y + step[1], z + step[2]};
    Optional<SceneItem> neighbor = layer.at(at[0], at[1], at[2]);
    if (neighbor.isEmpty()) {
      return new Beside(Liquid.NONE, false, 0);
    }

    SceneItem item = neighbor.get();
    boolean hides =
        drawingOf.apply(item) instanceof SceneDrawing.Quads quads
            && quads.occludes(detail, SceneTiles.opposite(side));
    Liquid there = held(item);
    boolean same = there == held && item instanceof SceneItem.Block;
    int height = same ? height(at[0], at[1], at[2], ((SceneItem.Block) item).content()) : 0;
    return new Beside(there, hides, height);
  }

  /// The bottom of the quad on a side in units, or [#NONE] when the side has none.
  private static int bottom(Face side, Liquid held, int height, Beside beside) {
    boolean same = beside.liquid() == held;
    return switch (side) {
      case DOWN -> same || beside.hides() ? NONE : 0;
      case UP -> same ? NONE : 0;
      case NORTH, SOUTH, WEST, EAST -> {
        if (!same) {
          yield beside.hides() ? NONE : 0;
        }

        yield beside.height() < height ? beside.height() : NONE;
      }
    };
  }

  /// The height of the liquid a content holds at a cell, in units: a whole cell when the cell above
  /// holds the same liquid.
  private int height(int x, int y, int z, Content content) {
    Liquid held = Liquid.of(content);
    boolean covered = layer.at(x, y + 1, z).filter(above -> held(above) == held).isPresent();
    if (covered) {
      return FULL;
    }

    int level = Liquid.levelOf(content);
    return level >= FIRST_FALLING_LEVEL ? SOURCE_HEIGHT : HEIGHTS[level];
  }

  /// The quad of a side from `bottom` to `top` units.
  private Quad quad(Face side, int bottom, int top, Liquid held, SceneItem.Block block) {
    String texture = textureOf(held, side);
    boolean has = drawings.holds(entryOf(texture));
    int tint =
        held == Liquid.WATER ? drawings.waterColor(block.biomes()) : has ? NO_TINT : LAVA_FLAT;

    return new Quad(has ? texture : "", tint, held, numbers(side, bottom, top));
  }

  /// The texture of a liquid's quad: the still one for a top and a bottom, the flowing one for a
  /// side.
  private static String textureOf(Liquid held, Face side) {
    String name = held == Liquid.WATER ? "water" : "lava";
    boolean still = side == Face.DOWN || side == Face.UP;
    return "minecraft:block/" + name + (still ? "_still" : "_flow");
  }

  /// The archive entry of a texture of the `minecraft` namespace.
  private static String entryOf(String texture) {
    return "assets/minecraft/textures/" + texture.substring("minecraft:".length()) + ".png";
  }

  /// The twenty numbers of a side's quad, with the corners of the contract's table.
  private static int[] numbers(Face side, int bottom, int top) {
    int[][] corners = corners(side, bottom, top);
    int[][] uv = uv(side, bottom, top);
    int[] numbers = new int[CORNERS * NUMBERS];

    for (int k = 0; k < CORNERS; k++) {
      System.arraycopy(corners[k], 0, numbers, NUMBERS * k, 3);
      numbers[NUMBERS * k + 3] = uv[k][0];
      numbers[NUMBERS * k + 4] = uv[k][1];
    }
    return numbers;
  }

  /// The four corners of a side's quad, as x, y and z, with a side's bottom `b` and top `t`.
  private static int[][] corners(Face side, int b, int t) {
    return switch (side) {
      case DOWN -> new int[][] {{0, 0, FULL}, {0, 0, 0}, {FULL, 0, 0}, {FULL, 0, FULL}};
      case UP -> new int[][] {{0, t, 0}, {0, t, FULL}, {FULL, t, FULL}, {FULL, t, 0}};
      case NORTH -> new int[][] {{FULL, t, 0}, {FULL, b, 0}, {0, b, 0}, {0, t, 0}};
      case SOUTH -> new int[][] {{0, t, FULL}, {0, b, FULL}, {FULL, b, FULL}, {FULL, t, FULL}};
      case WEST -> new int[][] {{0, t, 0}, {0, b, 0}, {0, b, FULL}, {0, t, FULL}};
      case EAST -> new int[][] {{FULL, t, FULL}, {FULL, b, FULL}, {FULL, b, 0}, {FULL, t, 0}};
    };
  }

  /// The texture coordinates of a side's corners: the whole texture for a top and a bottom, and for
  /// a side the left half of its width and the rows from `top` down to `bottom`.
  private static int[][] uv(Face side, int bottom, int top) {
    if (side == Face.DOWN || side == Face.UP) {
      return new int[][] {{0, 0}, {0, WHOLE}, {WHOLE, WHOLE}, {WHOLE, 0}};
    }

    int v0 = V_PER_UNIT * (FULL - top);
    int v1 = V_PER_UNIT * (FULL - bottom);
    return new int[][] {{0, v0}, {0, v1}, {HALF_WIDTH, v1}, {HALF_WIDTH, v0}};
  }
}

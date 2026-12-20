package org.assemblyengine.engine.render.raster;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Small scenes for the tests that look at pixels: a stored snapshot of 3 by 3 chunks that are all
/// air but for one block in the chunk (0, 0), and a plan whose two cells frame the floor at y 0.
/// Where a point of the world shows in an image is worked out from the pose, so a test says which
/// pixel it reads by the point it means.
public final class TinyScene {
  public static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  public static final int LAYER = 256;

  /// The color of a cell drawn as a fallback, as `0xRRGGBB`.
  public static final int FALLBACK_COLOR = 0xFF00FF;

  // The tick of the snapshots, which no image reads.
  public static final long TICK = 1_728_000;
  // The cell (12, 0, 2) in the chunk (0, 0): layer 0, z 2, x 12.
  public static final int NORTH_EAST = 2 * 16 + 12;
  private static final int ROW = 1 + Pose.WIDTH * 3;

  private TinyScene() {}

  /// A chunk of 16 layers from y 0 that is all air.
  public static SnapshotChunk air(int cx, int cz) {
    return new SnapshotChunk.Ok(
        new ChunkPos(cx, cz), List.of(AIR), List.of(new SnapshotChunk.Run(0, 16 * LAYER)));
  }

  /// A chunk of 16 layers from y 0 that is air but for one block at the cell index given.
  public static SnapshotChunk blockAt(Content block, int cx, int cz, int index) {
    return new SnapshotChunk.Ok(
        new ChunkPos(cx, cz),
        List.of(AIR, block),
        List.of(
            new SnapshotChunk.Run(0, index),
            new SnapshotChunk.Run(1, 1),
            new SnapshotChunk.Run(0, 16 * LAYER - index - 1)));
  }

  /// A snapshot of the 3 by 3 chunks around the origin, all air but for the chunk (0, 0) given.
  public static StoredSnapshot around(SnapshotChunk origin) {
    var chunks = new ArrayList<SnapshotChunk>();

    for (int cz = -1; cz <= 1; cz++) {
      for (int cx = -1; cx <= 1; cx++) {
        chunks.add(cx == 0 && cz == 0 ? origin : air(cx, cz));
      }
    }

    return new StoredSnapshot(
        "minecraft:overworld", TICK, 0, 16, new Snapshot.Area(-1, -1, 3, 3), chunks);
  }

  /// The plan of two cells at the corners of the floor at y 0, which sets both to air.
  public static List<List<Cell>> corners() {
    return List.of(
        List.of(new Cell(new Position(0, 0, 0), AIR, AIR)),
        List.of(new Cell(new Position(15, 0, 15), AIR, AIR)));
  }

  /// The rows of the image of a snapshot and a plan, with the cells drawn as the function says.
  public static byte[] draw(
      StoredSnapshot snapshot,
      List<List<Cell>> units,
      View view,
      ImageKind image,
      Function<Content, Drawing> drawings) {
    return draw(snapshot, units, List.of(), List.of(), view, image, drawings);
  }

  /// The rows of the image of a snapshot and a plan with `confirm` and `conflict` cells, with the
  /// cells drawn as the function says.
  public static byte[] draw(
      StoredSnapshot snapshot,
      List<List<Cell>> units,
      List<PlanReading.Confirm> confirms,
      List<Position> conflicts,
      View view,
      ImageKind image,
      Function<Content, Drawing> drawings) {
    Frame frame = Frame.of(units, confirms, conflicts).orElseThrow();

    Scene scene = Scene.build(frame, snapshot, units, confirms, conflicts, image, drawings);

    return Rasterizer.draw(scene, Pose.of(view, frame), image);
  }

  /// A cell drawn as a fallback: the six faces of a unit cube in the color `FF00FF`, in the order
  /// of the sides.
  public static Drawing fallbackCube() {
    return solidCube(FALLBACK_COLOR);
  }

  /// A cell drawn as the six faces of a unit cube of one color, as `0xRRGGBB`, in the order of the
  /// sides.
  public static Drawing solidCube(int color) {
    Texture texture = Texture.solid(color);
    Drawing.Affine none = new Drawing.Affine(0, 0, 0, 0);
    var quads = new ArrayList<Drawing.Quad>();

    for (Face side : Face.values()) {
      Edges edges = edges(side);
      Pose.Vec normal = side.direction();

      quads.add(
          new Drawing.Quad(
              side,
              true,
              normal,
              normal.dot(edges.corner()),
              along(edges.across(), edges.corner()),
              along(edges.down(), edges.corner()),
              none,
              none,
              texture));
    }

    return new Drawing(quads, true);
  }

  /// A face of the unit cube: its top left corner as seen from outside, and the edges that run
  /// right and down from it.
  private record Edges(Pose.Vec corner, Pose.Vec across, Pose.Vec down) {}

  private static Edges edges(Face side) {
    return switch (side) {
      case DOWN -> new Edges(new Pose.Vec(0, 0, 1), new Pose.Vec(1, 0, 0), new Pose.Vec(0, 0, -1));
      case UP -> new Edges(new Pose.Vec(0, 1, 0), new Pose.Vec(1, 0, 0), new Pose.Vec(0, 0, 1));
      case NORTH ->
          new Edges(new Pose.Vec(1, 1, 0), new Pose.Vec(-1, 0, 0), new Pose.Vec(0, -1, 0));
      case SOUTH -> new Edges(new Pose.Vec(0, 1, 1), new Pose.Vec(1, 0, 0), new Pose.Vec(0, -1, 0));
      case WEST -> new Edges(new Pose.Vec(0, 1, 0), new Pose.Vec(0, 0, 1), new Pose.Vec(0, -1, 0));
      case EAST -> new Edges(new Pose.Vec(1, 1, 1), new Pose.Vec(0, 0, -1), new Pose.Vec(0, -1, 0));
    };
  }

  // The position along a unit edge of a face, 0 at its corner and 1 at the edge's far end.
  private static Drawing.Affine along(Pose.Vec edge, Pose.Vec corner) {
    return new Drawing.Affine(edge.x(), edge.y(), edge.z(), -corner.dot(edge));
  }

  /// The pixel at a column and a row of an image, as `0xRRGGBB`.
  public static int pixel(byte[] rows, int x, int y) {
    int at = y * ROW + 1 + x * 3;

    return ((rows[at] & 0xFF) << 16) | ((rows[at + 1] & 0xFF) << 8) | (rows[at + 2] & 0xFF);
  }

  /// The pixel that shows a point of the world in the view of the floor that [#corners] frames,
  /// found by projecting the point through the pose as the contract's ray does.
  public static int at(byte[] rows, View view, double x, double y, double z) {
    Frame frame = Frame.of(corners(), List.of(), List.of()).orElseThrow();
    Pose pose = Pose.of(view, frame);

    Pose.Vec offset = new Pose.Vec(x, y, z).minus(pose.eye());
    double scale = offset.dot(pose.forward()) / pose.focal();

    int column = (int) Math.floor(Pose.WIDTH / 2.0 + offset.dot(pose.right()) / scale);
    int row = (int) Math.floor(Pose.HEIGHT / 2.0 - offset.dot(pose.up()) / scale);

    return pixel(rows, column, row);
  }
}

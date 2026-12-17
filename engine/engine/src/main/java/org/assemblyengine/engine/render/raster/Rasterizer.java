package org.assemblyengine.engine.render.raster;

import java.util.List;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.sync.protocol.Position;

/// Draws a scene from a pose: each pixel shows what its ray meets first, found by walking the cells
/// the ray passes through in order and testing the rectangles of each drawn cell. It allocates
/// nothing per pixel, since an image has 1.44 million of them.
///
/// A rectangle is met only from the side it looks toward and only inside its cell. A surface shows
/// its texture's pixel scaled by its side's share of the light, or as it is when its element has
/// `shade` off. A pixel of a texture that is mostly clear is not met, and a pixel whose ray meets
/// nothing shows the sky color.
///
/// Determinism: floating point stays inside the render. The rays and hits are `double` arithmetic
/// in operations Java defines bit for bit on every platform (addition, subtraction, multiplication,
/// division and floor), and the pose and the rectangles come from `StrictMath`. Everything that
/// leaves this class is an integer: the pixels of the rows. Tints, light shares and texture pixels
/// are integer arithmetic, so the same scene and pose give the same bytes everywhere.
public final class Rasterizer {
  // A texture pixel with less alpha than this is clear and the ray goes through it: the game's
  // cutout rendering, without blending.
  private static final int OPAQUE_FROM = 128;
  // How far outside a rectangle or its cell a hit may be and still count, in cells, so that the
  // rounding of a ray along a shared edge or a cell wall leaves no gap.
  private static final double EDGE = 1e-9;
  private static final int ROW = 1 + Pose.WIDTH * 3;

  private final Scene scene;
  private final Pose pose;
  private final int[] cells;
  // The eye in the scene's own coordinates, where its least corner is the origin.
  private final Pose.Vec eye;
  private final CellTraversal traversal;
  private final RayColor rayColor;

  /// A rasterizer of a scene from a pose. The eye is worked out once, in the scene's own
  /// coordinates, where its least corner is the origin.
  private Rasterizer(Scene scene, Pose pose, ImageKind image) {
    this.scene = scene;
    this.pose = pose;
    this.cells = scene.cells();

    Position origin = scene.origin();
    this.eye =
        new Pose.Vec(
            pose.eye().x() - origin.x(), pose.eye().y() - origin.y(), pose.eye().z() - origin.z());
    this.traversal = new CellTraversal(eye, scene.sizeX(), scene.sizeY(), scene.sizeZ());
    this.rayColor = new RayColor(image, traversal.cellBudget());
  }

  /// The rows of the image, top row first, each the filter type byte 0 and then its pixels as red,
  /// green and blue, which is what the PNG's data compresses.
  public static byte[] draw(Scene scene, Pose pose, ImageKind image) {
    return new Rasterizer(scene, pose, image).rows();
  }

  /// Traces the ray of every pixel, top row first.
  private byte[] rows() {
    byte[] rows = new byte[Pose.HEIGHT * ROW];
    Pose.Vec forward = pose.forward();
    Pose.Vec up = pose.up();
    Pose.Vec right = pose.right();

    for (int py = 0; py < Pose.HEIGHT; py++) {
      // The ray of pixel (px, py) is forward * f + right * (px + 1/2 - 800) - up * (py + 1/2 -
      // 450).
      double down = py + 0.5 - Pose.HEIGHT / 2.0;
      double rowX = forward.x() * pose.focal() - up.x() * down;
      double rowY = forward.y() * pose.focal() - up.y() * down;
      double rowZ = forward.z() * pose.focal() - up.z() * down;

      for (int px = 0; px < Pose.WIDTH; px++) {
        double across = px + 0.5 - Pose.WIDTH / 2.0;
        int rgb =
            trace(rowX + right.x() * across, rowY + right.y() * across, rowZ + right.z() * across);

        int at = py * ROW + 1 + px * 3;
        rows[at] = (byte) (rgb >> 16);
        rows[at + 1] = (byte) (rgb >> 8);
        rows[at + 2] = (byte) rgb;
      }
    }

    return rows;
  }

  /// A ray stops at its first opaque hit or when it leaves the scene.
  private int trace(double dx, double dy, double dz) {
    if (!traversal.start(dx, dy, dz)) {
      return RayColor.SKY;
    }

    rayColor.reset();
    int surface;
    do {
      surface = sampleCell(cells[traversal.index()], dx, dy, dz);
    } while (surface < 0 && traversal.advance());
    return rayColor.finish(surface);
  }

  /// Only a drawing can stop the ray. Other cells can still affect its background.
  private int sampleCell(int value, double dx, double dy, double dz) {
    if ((value & Scene.WHAT) < Scene.FIRST_DRAWING) {
      rayColor.pass(value);
      return RayColor.NO_SURFACE;
    }

    int hit =
        surface(scene.drawing(value), traversal.x(), traversal.y(), traversal.z(), dx, dy, dz);
    return rayColor.tintSurface(value, hit);
  }

  /// The color of the nearest rectangle the ray meets in a drawn cell, or -1 when it meets none. A
  /// rectangle is met only by a ray that runs against the way it looks, so a face is not seen from
  /// behind, and only inside the cell, so nothing is drawn outside the scene. The ray goes on
  /// through a texture pixel that is clear.
  private int surface(Drawing drawing, int ix, int iy, int iz, double dx, double dy, double dz) {
    List<Drawing.Quad> quads = drawing.quads();
    // The eye in the cell's own coordinates, where the cell is the unit cube from the origin.
    double ex = eye.x() - ix;
    double ey = eye.y() - iy;
    double ez = eye.z() - iz;

    double nearest = Double.POSITIVE_INFINITY;
    int color = RayColor.NO_SURFACE;
    for (int i = 0; i < quads.size(); i++) {
      Drawing.Quad quad = quads.get(i);
      Pose.Vec normal = quad.normal();
      double toward = normal.x() * dx + normal.y() * dy + normal.z() * dz;
      if (toward >= 0) {
        continue;
      }

      double at = (quad.offset() - (normal.x() * ex + normal.y() * ey + normal.z() * ez)) / toward;
      // The later of two rectangles at one distance wins, as the list's order says.
      if (at < 0 || at > nearest) {
        continue;
      }

      double hx = ex + dx * at;
      double hy = ey + dy * at;
      double hz = ez + dz * at;
      if (!inside(hx)
          || !inside(hy)
          || !inside(hz)
          || !inside(quad.across().at(hx, hy, hz))
          || !inside(quad.down().at(hx, hy, hz))) {
        continue;
      }

      int pixel = quad.texture().sample(quad.u().at(hx, hy, hz), quad.v().at(hx, hy, hz));
      if ((pixel >>> 24) >= OPAQUE_FROM) {
        nearest = at;
        color = quad.shade() ? quad.side().shade(pixel & 0xFFFFFF) : pixel & 0xFFFFFF;
      }
    }

    return color;
  }

  /// Whether a position from 0 to 1 is inside, give or take the edge allowance.
  private static boolean inside(double position) {
    return position >= -EDGE && position <= 1 + EDGE;
  }
}

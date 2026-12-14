package org.assemblyengine.engine.render.raster;

import java.util.List;
import org.assemblyengine.engine.core.ImageKind;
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
  // The overworld's sky at time of day 6000.
  private static final int SKY = 0x78A7FF;
  private static final int UNKNOWN_COLOR = 0x00FFFF;
  private static final int WRITE_TINT = 0x33CC66;
  private static final int CONFIRM_TINT = 0xFF9100;
  private static final int CONFLICT_TINT = 0xE53935;
  private static final int TINT_PERCENT = 40;
  private static final int PERCENT = 100;
  // A texture pixel with less alpha than this is clear and the ray goes through it: the game's
  // cutout rendering, without blending.
  private static final int OPAQUE_FROM = 128;
  // How far outside a rectangle or its cell a hit may be and still count, in cells, so that the
  // rounding of a ray along a shared edge or a cell wall leaves no gap.
  private static final double EDGE = 1e-9;
  private static final int ROW = 1 + Pose.WIDTH * 3;

  private final Scene scene;
  private final Pose pose;
  private final boolean tinted;
  private final int[] cells;
  private final int sizeX;
  private final int sizeY;
  private final int sizeZ;
  // The eye in the scene's own coordinates, where its least corner is the origin.
  private final double eyeX;
  private final double eyeY;
  private final double eyeZ;
  // The tints of the cells without content that the ray has passed, nearest first.
  private final int[] passed;

  /// A rasterizer of a scene from a pose. The eye is worked out once, in the scene's own
  /// coordinates, where its least corner is the origin.
  private Rasterizer(Scene scene, Pose pose, ImageKind image) {
    this.scene = scene;
    this.pose = pose;
    this.tinted = image == ImageKind.CHANGE;
    this.cells = scene.cells();
    this.sizeX = scene.sizeX();
    this.sizeY = scene.sizeY();
    this.sizeZ = scene.sizeZ();

    Position origin = scene.origin();
    this.eyeX = pose.eye().x() - origin.x();
    this.eyeY = pose.eye().y() - origin.y();
    this.eyeZ = pose.eye().z() - origin.z();

    this.passed = new int[sizeX + sizeY + sizeZ + 3];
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

  /// The color a ray shows: the first drawn surface it meets, else `00FFFF` if it passed a cell
  /// without content, else the sky, in each case behind the tints of the cells it passed.
  private int trace(double dx, double dy, double dz) {
    double near =
        Math.max(
            0,
            Math.max(
                entry(eyeX, dx, sizeX), Math.max(entry(eyeY, dy, sizeY), entry(eyeZ, dz, sizeZ))));
    double far =
        Math.min(exit(eyeX, dx, sizeX), Math.min(exit(eyeY, dy, sizeY), exit(eyeZ, dz, sizeZ)));

    if (sizeX == 0 || sizeY == 0 || sizeZ == 0 || near > far) {
      return SKY;
    }

    int ix = cell(eyeX + dx * near, sizeX);
    int iy = cell(eyeY + dy * near, sizeY);
    int iz = cell(eyeZ + dz * near, sizeZ);
    int stepX = dx > 0 ? 1 : -1;
    int stepY = dy > 0 ? 1 : -1;
    int stepZ = dz > 0 ? 1 : -1;

    double nextX = next(eyeX, dx, ix);
    double nextY = next(eyeY, dy, iy);
    double nextZ = next(eyeZ, dz, iz);
    double perX = dx == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dx);
    double perY = dy == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dy);
    double perZ = dz == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dz);

    int count = 0;
    boolean sawUnknown = false;
    int color = -1;
    while (color < 0) {
      int value = cells[(iy * sizeZ + iz) * sizeX + ix];
      int what = value & Scene.WHAT;
      boolean plan = tinted && (value & Scene.PLAN) != 0;
      int kindTint =
          (value & Scene.CONFLICT) != 0
              ? CONFLICT_TINT
              : (value & Scene.CONFIRM) != 0 ? CONFIRM_TINT : WRITE_TINT;

      if (what == Scene.UNKNOWN) {
        sawUnknown = true;
      } else if (what == Scene.NOTHING) {
        // A cell of the plan drawn as nothing is a unit cube of its tint over what is behind it.
        if (plan) {
          passed[count++] = kindTint;
        }
      } else {
        int surface = surface(scene.drawing(value), ix, iy, iz, dx, dy, dz);
        color = surface >= 0 && plan ? tint(surface, kindTint) : surface;
      }

      if (nextX < nextY && nextX < nextZ) {
        ix += stepX;
        nextX += perX;
        if (ix < 0 || ix >= sizeX) {
          break;
        }
      } else if (nextY < nextZ) {
        iy += stepY;
        nextY += perY;
        if (iy < 0 || iy >= sizeY) {
          break;
        }
      } else {
        iz += stepZ;
        nextZ += perZ;
        if (iz < 0 || iz >= sizeZ) {
          break;
        }
      }
    }

    int shown = color >= 0 ? color : sawUnknown ? UNKNOWN_COLOR : SKY;
    for (int i = count - 1; i >= 0; i--) {
      shown = tint(shown, passed[i]);
    }

    return shown;
  }

  /// The ray parameter at which the ray enters the slab of one axis, from 0 to the scene's size. A
  /// ray parallel to the slab is in it everywhere or nowhere.
  private static double entry(double eye, double direction, int size) {
    if (direction == 0) {
      return eye >= 0 && eye <= size ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
    }

    return Math.min(-eye / direction, (size - eye) / direction);
  }

  /// The ray parameter at which the ray leaves the slab.
  private static double exit(double eye, double direction, int size) {
    if (direction == 0) {
      return eye >= 0 && eye <= size ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
    }

    return Math.max(-eye / direction, (size - eye) / direction);
  }

  /// The cell a coordinate is in, the nearest cell of the scene when rounding put it on the edge.
  private static int cell(double at, int size) {
    return Math.min(Math.max((int) Math.floor(at), 0), size - 1);
  }

  /// The ray parameter at which the ray leaves the cell along one axis.
  private static double next(double eye, double direction, int cell) {
    if (direction == 0) {
      return Double.POSITIVE_INFINITY;
    }

    return ((direction > 0 ? cell + 1 : cell) - eye) / direction;
  }

  /// The color of the nearest rectangle the ray meets in a drawn cell, or -1 when it meets none. A
  /// rectangle is met only by a ray that runs against the way it looks, so a face is not seen from
  /// behind, and only inside the cell, so nothing is drawn outside the scene. The ray goes on
  /// through a texture pixel that is clear.
  private int surface(Drawing drawing, int ix, int iy, int iz, double dx, double dy, double dz) {
    List<Drawing.Quad> quads = drawing.quads();
    // The eye in the cell's own coordinates, where the cell is the unit cube from the origin.
    double ex = eyeX - ix;
    double ey = eyeY - iy;
    double ez = eyeZ - iz;

    double nearest = Double.POSITIVE_INFINITY;
    int color = -1;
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

  /// The color under a tint at 40 percent: 60 * drawn + 40 * tint over 100 in each channel, rounded
  /// down.
  private static int tint(int drawn, int tint) {
    int red = mix((drawn >> 16) & 0xFF, (tint >> 16) & 0xFF);
    int green = mix((drawn >> 8) & 0xFF, (tint >> 8) & 0xFF);
    int blue = mix(drawn & 0xFF, tint & 0xFF);

    return (red << 16) | (green << 8) | blue;
  }

  private static int mix(int drawn, int tint) {
    return ((PERCENT - TINT_PERCENT) * drawn + TINT_PERCENT * tint) / PERCENT;
  }
}

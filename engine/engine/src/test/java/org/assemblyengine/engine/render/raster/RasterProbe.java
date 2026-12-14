package org.assemblyengine.engine.render.raster;

/// Reads the parts of the raster types that only tests look at, so those parts stay package-private
/// and the tests of the asset package reach them here.
public final class RasterProbe {
  private RasterProbe() {}

  /// The pixel of a texture at a position, as `0xAARRGGBB`.
  public static int sample(Texture texture, double u, double v) {
    return texture.sample(u, v);
  }

  /// The count of pixels along a row of a texture.
  public static int width(Texture texture) {
    return texture.width();
  }

  /// The count of pixels along a column of a texture.
  public static int height(Texture texture) {
    return texture.height();
  }

  /// The value of an affine function at a point.
  public static double at(Drawing.Affine function, double x, double y, double z) {
    return function.at(x, y, z);
  }

  /// The bytes every PNG file starts with, written out here so that a test of the encoder compares
  /// against bytes the encoder did not supply.
  public static byte[] signature() {
    return new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
  }
}

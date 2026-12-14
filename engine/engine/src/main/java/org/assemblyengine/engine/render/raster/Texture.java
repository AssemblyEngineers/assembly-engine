package org.assemblyengine.engine.render.raster;

import org.assemblyengine.engine.core.EngineFault;

/// The pixels of a face's texture, read from a PNG entry of the asset archive: the colors a face
/// shows, looked up by position on the face. A texture taller than it is wide is a strip of frames
/// and holds its first. Nearest-pixel lookup, with positions off the texture taking the pixel on
/// its edge, so a lookup depends on no filtering a platform could do differently.
public final class Texture {
  /// The color of a texture the archive holds as an entry but that no pixels can be read from, the
  /// game's missing-texture magenta.
  public static final Texture MISSING = solid(0xFF00FF);

  private final int width;
  private final int height;
  // Row by row from the top, each pixel as 0xAARRGGBB.
  private final int[] argb;

  /// A texture of the pixels given, row by row from the top, each as `0xAARRGGBB`.
  public Texture(int width, int height, int[] argb) {
    if (width < 1 || height < 1 || argb.length != width * height) {
      throw new EngineFault(
          "texture-has-its-pixels", width + " by " + height + " with " + argb.length + " pixels");
    }

    this.width = width;
    this.height = height;
    this.argb = argb.clone();
  }

  /// A texture of one opaque color.
  public static Texture solid(int rgb) {
    return new Texture(1, 1, new int[] {0xFF000000 | rgb});
  }

  /// This texture with a block color multiplied into it: each of a pixel's red, green and blue is
  /// `t * c / 255`, rounded down, where `t` is the pixel's and `c` the color's, and its alpha is
  /// kept, so a clear pixel stays clear.
  ///
  /// @param rgb the color as `0xRRGGBB`
  public Texture colored(int rgb) {
    int[] colored = new int[argb.length];

    for (int i = 0; i < argb.length; i++) {
      int pixel = argb[i];
      colored[i] =
          (pixel & 0xFF000000)
              | channel(pixel, rgb, 16) << 16
              | channel(pixel, rgb, 8) << 8
              | channel(pixel, rgb, 0);
    }

    return new Texture(width, height, colored);
  }

  private static int channel(int pixel, int rgb, int shift) {
    return ((pixel >> shift) & 0xFF) * ((rgb >> shift) & 0xFF) / 0xFF;
  }

  /// The pixel at a position, as fractions of the texture's width and height from its top left.
  ///
  /// @return the pixel as `0xAARRGGBB`
  int sample(double u, double v) {
    int x = Math.min(Math.max((int) Math.floor(u * width), 0), width - 1);
    int y = Math.min(Math.max((int) Math.floor(v * height), 0), height - 1);

    return argb[y * width + x];
  }

  /// The pixel at a position counted in pixels from the top left, as `0xAARRGGBB`.
  ///
  /// @throws IndexOutOfBoundsException when the position is off the texture
  public int pixel(int x, int y) {
    if (x < 0 || x >= width || y < 0 || y >= height) {
      throw new IndexOutOfBoundsException(x + ", " + y + " is off a " + width + " by " + height);
    }

    return argb[y * width + x];
  }

  /// The count of pixels along a row.
  int width() {
    return width;
  }

  /// The count of pixels along a column.
  int height() {
    return height;
  }
}

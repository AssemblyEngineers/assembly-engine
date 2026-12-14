package org.assemblyengine.engine.render.asset;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import org.assemblyengine.engine.render.raster.Png;
import org.assemblyengine.engine.render.raster.PngChunks;
import org.assemblyengine.engine.render.raster.Texture;

/// Reads the PNG of a texture entry into a [Texture]: every color type and bit depth the format
/// has, with the `PLTE` and `tRNS` chunks, and no interlacing. A file that is none of these, or is
/// cut short or corrupt, gives nothing, and the face shows the missing texture. The chunks' CRCs
/// are not checked, since the game does not either, and a strip of frames is read only down to its
/// first frame, so a long strip costs no more than one frame.
final class TexturePng {
  // The most pixels one frame may have, 2048 by 2048, so a hostile archive cannot ask for more
  // memory than a texture pack can need.
  private static final long MAX_PIXELS = 1L << 22;
  private static final int IHDR_SIZE = 13;
  // The width and the height of a colormap of the game.
  static final int COLORMAP_SIZE = 256;
  private static final int FILTER_SUB = 1;
  private static final int FILTER_UP = 2;
  private static final int FILTER_AVERAGE = 3;
  private static final int FILTER_PAETH = 4;
  private static final int GRAY = 0;
  private static final int RGB = 2;
  private static final int PALETTE = 3;
  private static final int GRAY_ALPHA = 4;
  private static final int RGBA = 6;
  private static final int OPAQUE = 255;
  // The least alpha a pixel of a texture that hides what it covers has.
  private static final int OPAQUE_ALPHA = 128;

  private TexturePng() {}

  /// What `IHDR` says about the image.
  private record Header(int width, int height, int depth, int type) {
    int bitsPerPixel() {
      return depth * channels();
    }

    /// The count of samples in a pixel.
    int channels() {
      return switch (type) {
        case GRAY, PALETTE -> 1;
        case GRAY_ALPHA -> 2;
        case RGB -> 3;
        default -> 4;
      };
    }

    int rowBytes() {
      return (width * bitsPerPixel() + 7) / 8;
    }

    /// The rows of the first frame: all of them for a texture at least as wide as it is tall.
    int frameHeight() {
      return Math.min(height, width);
    }
  }

  /// The parts of the file the pixels come from, which no one may change.
  private static final class Parts {
    private final Header header;
    private final byte[] palette;
    private final byte[] transparency;
    private final byte[] compressed;

    /// The parts as read; the arrays are kept, not copied.
    Parts(Header header, byte[] palette, byte[] transparency, byte[] compressed) {
      this.header = header;
      this.palette = palette;
      this.transparency = transparency;
      this.compressed = compressed;
    }
  }

  /// The offsets and dimensions used to undo one row's filter.
  private record UnfilterRow(
      int sourceOffset,
      int destinationOffset,
      int index,
      int rowBytes,
      int bytesPerPixel,
      int filter) {}

  /// The header and coordinates used to decode one pixel.
  private record PixelPosition(Header header, int row, int x) {}

  /// The three color samples and bit depth of an RGB pixel.
  private record RgbSamples(int red, int green, int blue, int depth) {}

  /// The red, green and blue of the pixels of a colormap, row by row from the top and as
  /// `0xRRGGBB`, or nothing when the bytes are not a PNG this reads whose own width and height are
  /// both [#COLORMAP_SIZE]. The size is the PNG's, not that of the first frame of a texture taller
  /// than it is wide.
  static Optional<int[]> colormap(byte[] file) {
    Optional<Parts> parsed = parts(file);
    if (parsed.isEmpty()
        || parsed.get().header.width() != COLORMAP_SIZE
        || parsed.get().header.height() != COLORMAP_SIZE) {
      return Optional.empty();
    }

    return read(file)
        .map(texture -> {
          int[] rgb = new int[COLORMAP_SIZE * COLORMAP_SIZE];
          for (int y = 0; y < COLORMAP_SIZE; y++) {
            for (int x = 0; x < COLORMAP_SIZE; x++) {
              rgb[y * COLORMAP_SIZE + x] = texture.pixel(x, y) & 0xFFFFFF;
            }
          }
          return rgb;
        });
  }

  /// The texture of a PNG file's bytes, or nothing when they are not a PNG this reads.
  static Optional<Texture> read(byte[] file) {
    return parts(file)
        .flatMap(parsed ->
            unfiltered(parsed.header, parsed.compressed)
                .map(rows ->
                    new Texture(
                        parsed.header.width(),
                        parsed.header.frameHeight(),
                        pixels(parsed.header, rows, parsed.palette, parsed.transparency))));
  }

  /// Whether every pixel of the first frame of a PNG file's bytes has an alpha of at least 128, so
  /// a face of the texture hides what it covers in a scene tile. A file that [#read] does not read
  /// is opaque, as a render draws it solid. The alpha is read on its own and not from the pixels a
  /// render draws: an index of color type 3 takes its `tRNS` entry, or 255 past the chunk, whether
  /// or not the palette has an entry for it.
  static boolean opaque(byte[] file) {
    Optional<Parts> parsed = parts(file);
    Optional<byte[]> rows = parsed.flatMap(found -> unfiltered(found.header, found.compressed));
    if (parsed.isEmpty() || rows.isEmpty()) {
      return true;
    }

    Header header = parsed.get().header;
    for (int y = 0; y < header.frameHeight(); y++) {
      for (int x = 0; x < header.width(); x++) {
        var position = new PixelPosition(header, y * header.rowBytes(), x);
        if (alpha(position, rows.get(), parsed.get().transparency) < OPAQUE_ALPHA) {
          return false;
        }
      }
    }
    return true;
  }

  /// The alpha of one pixel of a row, from 0 to 255: its alpha channel cut to the high byte, its
  /// `tRNS` entry for an index, and for gray and color 0 when `tRNS` names its value and 255
  /// otherwise.
  private static int alpha(PixelPosition position, byte[] rows, byte[] transparency) {
    int depth = position.header().depth();
    int row = position.row();
    int x = position.x();
    return switch (position.header().type()) {
      case GRAY -> grayKeyed(sample(rows, row, x, depth), transparency) ? 0 : OPAQUE;
      case PALETTE -> {
        int index = sample(rows, row, x, depth);
        yield index < transparency.length ? transparency[index] & 0xFF : OPAQUE;
      }
      case GRAY_ALPHA -> narrow(sample(rows, row, 2 * x + 1, depth), depth);
      case RGB ->
          rgbKeyed(
                  new RgbSamples(
                      sample(rows, row, 3 * x, depth),
                      sample(rows, row, 3 * x + 1, depth),
                      sample(rows, row, 3 * x + 2, depth),
                      depth),
                  transparency)
              ? 0
              : OPAQUE;
      default -> narrow(sample(rows, row, 4 * x + 3, depth), depth);
    };
  }

  /// Splits the file into its header, palette, transparency and the data of its `IDAT` chunks, up
  /// to `IEND`. A second `IHDR` or a file with none refuses.
  private static Optional<Parts> parts(byte[] file) {
    if (!Png.hasSignature(file)) {
      return Optional.empty();
    }

    Optional<Header> header = Optional.empty();
    boolean headed = false;
    byte[] palette = new byte[0];
    byte[] transparency = new byte[0];
    var data = new ByteArrayOutputStream();
    int at = Png.SIGNATURE_SIZE;
    boolean ended = false;

    while (!ended && at < file.length) {
      if (!(PngChunks.at(file, at, PngChunks.CrcCheck.IGNORED) instanceof PngChunks.Chunk chunk)) {
        return Optional.empty();
      }

      switch (chunk.type()) {
        case "IHDR" -> {
          if (headed) {
            return Optional.empty();
          }
          headed = true;
          header = header(chunk.data());
        }
        case "PLTE" -> palette = chunk.data();
        case "tRNS" -> transparency = chunk.data();
        case "IDAT" -> data.writeBytes(chunk.data());
        case "IEND" -> ended = true;
        default -> {}
      }
      at += chunk.size();
    }

    if (!ended) {
      return Optional.empty();
    }
    byte[] parsedPalette = palette;
    byte[] parsedTransparency = transparency;
    return header.map(
        value -> new Parts(value, parsedPalette, parsedTransparency, data.toByteArray()));
  }

  /// The header, or nothing when the image is interlaced, has a method other than 0, an impossible
  /// mix of color type and bit depth, or is too large.
  private static Optional<Header> header(byte[] chunk) {
    if (chunk.length != IHDR_SIZE) {
      return Optional.empty();
    }
    var buffer = ByteBuffer.wrap(chunk);
    int width = buffer.getInt();
    int height = buffer.getInt();
    int depth = buffer.get() & 0xFF;
    int type = buffer.get() & 0xFF;
    int compression = buffer.get();
    int filter = buffer.get();
    int interlace = buffer.get();

    if (compression != 0
        || filter != 0
        || interlace != 0
        || width < 1
        || height < 1
        || !allowed(type, depth)) {
      return Optional.empty();
    }

    var header = new Header(width, height, depth, type);
    return (long) width * header.frameHeight() <= MAX_PIXELS
        ? Optional.of(header)
        : Optional.empty();
  }

  /// Whether the format allows the bit depth with the color type.
  private static boolean allowed(int type, int depth) {
    return switch (type) {
      case GRAY -> depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16;
      case PALETTE -> depth == 1 || depth == 2 || depth == 4 || depth == 8;
      case RGB, GRAY_ALPHA, RGBA -> depth == 8 || depth == 16;
      default -> false;
    };
  }

  /// The rows of the first frame with their filters undone, `rowBytes` each, or nothing when the
  /// data is cut short, corrupt, or names a filter the format does not have.
  private static Optional<byte[]> unfiltered(Header header, byte[] compressed) {
    int rowBytes = header.rowBytes();
    int rows = header.frameHeight();
    byte[] filtered = new byte[rows * (1 + rowBytes)];
    try (var inflater = new Inflater()) {
      inflater.setInput(compressed);
      int total = 0;
      while (total < filtered.length) {
        int n = inflater.inflate(filtered, total, filtered.length - total);
        if (n == 0
            && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) {
          return Optional.empty();
        }
        total += n;
      }
    } catch (DataFormatException _) {
      // A texture the game could not read either: the face shows the missing texture.
      return Optional.empty();
    }

    byte[] pixels = new byte[rows * rowBytes];
    int bytesPerPixel = Math.max(1, header.bitsPerPixel() / 8);

    for (int row = 0; row < rows; row++) {
      int filter = filtered[row * (1 + rowBytes)];
      if (filter < 0 || filter > FILTER_PAETH) {
        return Optional.empty();
      }
      unfilter(
          filtered,
          pixels,
          new UnfilterRow(
              row * (1 + rowBytes) + 1, row * rowBytes, row, rowBytes, bytesPerPixel, filter));
    }

    return Optional.of(pixels);
  }

  /// Undoes the row's filter using the neighboring bytes in the destination.
  private static void unfilter(byte[] filtered, byte[] pixels, UnfilterRow row) {
    for (int i = 0; i < row.rowBytes(); i++) {
      int left =
          i >= row.bytesPerPixel()
              ? pixels[row.destinationOffset() + i - row.bytesPerPixel()] & 0xFF
              : 0;
      int above = row.index() > 0 ? pixels[row.destinationOffset() - row.rowBytes() + i] & 0xFF : 0;
      int aboveLeft =
          row.index() > 0 && i >= row.bytesPerPixel()
              ? pixels[row.destinationOffset() - row.rowBytes() + i - row.bytesPerPixel()] & 0xFF
              : 0;
      int predicted =
          switch (row.filter()) {
            case FILTER_SUB -> left;
            case FILTER_UP -> above;
            case FILTER_AVERAGE -> (left + above) / 2;
            case FILTER_PAETH -> paeth(left, above, aboveLeft);
            default -> 0;
          };
      pixels[row.destinationOffset() + i] =
          (byte) ((filtered[row.sourceOffset() + i] & 0xFF) + predicted);
    }
  }

  /// The Paeth predictor of the PNG format: whichever of the three neighbors is nearest the sum of
  /// the left and above less the above left.
  private static int paeth(int left, int above, int aboveLeft) {
    int estimate = left + above - aboveLeft;
    int toLeft = Math.abs(estimate - left);
    int toAbove = Math.abs(estimate - above);
    int toAboveLeft = Math.abs(estimate - aboveLeft);

    if (toLeft <= toAbove && toLeft <= toAboveLeft) {
      return left;
    }
    return toAbove <= toAboveLeft ? above : aboveLeft;
  }

  /// The pixels of the rows as `0xAARRGGBB`.
  private static int[] pixels(Header header, byte[] rows, byte[] palette, byte[] transparency) {
    int width = header.width();
    int height = header.frameHeight();
    int rowBytes = header.rowBytes();
    var argb = new int[width * height];

    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        argb[y * width + x] =
            pixel(new PixelPosition(header, y * rowBytes, x), rows, palette, transparency);
      }
    }

    return argb;
  }

  /// One pixel of a row, as `0xAARRGGBB`. An index with no palette entry is transparent.
  private static int pixel(
      PixelPosition position, byte[] rows, byte[] palette, byte[] transparency) {
    int depth = position.header().depth();
    return switch (position.header().type()) {
      case GRAY -> gray(sample(rows, position.row(), position.x(), depth), depth, transparency);
      case PALETTE ->
          indexed(sample(rows, position.row(), position.x(), depth), palette, transparency);
      case GRAY_ALPHA ->
          argb(
              narrow(sample(rows, position.row(), 2 * position.x() + 1, depth), depth),
              narrow(sample(rows, position.row(), 2 * position.x(), depth), depth));
      case RGB ->
          rgb(
              new RgbSamples(
                  sample(rows, position.row(), 3 * position.x(), depth),
                  sample(rows, position.row(), 3 * position.x() + 1, depth),
                  sample(rows, position.row(), 3 * position.x() + 2, depth),
                  depth),
              transparency);
      default ->
          argb(
              narrow(sample(rows, position.row(), 4 * position.x() + 3, depth), depth),
              narrow(sample(rows, position.row(), 4 * position.x(), depth), depth),
              narrow(sample(rows, position.row(), 4 * position.x() + 1, depth), depth),
              narrow(sample(rows, position.row(), 4 * position.x() + 2, depth), depth));
    };
  }

  /// A gray pixel, clear when `tRNS` names its value.
  private static int gray(int value, int depth, byte[] transparency) {
    int level = value * 255 / ((1 << depth) - 1);
    return argb(grayKeyed(value, transparency) ? 0 : OPAQUE, level);
  }

  /// Whether `tRNS` names this gray value, at the image's depth.
  private static boolean grayKeyed(int value, byte[] transparency) {
    return transparency.length >= 2 && value == key(transparency, 0);
  }

  /// A pixel that names a palette entry, with the alpha `tRNS` gives it. An index with no entry is
  /// clear.
  private static int indexed(int index, byte[] palette, byte[] transparency) {
    if (index * 3 + 2 >= palette.length) {
      return 0;
    }
    int alpha = index < transparency.length ? transparency[index] & 0xFF : 255;
    return argb(
        alpha,
        palette[index * 3] & 0xFF,
        palette[index * 3 + 1] & 0xFF,
        palette[index * 3 + 2] & 0xFF);
  }

  /// A color pixel, clear when `tRNS` names its three values.
  private static int rgb(RgbSamples samples, byte[] transparency) {
    return argb(
        rgbKeyed(samples, transparency) ? 0 : OPAQUE,
        narrow(samples.red(), samples.depth()),
        narrow(samples.green(), samples.depth()),
        narrow(samples.blue(), samples.depth()));
  }

  /// Whether `tRNS` names these three color values, at the image's depth.
  private static boolean rgbKeyed(RgbSamples samples, byte[] transparency) {
    return transparency.length >= 6
        && samples.red() == key(transparency, 0)
        && samples.green() == key(transparency, 2)
        && samples.blue() == key(transparency, 4);
  }

  private static int argb(int alpha, int gray) {
    return argb(alpha, gray, gray, gray);
  }

  private static int argb(int alpha, int red, int green, int blue) {
    return (alpha << 24) | (red << 16) | (green << 8) | blue;
  }

  /// A 16-bit sample cut to its high byte; an 8-bit sample is as it is.
  private static int narrow(int sample, int depth) {
    return depth == 16 ? sample >> 8 : sample;
  }

  /// The two-byte value of the `tRNS` chunk at an offset, which is a sample at the image's depth.
  private static int key(byte[] transparency, int at) {
    return ((transparency[at] & 0xFF) << 8) | (transparency[at + 1] & 0xFF);
  }

  /// The sample at an index in a row of the unfiltered rows, whatever its bit depth.
  private static int sample(byte[] rows, int row, int index, int depth) {
    if (depth == 8) {
      return rows[row + index] & 0xFF;
    }
    if (depth == 16) {
      return ((rows[row + 2 * index] & 0xFF) << 8) | (rows[row + 2 * index + 1] & 0xFF);
    }

    int bit = index * depth;
    int shift = 8 - depth - (bit & 7);
    return ((rows[row + (bit >> 3)] & 0xFF) >> shift) & ((1 << depth) - 1);
  }
}

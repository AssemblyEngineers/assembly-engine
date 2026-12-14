package org.assemblyengine.engine.render;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.render.raster.Png;
import org.assemblyengine.engine.render.raster.PngChunks;
import org.assemblyengine.engine.render.raster.Pose;

/// Reads an image file and refuses it exactly when it is not the PNG that [Png] writes: the chunks,
/// the header, the sizes of the `IDAT` chunks, the zlib stream and its rows. It reports the first
/// rule the file breaks, in that order.
final class PngFile {
  private static final int ZLIB_HEADER = 0x78da;
  private static final int ROW_SIZE = 1 + Pose.WIDTH * 3;
  private static final int ROWS_SIZE = Pose.HEIGHT * ROW_SIZE;
  private static final int HEADER_SIZE = 13;

  private PngFile() {}

  /// Reads a file's bytes into the 900 rows of its image, each the filter type byte 0 and then its
  /// 1600 pixels as red, green and blue.
  static Reading<byte[]> read(byte[] file) {
    try {
      List<PngChunks.Chunk> chunks = chunks(file);
      header(chunks.getFirst().data());

      List<byte[]> data =
          chunks.subList(1, chunks.size() - 1).stream().map(PngChunks.Chunk::data).toList();
      sizes(data);

      return new Reading.Accepted<>(rows(data));
    } catch (Abort e) {
      return new Reading.Refused<>(e.refusal());
    }
  }

  /// The chunks of a file: the signature, then each chunk with its CRC, in the order IHDR, one or
  /// more IDAT and IEND, and nothing after IEND.
  private static List<PngChunks.Chunk> chunks(byte[] file) {
    if (!Png.hasSignature(file)) {
      throw broken("the file does not start with the PNG signature");
    }

    var chunks = new ArrayList<PngChunks.Chunk>();
    int at = Png.SIGNATURE_SIZE;

    while (at < file.length) {
      switch (PngChunks.at(file, at, PngChunks.CrcCheck.CHECKED)) {
        case PngChunks.Chunk chunk -> {
          chunks.add(chunk);
          at += chunk.size();
        }
        case PngChunks.Broken failed -> throw broken(failed.reason());
      }
    }

    order(chunks);
    return chunks;
  }

  /// Checks the chunks come in the order IHDR, one or more IDAT and IEND.
  private static void order(List<PngChunks.Chunk> chunks) {
    boolean framed =
        chunks.size() >= 3
            && chunks.getFirst().type().equals("IHDR")
            && chunks.getLast().type().equals("IEND")
            && chunks.getLast().data().length == 0;
    boolean allData =
        framed
            && chunks.subList(1, chunks.size() - 1).stream().allMatch(c -> c.type().equals("IDAT"));

    if (!allData) {
      throw broken("the chunks are not IHDR, one or more IDAT and IEND");
    }
  }

  /// Checks 1600 by 900, 8 bits, color type 2, and method 0 for compression, filter and interlace.
  private static void header(byte[] data) {
    var header = ByteBuffer.wrap(data);
    boolean fixed =
        data.length == HEADER_SIZE
            && header.getInt() == Pose.WIDTH
            && header.getInt() == Pose.HEIGHT
            && header.get() == 8
            && header.get() == 2
            && header.get() == 0
            && header.get() == 0
            && header.get() == 0;

    if (!fixed) {
      throw broken("IHDR is not 1600 by 900, 8 bits, color type 2, no interlace");
    }
  }

  /// Checks that each IDAT but the last holds 65,536 bytes, and the last from 1 to 65,536.
  private static void sizes(List<byte[]> data) {
    for (int i = 0; i < data.size(); i++) {
      int size = data.get(i).length;
      boolean last = i == data.size() - 1;
      if (last ? size < 1 || size > Png.IDAT_SIZE : size != Png.IDAT_SIZE) {
        throw broken("an IDAT chunk holds " + size + " bytes");
      }
    }
  }

  /// The rows of an image: the data of the IDAT chunks is one zlib stream with the header 78 da and
  /// nothing after it that decompresses to 900 rows of filter type 0.
  private static byte[] rows(List<byte[]> data) {
    var stream = new ByteArrayOutputStream();
    data.forEach(stream::writeBytes);
    byte[] zlib = stream.toByteArray();

    if (zlib.length < 2 || (((zlib[0] & 0xFF) << 8) | (zlib[1] & 0xFF)) != ZLIB_HEADER) {
      throw broken("the zlib header is not 78 da");
    }

    return inflate(zlib);
  }

  /// Inflates a zlib stream into the rows it must hold. The buffer has room for one byte more than
  /// the rows, so a stream with more than 900 rows is told from one with exactly that many.
  private static byte[] inflate(byte[] zlib) {
    try (var inflater = new Inflater()) {
      inflater.setInput(zlib);
      byte[] rows = new byte[ROWS_SIZE + 1];
      int total = 0;

      while (!inflater.finished() && total < rows.length) {
        int n = inflater.inflate(rows, total, rows.length - total);
        if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
          throw broken("the zlib stream is cut short");
        }
        total += n;
      }

      if (!inflater.finished() || total != ROWS_SIZE) {
        throw broken("the stream does not decompress to 900 rows");
      }
      if (inflater.getRemaining() > 0) {
        throw broken("bytes follow the zlib stream");
      }

      return filtered(rows);
    } catch (DataFormatException _) {
      throw broken("the zlib stream is corrupt");
    }
  }

  /// The rows with their room for one more byte taken off, once every filter type byte is 0.
  private static byte[] filtered(byte[] rows) {
    for (int row = 0; row < Pose.HEIGHT; row++) {
      if (rows[row * ROW_SIZE] != 0) {
        throw broken("row " + row + " has a filter type other than 0");
      }
    }

    return Arrays.copyOf(rows, ROWS_SIZE);
  }

  private static Abort broken(String reason) {
    return new Abort(new Refusal(Cause.INCONSISTENT, reason));
  }
}

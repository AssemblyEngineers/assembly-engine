package org.assemblyengine.engine.render.scene;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.OptionalInt;
import java.util.function.IntUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.render.asset.SceneQuad;

/// The canonical JSON of a scene tile file: the quads of a tile in its six arrays, beside the
/// tile's archive, detail, layer, coordinates, textures and count of unknown cells. The members are
/// written in code point order of their names, as canonical JSON orders them, so a file starts with
/// its `assets`, `count`, `detail` and `layer`, and [#count] reads the count back from them without
/// reading the rest.
final class TileFile {
  /// The most bytes [#count] reads: the start of a file through its `layer`, which with a
  /// fingerprint as `assets`, a count of seven digits and the layer `design` is 127 bytes.
  static final int START = 128;

  // The units of a block along each axis.
  private static final int UNIT = 64;
  // The characters of numbers gathered before they are written.
  private static final int PIECE = 1 << 16;
  private static final Pattern COUNT =
      Pattern.compile(
          "\\{\"assets\":(?:null|\"sha256:[0-9a-f]{64}\"),\"count\":(0|[1-9][0-9]{0,6}),"
              + "\"detail\":[01],\"layer\":\"(?:design|world)\"");

  /// What a tile file says about itself besides its quads.
  ///
  /// @param assets the canonical JSON text of the archive's fingerprint, or `null`
  /// @param detail 0 or 1
  /// @param layer `world` or `design`
  /// @param unknown the count of cells of the tile's columns with no content
  record Header(String assets, int detail, String layer, int tx, int tz, long unknown) {}

  private TileFile() {}

  /// Writes the file of a tile's quads: the members before `quads`, the quads, and the members
  /// after them.
  static void write(OutputStream out, Header header, TileQuads.Built quads) throws IOException {
    var text = new Text(out);
    text.append("{\"assets\":" + header.assets());
    text.append(",\"count\":" + quads.count() + ",\"detail\":" + header.detail());
    text.append(",\"layer\":" + string(header.layer()) + ",\"quads\":");

    quads(text, quads);

    text.append(",\"textures\":[" + strings(quads.textures()) + "]");
    text.append(",\"tx\":" + header.tx() + ",\"tz\":" + header.tz());
    text.append(",\"unit\":" + UNIT + ",\"unknown\":" + header.unknown() + "}");
  }

  /// Writes the object of the six arrays of the quads.
  private static void quads(Text text, TileQuads.Built quads) throws IOException {
    text.append("{\"marks\":");
    text.ints(quads.count(), quads::mark);
    text.append(",\"shades\":");
    text.ints(quads.count(), quads::shade);
    text.append(",\"textures\":");
    text.ints(quads.count(), quads::texture);
    text.append(",\"tints\":");
    text.ints(quads.count(), quads::tint);
    text.append(",\"translucent\":");
    text.ints(quads.count(), quads::translucent);

    text.append(",\"vertices\":");
    text.ints(
        quads.count() * SceneQuad.NUMBERS,
        i -> quads.vertex(i / SceneQuad.NUMBERS, i % SceneQuad.NUMBERS));
    text.append("}");
  }

  /// The count of quads a tile file holds, read from the first bytes of the file, or nothing when
  /// they do not start a tile with a count of at most the most quads a tile holds.
  static OptionalInt count(byte[] start) {
    Matcher matched = COUNT.matcher(new String(start, StandardCharsets.UTF_8));
    if (!matched.lookingAt()) {
      return OptionalInt.empty();
    }

    int count = Integer.parseInt(matched.group(1));
    return count <= SceneTiles.MOST_QUADS ? OptionalInt.of(count) : OptionalInt.empty();
  }

  /// The texts as the elements of a JSON array, each in canonical JSON.
  private static String strings(List<String> texts) {
    var joined = new StringBuilder();
    for (String text : texts) {
      joined.append(joined.isEmpty() ? "" : ",").append(string(text));
    }

    return joined.toString();
  }

  private static String string(String value) {
    return new String(CanonicalJson.write(new JsonString(value)), StandardCharsets.UTF_8);
  }

  /// The text of a file, written to its stream as UTF-8 as it is made.
  private static final class Text {
    private final OutputStream out;

    Text(OutputStream out) {
      this.out = out;
    }

    void append(String text) throws IOException {
      out.write(text.getBytes(StandardCharsets.UTF_8));
    }

    /// Writes an array of whole numbers, the values of `at` from 0 to `count - 1`.
    void ints(int count, IntUnaryOperator at) throws IOException {
      var line = new StringBuilder("[");
      for (int i = 0; i < count; i++) {
        line.append(i == 0 ? "" : ",").append(at.applyAsInt(i));
        // Written in pieces, so the text of a tile's numbers is never held whole.
        if (line.length() > PIECE) {
          append(line.toString());
          line.setLength(0);
        }
      }

      append(line.append(']').toString());
    }
  }
}

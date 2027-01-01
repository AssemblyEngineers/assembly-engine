package org.assemblyengine.engine.render.scene;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.editor.DesignCells.Region;
import org.assemblyengine.engine.render.asset.SceneQuad;

/// Check the entire scene file before undo can discard it. A tile's name hashes its request key,
/// while a cells file's name hashes its bytes. Neither name alone proves the file type.
public final class SceneCache {
  private static final Pattern FILE =
      Pattern.compile("\\.ae-world/scene/(tiles|cells)/([0-9a-f]{64})\\.json");
  private final CanonicalStream input;
  private final BitSet textures = new BitSet();
  private long nextX;
  private long lastY = Long.MIN_VALUE;
  private long lastZ;

  private SceneCache(CanonicalStream input) {
    this.input = input;
  }

  /// Match the bytes actually validated to the inventory that will be quarantined.
  public static boolean valid(Path root, String path, long size, Fingerprint fingerprint)
      throws IOException {
    var name = FILE.matcher(path);
    if (!name.matches() || size >= Integer.MAX_VALUE) return false;
    boolean cells = name.group(1).equals("cells");
    if (cells && !name.group(2).equals(fingerprint.digits())) return false;
    try (var file = Files.newInputStream(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
      byte[] bytes = file.readNBytes((int) size);
      if (bytes.length != size || file.read() != -1 || !Fingerprint.of(bytes).equals(fingerprint))
        return false;
      return read(bytes, name.group(1)).isPresent();
    }
  }

  /// Require a complete file, with no extra members or trailing bytes.
  private static Optional<SceneCache> read(byte[] bytes, String folder) {
    try {
      var reader = new SceneCache(CanonicalJson.stream(bytes));
      if (reader.input.next() == Token.START_OBJECT
          && (folder.equals("cells") ? reader.cells() : reader.tile())
          && reader.input.next() == Token.END_OBJECT
          && reader.input.next() == Token.END) return Optional.of(reader);
      return Optional.empty();
    } catch (NotCanonical _) {
      return Optional.empty();
    }
  }

  private boolean field(String key) throws NotCanonical {
    return input.next() == Token.KEY && input.string().equals(key);
  }

  /// Check the field and leave its integer available to the caller.
  private boolean number(String key, long min, long max) throws NotCanonical {
    return field(key)
        && input.next() == Token.INTEGER
        && input.integer() >= min
        && input.integer() <= max;
  }

  /// Check the header before using its count to read the quad arrays.
  private boolean tile() throws NotCanonical {
    if (!assets() || !number("count", 0, SceneTiles.MOST_QUADS)) return false;
    int count = (int) input.integer();
    if (!number("detail", 0, 1) || !field("layer") || input.next() != Token.STRING) return false;
    String layer = input.string();
    if (!layer.equals("design") && !layer.equals("world")) return false;
    return quads(count)
        && field("textures")
        && strings(SceneStore.Folder.TILES, textures.length())
        && number("tx", -468750, 468750)
        && number("tz", -468750, 468750)
        && number("unit", 64, 64)
        && number("unknown", 0, layer.equals("design") ? 0 : Long.MAX_VALUE);
  }

  /// A tile built without an asset archive records null in place of its fingerprint.
  private boolean assets() throws NotCanonical {
    if (!field("assets")) return false;
    Token assets = input.next();
    return assets == Token.NULL
        || (assets == Token.STRING && input.string().matches("sha256:[0-9a-f]{64}"));
  }

  /// Read the arrays in writer order without allocating a JSON value for each vertex.
  private boolean quads(int count) throws NotCanonical {
    if (!field("quads")
        || input.next() != Token.START_OBJECT
        || !array("marks", count, 0, 5)
        || !array("shades", count, 0, 1)
        || !array("textures", count, -1, count - 1)) return false;
    // Every name in the table must be used, so the indices form a dense range from zero.
    if (textures.cardinality() != textures.length()) return false;
    return array("tints", count, -1, 0xffffff)
        && array("translucent", count, 0, 1)
        && array("vertices", count * SceneQuad.NUMBERS, Integer.MIN_VALUE, Integer.MAX_VALUE)
        && input.next() == Token.END_OBJECT;
  }

  /// Track the distinct texture references for the table that follows the quad arrays.
  private boolean array(String key, int count, int min, int max) throws NotCanonical {
    if (!field(key) || input.next() != Token.START_ARRAY) return false;
    boolean references = key.equals("textures");
    for (int i = 0; i < count; i++) {
      if (input.next() != Token.INTEGER || input.integer() < min || input.integer() > max)
        return false;
      if (references && input.integer() >= 0) textures.set((int) input.integer());
    }
    return input.next() == Token.END_ARRAY;
  }

  /// Both the texture table and a conflict's contenders are strictly ordered.
  private boolean strings(SceneStore.Folder folder, long count) throws NotCanonical {
    boolean textures = folder == SceneStore.Folder.TILES;
    if (input.next() != Token.START_ARRAY) return false;
    String previous = "";
    long size = 0;
    Token token = input.next();
    while (token == Token.STRING) {
      String name = input.string();
      if (CodePointOrder.INSTANCE.compare(previous, name) >= 0
          || (textures && !name.matches("[^:]*:.+"))) return false;
      previous = name;
      size++;
      token = input.next();
    }
    return (textures ? size == count : size >= 2) && token == Token.END_ARRAY;
  }

  /// Use the same region bounds as the request that wrote the file.
  private boolean cells() throws NotCanonical {
    if (!field("region") || input.next() != Token.START_OBJECT) return false;
    var box = SceneParams.box(input.value()).flatMap(SceneParams.Box::region);
    if (box.isEmpty() || !field("runs") || input.next() != Token.START_ARRAY) return false;
    Token token = input.next();
    while (token == Token.START_OBJECT) {
      if (!run(box.orElseThrow())) return false;
      token = input.next();
    }
    return token == Token.END_ARRAY;
  }

  /// The first member distinguishes a conflict from a run with an owner.
  private boolean run(Region box) throws NotCanonical {
    if (input.next() != Token.KEY) return false;
    boolean conflict = input.string().equals("elements");
    boolean clear = false;
    if (conflict) {
      if (!strings(SceneStore.Folder.CELLS, 2)) return false;
    } else {
      if (!input.string().equals("block") || input.next() != Token.STRING) return false;
      clear = input.string().equals("minecraft:air");
      if (!owned()) return false;
    }
    if (!number("length", 1, box.maxX() - box.minX() + 1)) return false;
    long length = input.integer();
    String role = conflict ? "conflict" : clear ? "clear" : "write";
    if (!conflict && !owner(role)) return false;
    return role(role) && position(box, length) && input.next() == Token.END_OBJECT;
  }

  private boolean role(String expected) throws NotCanonical {
    return field("role") && input.next() == Token.STRING && input.string().equals(expected);
  }

  /// Runs are disjoint and ordered by y, z and then x.
  private boolean position(Region box, long length) throws NotCanonical {
    if (!number("x", box.minX(), box.maxX() - length + 1)) return false;
    long x = input.integer();
    if (!number("y", box.minY(), box.maxY())) return false;
    long y = input.integer();
    if (!number("z", box.minZ(), box.maxZ())) return false;
    long z = input.integer();
    if (y < lastY || (y == lastY && (z < lastZ || (z == lastZ && x < nextX)))) return false;
    lastY = y;
    lastZ = z;
    nextX = x + length;
    return true;
  }

  /// A clear has no properties.
  private boolean owner(String role) throws NotCanonical {
    return field("owner")
        && input.next() == Token.STRING
        && !input.string().isEmpty()
        && field("properties")
        && input.next() == Token.START_OBJECT
        && (role.equals("clear") ? input.next() == Token.END_OBJECT : properties());
  }

  /// Check the block identifier and both flags of an owned run.
  private boolean owned() throws NotCanonical {
    return input.string().length() <= 256
        && input.string().matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
        && field("held")
        && flag()
        && field("in_place")
        && flag();
  }

  private boolean flag() throws NotCanonical {
    Token token = input.next();
    return token == Token.TRUE || token == Token.FALSE;
  }

  /// Each property maps a name to another name.
  private boolean properties() throws NotCanonical {
    Token token = input.next();
    while (token == Token.KEY) {
      if (!input.string().matches("[a-z0-9_]{1,64}")
          || input.next() != Token.STRING
          || !input.string().matches("[a-z0-9_]{1,64}")) return false;
      token = input.next();
    }
    return token == Token.END_OBJECT;
  }
}

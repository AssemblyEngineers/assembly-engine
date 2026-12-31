package org.assemblyengine.engine.index;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.world.Coordinates;

/// The chunk of one dimension whose records a chunk file holds, and that file's path relative to
/// `index/`.
///
/// @param dimension the dimension, `<namespace>:<path>`
/// @param cx the chunk's x, the floor of a cell's x divided by 16
/// @param cz the chunk's z, the floor of a cell's z divided by 16
public record Chunk(String dimension, long cx, long cz) {
  /// The ending of a chunk file's name.
  public static final String ENDING = ".own";

  static final String CLAIMS_ENDING = ".claims.json";

  private static final Pattern PATH =
      Pattern.compile(
          "([a-z0-9_.-]+)/([a-z0-9_./-]+)/r\\.(-?[0-9]+)\\.(-?[0-9]+)/c\\.(-?[0-9]+)\\.(-?[0-9]+)"
              + Pattern.quote(ENDING));

  /// Whether a dimension can be directories of the index: its namespace is not `.` or `..`, and its
  /// path has no empty segment and no segment `.` or `..`.
  public static boolean directories(String dimension) {
    return segmentsNamed(dimension.replace(':', '/'));
  }

  /// Whether no segment of a path is empty, `.` or `..`, so it names directories under the one it
  /// is resolved against.
  private static boolean segmentsNamed(String path) {
    for (String segment : path.split("/", -1)) {
      if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
        return false;
      }
    }
    return true;
  }

  /// The chunk a cell of the dimension is in.
  public static Chunk of(String dimension, Position at) {
    return new Chunk(
        dimension,
        Math.floorDiv(at.x(), Coordinates.CHUNK_SIZE),
        Math.floorDiv(at.z(), Coordinates.CHUNK_SIZE));
  }

  /// The path of the chunk's file relative to `index/`: the dimension as directories, the region
  /// and the chunk.
  public String path() {
    int colon = dimension.indexOf(':');
    return dimension.substring(0, colon)
        + "/"
        + dimension.substring(colon + 1)
        + "/r."
        + Math.floorDiv(cx, 32)
        + "."
        + Math.floorDiv(cz, 32)
        + "/c."
        + cx
        + "."
        + cz
        + ENDING;
  }

  /// A claim companion uses the same canonical chunk coordinates, including for hidden-only cells.
  public String claimsPath() {
    String file = path();
    return file.substring(0, file.length() - ENDING.length()) + CLAIMS_ENDING;
  }

  /// Accept only a companion path that round trips through the ownership chunk grammar.
  public static Optional<Chunk> parseClaims(String path) {
    if (!path.endsWith(CLAIMS_ENDING)) return Optional.empty();
    return parse(path.substring(0, path.length() - CLAIMS_ENDING.length()) + ENDING);
  }

  /// Whether a cell is in the chunk.
  public boolean holds(Position at) {
    return Math.floorDiv(at.x(), Coordinates.CHUNK_SIZE) == cx
        && Math.floorDiv(at.z(), Coordinates.CHUNK_SIZE) == cz;
  }

  /// The chunk a path names, when it is exactly the path that chunk's file has: the integers in
  /// their shortest form and the region that of the chunk. The directories above the region are the
  /// dimension, read from the path's end. A path with a segment `.` or `..` names no chunk, since
  /// it would lead out of the directory it names.
  public static Optional<Chunk> parse(String path) {
    Matcher matcher = PATH.matcher(path);
    if (!matcher.matches() || !segmentsNamed(path)) {
      return Optional.empty();
    }

    try {
      var chunk =
          new Chunk(
              matcher.group(1) + ":" + matcher.group(2),
              Long.parseLong(matcher.group(5)),
              Long.parseLong(matcher.group(6)));
      return chunk.path().equals(path) ? Optional.of(chunk) : Optional.empty();
    } catch (NumberFormatException _) {
      return Optional.empty();
    }
  }
}

package org.assemblyengine.engine.store;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Snapshot;

/// The journal of a tiled fetch in `.ae/fetches/`: the request's dimension and boxes, and the tiles
/// stored so far. Reading it is all that can be said of a journal here: it is canonical JSON that
/// matches `schemas/fetch-journal.schema.json`.
final class FetchJournal {
  /// The directory journals are written in, relative to the site directory.
  static final String DIRECTORY = ".ae/fetches";

  private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
  private static final List<String> MEMBERS = List.of("dimension", "stored", "tiles");
  private static final List<String> TILE_MEMBERS = List.of("box", "digest");

  private FetchJournal() {}

  /// A tile the journal lists as stored: its box and the digest of its stored snapshot.
  record Stored(Snapshot.Area box, String digest) {}

  /// A journal whose members the schema accepts.
  ///
  /// @param dimension the request's dimension
  /// @param tiles the boxes of the request, in the order the journal lists them
  /// @param stored the tiles stored so far, in the order the journal lists them
  record Journal(String dimension, List<Snapshot.Area> tiles, List<Stored> stored) {}

  /// Reads the bytes of a journal, or nothing when they are not canonical JSON that matches the
  /// schema.
  static Optional<Journal> read(byte[] bytes) {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)) {
      return Optional.empty();
    }
    return members(accepted.value());
  }

  /// Reads the members the schema gives a journal, or nothing when the value does not match.
  private static Optional<Journal> members(JsonValue value) {
    try {
      Tree root = Tree.of(value, Cause.INVALID_MEMBERS, "");
      root.object(MEMBERS, List.of());
      String dimension = root.member("dimension").resourceId();
      List<Snapshot.Area> tiles =
          root.member("tiles").array(1).stream().map(SnapshotFile::area).toList();
      List<Stored> stored = root.member("stored").array().stream().map(FetchJournal::tile).toList();

      return Optional.of(new Journal(dimension, tiles, stored));
    } catch (Abort refused) {
      return Optional.empty();
    }
  }

  /// One tile of the stored list: its box and its digest.
  private static Stored tile(Tree tile) {
    tile.object(TILE_MEMBERS, List.of());
    Snapshot.Area box = SnapshotFile.area(tile.member("box"));
    String digest = tile.member("digest").string(DIGEST, "must be 64 lowercase hexadecimal digits");

    return new Stored(box, digest);
  }

  /// The path of the journal of a request, relative to the site directory.
  static String path(String requestDigest) {
    return DIRECTORY + "/" + requestDigest + ".json";
  }

  /// The bytes of a journal as canonical JSON.
  static byte[] write(Journal journal) {
    var tiles = new ArrayList<JsonValue>();
    for (Snapshot.Area box : journal.tiles()) {
      tiles.add(RegionTiles.box(box));
    }

    var stored = new ArrayList<JsonValue>();
    for (Stored tile : journal.stored()) {
      stored.add(
          new JsonObject(
              Map.of("box", RegionTiles.box(tile.box()), "digest", new JsonString(tile.digest()))));
    }

    return CanonicalJson.write(
        new JsonObject(
            Map.of(
                "dimension", new JsonString(journal.dimension()),
                "stored", new JsonArray(stored),
                "tiles", new JsonArray(tiles))));
  }
}

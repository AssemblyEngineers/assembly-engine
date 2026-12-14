package org.assemblyengine.engine.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.sync.protocol.Snapshot;

/// Stores tiled snapshots in a site for tests, as a tiled fetch would leave them: each tile in
/// `.ae/snapshots/` under its digest, and a manifest in `.ae/manifests/` that lists them.
public final class TestManifests {
  private TestManifests() {}

  /// Stores the tiles and a manifest of them, in the order given, with the header of the first tile
  /// and the least tick of all, and returns the manifest's digest.
  public static String store(Path site, List<Snapshot> tiles) throws IOException {
    long least = tiles.stream().mapToLong(Snapshot::tick).min().orElseThrow();
    return store(site, tiles, tiles.getFirst().height(), least);
  }

  /// Stores the tiles and a manifest of them, in the order given, with the dimension and `min_y` of
  /// the first tile and the height and tick given, which may break the manifest's schema.
  public static String store(Path site, List<Snapshot> tiles, long height, long tick)
      throws IOException {
    var listed = new ArrayList<JsonValue>();
    for (Snapshot tile : tiles) {
      byte[] bytes = tile.toBytes();
      String digest = StoreReader.digest(bytes);
      write(site, StoredKind.SNAPSHOT.path(digest), bytes);
      listed.add(new JsonObject(Map.of("box", box(tile.box()), "digest", new JsonString(digest))));
    }

    Snapshot first = tiles.getFirst();
    byte[] manifest =
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "dimension", new JsonString(first.dimension()),
                    "height", new JsonInteger(height),
                    "min_y", new JsonInteger(first.minY()),
                    "tick", new JsonInteger(tick),
                    "tiles", new JsonArray(listed))));
    String digest = StoreReader.digest(manifest);
    write(site, ".ae/manifests/" + digest + ".json", manifest);
    return digest;
  }

  private static JsonValue box(Snapshot.Area box) {
    return new JsonObject(
        Map.of(
            "count_x", new JsonInteger(box.countX()),
            "count_z", new JsonInteger(box.countZ()),
            "cx", new JsonInteger(box.cx()),
            "cz", new JsonInteger(box.cz())));
  }

  private static void write(Path site, String path, byte[] bytes) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
  }
}

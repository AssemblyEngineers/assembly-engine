package org.assemblyengine.engine.assetbuild;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// The manifest of an archive, `assembly-assets.json`: the game version and, for each source in the
/// order of merging, its kind, its file name and how many entries of the archive it supplied. It
/// holds no path, time or digest of a source, so the same sources under the same file names give
/// the same bytes on any machine.
final class Manifest {
  /// The name of the manifest in the archive.
  static final String NAME = "assembly-assets.json";

  private Manifest() {}

  /// The canonical JSON bytes of the manifest of the merge.
  static byte[] of(String game, List<ReadSource> sources, Merged merged) {
    var listed = new ArrayList<JsonValue>();
    for (ReadSource source : sources) {
      listed.add(
          new JsonObject(
              Map.of(
                  "kind", new JsonString(source.kind().text()),
                  "name", new JsonString(source.label()),
                  "supplied", new JsonInteger(supplied(source, merged)))));
    }
    return CanonicalJson.write(
        new JsonObject(Map.of("game", new JsonString(game), "sources", new JsonArray(listed))));
  }

  // The entries of the archive that this source gave, not those a higher source replaced.
  private static long supplied(ReadSource source, Merged merged) {
    return source.entries().keySet().stream().filter(name -> merged.keeps(source, name)).count();
  }
}

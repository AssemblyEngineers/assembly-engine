package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.RecipeJson.array;
import static org.assemblyengine.engine.plan.cells.RecipeJson.string;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;

/// A head is a projection of one checked change. Its two path lists can overlap.
record HistoryHead(
    String world,
    String id,
    Kind kind,
    String dimension,
    boolean complete,
    List<String> chunks,
    List<String> dependencies,
    Fingerprint body,
    Optional<Fingerprint> claims,
    Optional<Fingerprint> request) {
  /// The record whose checked projection supplies the body fingerprint.
  enum Kind {
    APPLY("apply"),
    ROLLBACK("rollback"),
    ACCEPTANCE("acceptance");

    private final String text;

    Kind(String text) {
      this.text = text;
    }
  }

  HistoryHead {
    chunks = List.copyOf(chunks);
    dependencies = List.copyOf(dependencies);
  }

  String path() {
    return "heads/" + id + ".json";
  }

  /// The exact bytes both the manifest and the pending decision fingerprint.
  byte[] bytes() {
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("format", new JsonInteger(2));
    fields.put("world", string(world));
    fields.put("id", string(id));
    fields.put("kind", string(kind.text));
    fields.put("dimension", string(dimension));
    fields.put("complete", complete ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    fields.put("chunks", array(chunks, RecipeJson::string));
    fields.put("dependencies", array(dependencies, RecipeJson::string));
    fields.put("body", string(body.text()));
    fields.put(
        "claims", claims.<JsonValue>map(value -> string(value.text())).orElse(JsonNull.NULL));
    fields.put(
        "request", request.<JsonValue>map(value -> string(value.text())).orElse(JsonNull.NULL));
    return CanonicalJson.write(new JsonObject(fields));
  }

  Fingerprint fingerprint() {
    return Fingerprint.of(bytes());
  }

  IndexManifest.Head pair() {
    return new IndexManifest.Head(id, fingerprint());
  }

  /// Compare the whole canonical payload to independently derived bytes. Even a matching manifest
  /// digest cannot authorize a different projection or a noncanonical spelling.
  void verify(byte[] stored, Fingerprint listed) throws Refusal {
    if (!Arrays.equals(stored, bytes()) || !Fingerprint.of(stored).equals(listed)) {
      throw ClaimHistory.refusal(path(), "history head differs from checked evidence");
    }
  }
}

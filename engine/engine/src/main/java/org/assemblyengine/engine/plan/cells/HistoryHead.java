package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.RecipeJson.array;
import static org.assemblyengine.engine.plan.cells.RecipeJson.string;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexManifest.Predecessor;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;

/// A head is a projection of one checked change. Its two path lists can overlap.
record HistoryHead(
    String world,
    String id,
    Kind kind,
    String dimension,
    boolean complete,
    List<String> chunks,
    List<String> dependencies,
    Map<String, Predecessor> previous,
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
    previous = Map.copyOf(previous);
  }

  /// The projection supplies the keys. Only the checked prefix can supply their values.
  HistoryHead linked(Map<String, IndexManifest.Head> last) {
    var links = new LinkedHashMap<String, Predecessor>();
    for (var path : previous.keySet()) links.put(path, Predecessor.of(last.get(path)));
    return withPrevious(links);
  }

  /// Selection checks the whole chain first, then the projections of the selected bodies.
  boolean matchesProjection(HistoryHead projection) {
    return previous.keySet().equals(projection.previous.keySet())
        && equals(projection.withPrevious(previous));
  }

  /// Preserve the independently projected members when attaching checked links.
  private HistoryHead withPrevious(Map<String, Predecessor> links) {
    return new HistoryHead(
        world, id, kind, dimension, complete, chunks, dependencies, links, body, claims, request);
  }

  /// Advance only after capturing every predecessor and fingerprinting the complete head.
  void advance(Map<String, IndexManifest.Head> last, IndexManifest.Head pair) {
    for (var path : previous.keySet()) last.put(path, pair);
  }

  String path() {
    return "heads/" + id + ".json";
  }

  /// Each checked list is already sorted by code point, including paths for retired chunks.
  boolean hasChunk(String path) {
    return Collections.binarySearch(chunks, path, CodePointOrder.INSTANCE) >= 0;
  }

  /// Check a declared support without scanning the entire dependency list for each position.
  boolean hasDependency(String path) {
    return Collections.binarySearch(dependencies, path, CodePointOrder.INSTANCE) >= 0;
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
    var links = new LinkedHashMap<String, JsonValue>();
    previous.forEach((path, predecessor) -> links.put(path, predecessor.json()));
    fields.put("previous", new JsonObject(links));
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

  /// The ordered manifest supplies the expected identity, never the file's own id.
  static HistoryHead parse(String path, byte[] bytes, String world, String id, Kind kind)
      throws Refusal {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted(var value)))
      throw ClaimHistory.refusal(path, "noncanonical history head");
    try {
      var root =
          Tree.of(value, Cause.INVALID_MEMBERS, path)
              .object(
                  List.of(
                      "format",
                      "world",
                      "id",
                      "kind",
                      "dimension",
                      "complete",
                      "chunks",
                      "dependencies",
                      "previous",
                      "body",
                      "claims",
                      "request"),
                  List.of());
      if (root.member("format").integer() != 2
          || !world.equals(root.member("world").string())
          || !id.equals(root.member("id").string())
          || !kind.text.equals(root.member("kind").string()))
        throw root.mismatch("does not identify the expected history change");
      var dimension = root.member("dimension").resourceId();
      if (!Chunk.directories(dimension)) throw root.mismatch("has an unsafe dimension");
      var head =
          new HistoryHead(
              world,
              id,
              kind,
              dimension,
              root.member("complete").bool(),
              paths(root.member("chunks"), dimension),
              paths(root.member("dependencies"), dimension),
              IndexManifest.Head.previous(root.member("previous")),
              new Fingerprint(root.member("body").string()),
              optional(root.member("claims")),
              optional(root.member("request")));
      if (!Arrays.equals(bytes, head.bytes())) throw root.mismatch("is not canonical");
      return head;
    } catch (Abort | IllegalArgumentException e) {
      throw ClaimHistory.refusal(path, String.valueOf(e.getMessage()));
    }
  }

  private static Optional<Fingerprint> optional(Tree node) {
    return node.value() instanceof JsonNull
        ? Optional.empty()
        : Optional.of(new Fingerprint(node.string()));
  }

  /// Every path must use the canonical numerical spelling in the recorded dimension.
  private static List<String> paths(Tree node, String dimension) {
    var paths = node.array().stream().map(Tree::string).toList();
    String previous = "";
    for (var path : paths) {
      var chunk = Chunk.parse(path).orElseThrow(() -> node.mismatch("has an invalid chunk path"));
      if (!chunk.dimension().equals(dimension)
          || CodePointOrder.INSTANCE.compare(previous, path) >= 0)
        throw node.mismatch("must list distinct chunks of this dimension in code point order");
      previous = path;
    }
    return paths;
  }

  /// Compare the whole canonical payload to independently derived bytes. Even a matching manifest
  /// digest cannot authorize a different projection or a noncanonical spelling.
  void verify(byte[] stored, Fingerprint listed) throws Refusal {
    if (!Arrays.equals(stored, bytes()) || !Fingerprint.of(stored).equals(listed)) {
      throw ClaimHistory.refusal(path(), "history head differs from checked evidence");
    }
  }
}

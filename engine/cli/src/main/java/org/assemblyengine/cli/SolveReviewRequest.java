package org.assemblyengine.cli;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;

/// The complete results and current buffers of a host holding the acceptance exclusion.
record SolveReviewRequest(List<JsonObject> offers, Map<String, ToolText.Current> open) {
  /// The engine receives one immutable view of the caller's request.
  SolveReviewRequest {
    offers = List.copyOf(offers);
    open = Map.copyOf(open);
  }

  /// Reads exactly one JSON document. The job's edit and the evidence it names are checked
  /// separately, so an empty result or a missing buffer map cannot imply an approval.
  static SolveReviewRequest read(Path site, InputStream input) throws IOException {
    return read(new Engine(site), input);
  }

  /// Validate buffer identities with the same engine that checks the proposal.
  static SolveReviewRequest read(Engine engine, InputStream input) throws IOException {
    if (!(CanonicalJson.readValue(input.readAllBytes()) instanceof ReadResult.Accepted parsed)
        || !(parsed.value() instanceof JsonObject object)
        || !object.members().keySet().equals(Set.of("offers", "open"))
        || !(object.members().get("offers") instanceof JsonArray offers)
        || offers.elements().isEmpty()
        || !(object.members().get("open") instanceof JsonObject open)) {
      throw new IllegalArgumentException("expected one guarded review and the open documents");
    }
    var results = new ArrayList<JsonObject>();
    for (var value : offers.elements()) {
      if (!(value instanceof JsonObject result)) {
        throw new IllegalArgumentException("expected a complete result for each job");
      }
      results.add(result);
    }
    return new SolveReviewRequest(results, buffers(engine, open));
  }

  /// Uses the editor's path and spelling rules, including for an open file absent on disk.
  private static Map<String, ToolText.Current> buffers(Engine engine, JsonObject open)
      throws IOException {
    var root = engine.root().toAbsolutePath().normalize();
    var buffers = new LinkedHashMap<String, ToolText.Current>();
    for (var entry : open.members().entrySet()) {
      String path = entry.getKey();
      var absolute = root.resolve(path);
      if (Path.of(path).isAbsolute()
          || !absolute.normalize().startsWith(root)
          || !(engine.editorDocumentPath(absolute).filter(path::equals).isPresent()
              || engine.editorKitPath(absolute).filter(path::equals).isPresent())) {
        throw new IllegalArgumentException("invalid open document path " + path);
      }
      if (!(entry.getValue() instanceof JsonObject document)
          || !document.members().keySet().equals(Set.of("text", "version"))
          || !(document.members().get("version") instanceof JsonInteger version)
          || version.value() < Integer.MIN_VALUE
          || version.value() > Integer.MAX_VALUE
          || !(document.members().get("text") instanceof JsonString text)) {
        throw new IllegalArgumentException("invalid open document " + path);
      }
      var source = new EditorResult.Source(text.value().getBytes(StandardCharsets.UTF_8));
      buffers.put(path, new ToolText.Current(source, version));
    }
    return buffers;
  }
}

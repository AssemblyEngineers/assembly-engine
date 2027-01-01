package org.assemblyengine.lsp;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.TokenRanges;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.lsp.SourcePositions.Position;

/// Converts the finding places of one editor result to protocol ranges. A file is decoded, indexed
/// and scanned for its tokens at its first finding only, since a file can have a finding on every
/// line and a request's findings are converted on the thread that reads the next message.
final class DiagnosticRanges {
  private final EditorResult result;
  private final Encoding encoding;
  private final Function<String, TokenRanges> scan;
  private final Map<String, Indexed> files = new LinkedHashMap<>();

  /// @param scan gives the tokens of a captured source of the result, by its path
  DiagnosticRanges(EditorResult result, Encoding encoding, Function<String, TokenRanges> scan) {
    this.result = result;
    this.encoding = encoding;
    this.scan = scan;
  }

  /// Use the same primary range as the published diagnostic for a standalone kit request.
  JsonObject range(Explanation explanation) {
    if (explanation.primary().isEmpty()) {
      return range((Place.Position) explanation.finding().place());
    }
    var mark = explanation.primary().orElseThrow().range();
    var file = files.computeIfAbsent(mark.path(), this::index);
    return EditorProjection.range(file.positions(), mark);
  }

  /// The range from a finding's place to the end of the token there, or an empty range where no
  /// token is.
  JsonObject range(Place.Position place) {
    Indexed file = files.computeIfAbsent(place.path(), this::index);
    SourcePositions positions = file.positions();
    int offset = positions.engineOffset(place).orElseThrow();
    Position start = positions.atOffset(offset).orElseThrow();
    int endOffset =
        file.tokens()
            .containing(positions.codePointAtOffset(offset))
            .map(token -> positions.offsetOfCodePoint(token.end()))
            .orElse(offset);
    Position end = positions.atOffset(endOffset).orElseThrow();
    return new JsonObject(
        Map.of("start", EditorWorkspace.position(start), "end", EditorWorkspace.position(end)));
  }

  /// Decodes, indexes and scans one file of the result.
  private Indexed index(String path) {
    EditorResult.Source captured =
        result
            .placed(path)
            .orElseThrow(
                () -> new IllegalStateException("finding has no captured source: " + path));
    String source = new String(captured.bytes(), StandardCharsets.UTF_8);
    return new Indexed(new SourcePositions(source, encoding), scan.apply(path));
  }

  /// What the ranges of one file's findings are read from.
  private record Indexed(SourcePositions positions, TokenRanges tokens) {}
}

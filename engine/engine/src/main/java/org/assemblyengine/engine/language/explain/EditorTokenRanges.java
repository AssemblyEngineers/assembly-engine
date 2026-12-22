package org.assemblyengine.engine.language.explain;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.TokenRanges;

/// Finds lexical ranges in one captured editor source.
public final class EditorTokenRanges {
  private EditorTokenRanges() {}

  /// Scans a captured source for the range of each of its tokens, which are none when the compile
  /// captured no such source.
  public static TokenRanges of(EditorResult result, String path) {
    Optional<EditorResult.Source> source = result.placed(path);
    if (source.isEmpty()) return new TokenRanges(List.of());

    // A kit has the grammar of a design, so its tokens are the same.
    return new TokenRanges(
        EditorSyntax.read(path, source.orElseThrow().bytes()).tokens().stream()
            .map(token -> new EditorQuery.Range(path, token.start(), token.end()))
            .toList());
  }
}

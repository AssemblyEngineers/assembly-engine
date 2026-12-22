package org.assemblyengine.engine.language.explain;

import java.util.Optional;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.syntax.Tokens.Token;

/// Finds lexical ranges in one captured editor source.
public final class EditorTokenRanges {
  private EditorTokenRanges() {}

  /// Returns the token containing a code-point offset, or empty when none contains it.
  public static Optional<EditorQuery.Range> containing(
      EditorResult result, String path, int offset) {
    Optional<EditorResult.Source> source = result.placed(path);
    if (source.isEmpty()) return Optional.empty();
    // A kit has the grammar of a design, so its tokens are the same.
    Document document = EditorSyntax.read(path, source.orElseThrow().bytes());
    return document.tokens().stream()
        .filter(token -> token.start() <= offset && offset < token.end())
        .findFirst()
        .map(token -> range(path, token));
  }

  private static EditorQuery.Range range(String path, Token token) {
    return new EditorQuery.Range(path, token.start(), token.end());
  }
}

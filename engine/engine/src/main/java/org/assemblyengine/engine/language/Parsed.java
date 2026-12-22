package org.assemblyengine.engine.language;

import java.util.List;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax;

/// A source file that passed the syntax stage.
public record Parsed(SourceText source, Syntax.FileTree tree) {
  /// The blocks of the file, without its comments.
  public List<Syntax.Block> blocks() {
    return tree.items().stream()
        .filter(Syntax.Block.class::isInstance)
        .map(Syntax.Block.class::cast)
        .toList();
  }
}

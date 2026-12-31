package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.jspecify.annotations.Nullable;

/// Walks recovered headers in the same parent and row order as binding. Only declared words supply
/// fields, and a child never takes the place of a top-level declaration.
final class NestedQueries {
  private NestedQueries() {}

  /// The field supplied by a parent depends on the actual parent word.
  record Row(Block block, NestedBlock word, Optional<Name> parent, String path) {
    boolean inferred(String name) {
      return word.nameField().text().equals(name)
          || parent.map(Name::text).filter(name::equals).isPresent();
    }

    List<EditorResult.Field> fields(EditorResult.Kind kind) {
      return kind.fields().getOrDefault(word.member().text(), List.of());
    }
  }

  /// Find the enclosing declared row, including the end of an unfinished body.
  static Optional<Row> at(EditorResult.Kind kind, Block root, int offset) {
    return rows(kind, root).stream()
        .filter(row -> row.block().kind().start() <= offset)
        .filter(row ->
            offset < row.block().end() || (!row.block().complete() && offset == row.block().end()))
        .reduce((_, inner) -> inner);
  }

  /// The row names follow local element identity even when the header has a qualifier.
  static List<Row> rows(EditorResult.Kind kind, Block root) {
    if (root.children().isEmpty()) return List.of();
    var rows = new ArrayList<Row>();
    String name = root.name().spelling();
    collect(kind, root, null, name.substring(name.indexOf('.') + 1), rows);
    return rows;
  }

  /// Follow only declared edges. The editor can still read the rest of a damaged file.
  private static void collect(
      EditorResult.Kind kind,
      Block block,
      @Nullable NestedBlock parent,
      String prefix,
      List<Row> rows) {
    for (var child : block.children()) {
      for (var word : kind.nestedBlocks()) {
        if (!word.word().text().equals(child.kind().spelling())) continue;
        if (parent == null ? !word.root() : !word.parents().containsKey(parent.word())) continue;
        String path = prefix + "_" + child.name().spelling();
        var field =
            parent == null
                ? Optional.<Name>empty()
                : Optional.ofNullable(word.parents().get(parent.word()));
        rows.add(new Row(child, word, field, path));
        collect(kind, child, word, path, rows);
      }
    }
  }
}

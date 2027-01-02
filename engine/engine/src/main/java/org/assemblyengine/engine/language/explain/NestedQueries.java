package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.jspecify.annotations.Nullable;

/// Walks recovered headers in the same parent and row order as binding. Only declared words supply
/// fields, and a child never takes the place of a top-level declaration.
final class NestedQueries {
  private NestedQueries() {}

  /// The record declaration that supplies the fields of a standalone row template.
  record Schema(EditorResult.Kind kind, Block block, NestedBlock word) {
    List<EditorResult.Field> fields() {
      return kind.fields().getOrDefault(word.member().text(), List.of());
    }

    /// Start at the template's own row so children use the right parent word.
    List<Row> rows() {
      var rows = new ArrayList<Row>();
      rows.add(new Row(block, word, Optional.empty(), ""));
      rows.addAll(NestedQueries.rows(kind, block, word, ""));
      return rows;
    }
  }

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

  /// Cache the declared rows once per element. Siblings have disjoint ranges in source order.
  static final class Index {
    private final Map<Integer, Row> byStart = new LinkedHashMap<>();
    private final Set<String> targets = new LinkedHashSet<>();

    /// Index the declared headers by their offsets and remember which lists they supply.
    Index(List<Row> rows) {
      for (Row row : rows) {
        byStart.put(row.block().kind().start(), row);
        targets.add(row.word().member().text());
      }
    }

    boolean supplies(String name) {
      return targets.contains(name);
    }

    /// Descend only through the containing child at each depth, including an unfinished end.
    Optional<Row> at(Block root, int offset) {
      Optional<Row> found = Optional.empty();
      Block enclosing = root;
      while (true) {
        var child =
            EditorSyntax.firstPassing(
                    enclosing.children(),
                    block -> offset < block.end() || (!block.complete() && offset == block.end()))
                .filter(block -> block.kind().start() <= offset);
        if (child.isEmpty()) return found;
        var next = byStart.get(child.orElseThrow().kind().start());
        if (next == null) return found;
        found = Optional.of(next);
        enclosing = next.block();
      }
    }
  }

  /// Find the enclosing declared row, including the end of an unfinished body.
  static Optional<Row> at(EditorResult.Kind kind, Block root, int offset) {
    return enclosing(rows(kind, root), offset, block -> block.kind().start() <= offset);
  }

  /// Complete a child word in its parent. The child owns the rest of its header and body.
  static Optional<Row> completionScope(List<Row> rows, int offset) {
    return enclosing(rows, offset, block -> block.kind().end() < offset);
  }

  /// Parents precede their children, so the last containing row is the innermost one.
  private static Optional<Row> enclosing(List<Row> rows, int offset, Predicate<Block> entered) {
    return rows.stream()
        .filter(row -> entered.test(row.block()))
        .filter(row ->
            offset < row.block().end()
                || (offset == row.block().end()
                    && (!row.block().complete() || row.block().open() == row.block().end())))
        .reduce((_, inner) -> inner);
  }

  /// The row names follow local element identity even when the header has a qualifier.
  static String prefix(Block root) {
    String name = root.name().spelling();
    return root.header().definition() ? "" : name.substring(name.indexOf('.') + 1);
  }

  static List<Row> rows(EditorResult.Kind kind, Block root) {
    return rows(kind, root, null, prefix(root));
  }

  /// At a call the definition supplies children under the instance's existing path and parent.
  static List<Row> rows(
      EditorResult.Kind kind, Block root, @Nullable NestedBlock parent, String prefix) {
    if (root.children().isEmpty()) return List.of();
    var rows = new ArrayList<Row>();
    collect(kind, root, parent, prefix, rows);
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
        String path =
            prefix.isEmpty() ? child.name().spelling() : prefix + "_" + child.name().spelling();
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

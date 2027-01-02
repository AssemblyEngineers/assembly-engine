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

  // A damaged file may multiply a shared body before the binding limit can be checked.
  private static final int INSTANCE_LIMIT = 10_000;

  /// The record declaration that supplies the fields of a standalone row template.
  record Schema(EditorResult.Kind kind, Block block, NestedBlock word) {
    List<EditorResult.Field> fields() {
      return kind.fields().getOrDefault(word.member().text(), List.of());
    }

    Row root() {
      return new Row(block, word, Optional.empty(), "");
    }

    /// Start at the template's own row so children use the right parent word.
    List<Row> rows() {
      var rows = new ArrayList<Row>();
      rows.add(root());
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
        byStart.put(row.block().start(), row);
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
                .filter(block -> block.start() <= offset);
        if (child.isEmpty()) return found;
        var next = byStart.get(child.orElseThrow().at(offset).start());
        if (next == null) return found;
        found = Optional.of(next);
        enclosing = next.block();
      }
    }
  }

  /// Find the enclosing declared row, including the end of an unfinished body.
  static Optional<Row> at(EditorResult.Kind kind, Block root, int offset) {
    return enclosing(rows(kind, root.at(offset)), offset, block -> block.start() <= offset);
  }

  /// Follow the written children so a call's common header and body remain in scope between rows.
  /// Complete a child word in its parent, then select the row only inside its own range.
  static Optional<Row> completionScope(
      EditorResult.Kind kind, Block root, @Nullable NestedBlock parent, int offset) {
    Optional<Row> found = Optional.empty();
    Block enclosing = root;
    String prefix = prefix(root);
    while (true) {
      var child =
          EditorSyntax.firstPassing(enclosing.children(), block -> contains(block, offset))
              .filter(block -> block.kind().end() < offset);
      if (child.isEmpty()) return found;
      var block = child.orElseThrow().at(offset);
      if (block.row().filter(row -> offset <= row.kind().end()).isPresent()) return found;
      var word = declaredWord(kind, block, parent);
      if (word.isEmpty()) return found;
      var row = row(block, word.orElseThrow(), parent, prefix);
      found = Optional.of(row);
      enclosing = block;
      parent = row.word();
      prefix = row.path();
    }
  }

  private static boolean contains(Block block, int offset) {
    return offset < block.end()
        || (offset == block.end() && (!block.complete() || block.open() == block.end()));
  }

  /// Parents precede their children, so the last containing row is the innermost one.
  private static Optional<Row> enclosing(List<Row> rows, int offset, Predicate<Block> entered) {
    return rows.stream()
        .filter(row -> entered.test(row.block()))
        .filter(row -> contains(row.block(), offset))
        .reduce((_, inner) -> inner);
  }

  /// The row names follow local element identity even when the header has a qualifier.
  static String prefix(Block root) {
    String name = root.instanceName();
    return root.header().definition() ? "" : name.substring(name.indexOf('.') + 1);
  }

  /// Enumerate every named instance in written order for a whole-block query.
  static List<Row> rows(EditorResult.Kind kind, Block root) {
    if (root.hasRows()) {
      var rows = new ArrayList<Row>();
      for (var instance : root.instances()) {
        collect(kind, instance, null, prefix(instance), rows, Scope.EXPANDED);
      }
      return rows;
    }
    return rows(kind, root, null, prefix(root));
  }

  /// At a call the definition supplies children under the instance's existing path and parent.
  static List<Row> rows(
      EditorResult.Kind kind, Block root, @Nullable NestedBlock parent, String prefix) {
    if (root.children().isEmpty()) return List.of();
    var rows = new ArrayList<Row>();
    collect(kind, root, parent, prefix, rows, scope(root));
    return rows;
  }

  /// Limit projected copies without truncating an ordinary written list.
  private enum Scope {
    WRITTEN,
    EXPANDED
  }

  /// An instance selected from a row introduces an expansion.
  private static Scope scope(Block block) {
    return block.row().isPresent() ? Scope.EXPANDED : Scope.WRITTEN;
  }

  /// A word can introduce a row only at the root or under a declared parent.
  private static Optional<NestedBlock> declaredWord(
      EditorResult.Kind kind, Block child, @Nullable NestedBlock parent) {
    return kind.nestedBlocks().stream().filter(word -> allows(word, child, parent)).findFirst();
  }

  private static boolean allows(NestedBlock word, Block child, @Nullable NestedBlock parent) {
    return word.word().text().equals(child.kind().spelling())
        && (parent == null ? word.root() : word.parents().containsKey(parent.word()));
  }

  /// Include the enclosing path and the field implied by the parent declaration.
  private static Row row(
      Block block, NestedBlock word, @Nullable NestedBlock parent, String prefix) {
    var field =
        parent == null
            ? Optional.<Name>empty()
            : Optional.ofNullable(word.parents().get(parent.word()));
    String name = block.instanceName();
    return new Row(block, word, field, prefix.isEmpty() ? name : prefix + "_" + name);
  }

  /// Follow only declared edges. The editor can still read the rest of a damaged file.
  private static void collect(
      EditorResult.Kind kind,
      Block block,
      @Nullable NestedBlock parent,
      String prefix,
      List<Row> rows,
      Scope scope) {
    for (var child : block.children()) {
      if (scope == Scope.EXPANDED && rows.size() >= INSTANCE_LIMIT) return;
      for (var word : kind.nestedBlocks()) {
        if (!allows(word, child, parent)) continue;
        for (var instance : child.instances()) {
          var expanded = scope == Scope.EXPANDED ? scope : scope(instance);
          if (expanded == Scope.EXPANDED && rows.size() >= INSTANCE_LIMIT) return;
          var row = row(instance, word, parent, prefix);
          rows.add(row);
          collect(kind, instance, word, row.path(), rows, expanded);
        }
      }
    }
  }
}

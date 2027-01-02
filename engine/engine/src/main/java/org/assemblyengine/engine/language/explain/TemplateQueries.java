package org.assemblyengine.engine.language.explain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.language.SourceReader;
import org.assemblyengine.engine.language.explain.EditorHeaders.Parameters;
import org.assemblyengine.engine.language.explain.EditorQueries.Cursor;
import org.assemblyengine.engine.language.explain.EditorQueries.Declaration;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;

/// Resolve written headers independently of binding, which may stop at the unfinished call.
final class TemplateQueries {
  private final EditorQueries queries;
  private final Map<String, List<Declaration>> definitions;

  /// Index the written definitions by name, keeping duplicates for ambiguity checks.
  TemplateQueries(EditorQueries queries) {
    this.queries = queries;
    definitions =
        queries.documents().entrySet().stream()
            .flatMap(entry ->
                entry.getValue().blocks().stream()
                    .filter(block -> block.header().definition())
                    .map(block -> new Declaration(entry.getKey(), block)))
            .collect(
                Collectors.groupingBy(
                    definition -> definition.block().name().spelling(),
                    LinkedHashMap::new,
                    Collectors.toList()));
  }

  private boolean visible(String path, Block block, Declaration definition) {
    return queries.visible(path, definition.path())
        && block.kind().spelling().equals(definition.block().kind().spelling())
        && !definition.block().name().spelling().contains(".");
  }

  /// Resolve a call only when its visible name and kind identify one definition.
  Optional<Declaration> target(String path, Block block) {
    var name = block.header().call().flatMap(EditorHeaders.Call::name);
    if (name.isEmpty()) return Optional.empty();
    var matches =
        definitions.getOrDefault(name.orElseThrow().spelling(), List.of()).stream()
            .filter(definition -> visible(path, block, definition))
            .toList();
    return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
  }

  /// An unread declaration still reserves its name. Never recommend a spelling that depends on an
  /// unfinished declaration or a call without a unique target.
  boolean available(Declaration declaration) {
    var waiting = new ArrayDeque<Declaration>();
    var visited = new LinkedHashSet<Declaration>();
    waiting.add(declaration);
    while (!waiting.isEmpty()) {
      var current = waiting.removeFirst();
      if (!visited.add(current)) continue;
      var block = current.block();
      if (!block.complete()) return false;
      var document = Objects.requireNonNull(queries.documents().get(current.path()));
      if (!SourceReader.readableDesignBlock(document.source(), block.start(), block.end())) {
        return false;
      }
      if (block.header().call().isPresent()) {
        var base = target(current.path(), block);
        if (base.isEmpty()) return false;
        waiting.add(base.orElseThrow());
      }
      for (var child : block.children()) {
        if (child.header().call().isPresent()) waiting.add(new Declaration(current.path(), child));
      }
    }
    return true;
  }

  /// A literal list prevents further children, while a nested row only prevents a literal list.
  record Supplied(Set<String> fields, Set<String> rows) {
    Supplied {
      fields = Set.copyOf(fields);
      rows = Set.copyOf(rows);
    }
  }

  /// A base can itself be a call. Walk only the written chain and stop at a repeated site.
  Supplied supplied(String path, Block block) {
    var fields = new LinkedHashSet<String>();
    var rows = new LinkedHashSet<String>();
    var visited = new LinkedHashSet<Declaration>();
    var next = target(path, block);
    while (next.isPresent() && visited.add(next.orElseThrow())) {
      var definition = next.orElseThrow();
      var base = definition.block();
      base.members().forEach(member -> fields.add(member.name().spelling()));
      queries
          .registered(definition.path(), base)
          .ifPresent(kind ->
              NestedQueries.rows(kind, base).forEach(row -> rows.add(row.word().member().text())));
      queries
          .nestedSchema(definition.path(), base)
          .ifPresent(schema ->
              schema.rows().stream().skip(1).forEach(row -> rows.add(row.word().member().text())));
      next = target(definition.path(), base);
    }
    return new Supplied(fields, rows);
  }

  /// Complete the call target, an argument or an input default at its written location.
  void complete(
      String path,
      Block root,
      Block block,
      Cursor cursor,
      Map<String, EditorQuery.Completion> items) {
    var header = block.header();
    var call = header.call();
    if (block.row().isPresent()) {
      var parameters = block.row().orElseThrow().header().parameters();
      if (parameters.isPresent()) {
        arguments(path, root, block, parameters.orElseThrow(), cursor, items);
      }
    } else if (call.isPresent() && cursor.offset() >= call.orElseThrow().equals().end()) {
      var current = call.orElseThrow();
      if (current.arguments().isEmpty()
          || cursor.offset() < current.arguments().orElseThrow().slots().getFirst().start()) {
        if (!cursor.acceptsName() && !cursor.before("(")) return;
        String prefix = EditorQueries.prefix(cursor.document(), cursor.offset(), Tokens.Kind.NAME);
        definitions.forEach((name, sites) -> {
          if (sites.stream()
              .anyMatch(definition ->
                  visible(path, block, definition) && !definition.block().equals(root)))
            EditorQueries.add(
                items, prefix, name, EditorQuery.CompletionKind.BLOCK, block.kind().spelling());
        });
      } else {
        arguments(path, root, block, current.arguments().orElseThrow(), cursor, items);
      }
    } else if (header.definition()) {
      header
          .parameters()
          .flatMap(parameters -> parameters.at(cursor.offset()))
          .filter(slot -> slot.equals().filter(eq -> eq.end() <= cursor.offset()).isPresent())
          .flatMap(EditorHeaders.Slot::name)
          .ifPresent(name ->
              new TemplateValues(queries)
                  .offer(path, root, new Declaration(path, root), name.spelling(), cursor, items));
    }
  }

  /// Offer the remaining inputs before an equals sign and their permitted values after it.
  private void arguments(
      String path,
      Block root,
      Block block,
      Parameters arguments,
      Cursor cursor,
      Map<String, EditorQuery.Completion> items) {
    var target = target(path, block);
    if (target.isEmpty()) return;
    var definition = target.orElseThrow();
    var current = arguments.at(cursor.offset());
    if (current.isEmpty()) return;
    var slot = current.orElseThrow();
    if (slot.equals().filter(eq -> eq.end() <= cursor.offset()).isPresent()) {
      slot.name()
          .ifPresent(name ->
              new TemplateValues(queries)
                  .offer(path, root, definition, name.spelling(), cursor, items));
      return;
    }
    if (!cursor.acceptsName() && !cursor.before(")") && !cursor.before(",")) return;
    var assigned = new LinkedHashSet<String>();
    if (block.row().isPresent()) {
      block
          .header()
          .call()
          .flatMap(EditorHeaders.Call::arguments)
          .ifPresent(common -> common.names().forEach(name -> assigned.add(name.spelling())));
    }
    for (var other : arguments.slots()) {
      if (!other.equals(slot)) other.name().ifPresent(name -> assigned.add(name.spelling()));
    }
    String prefix = EditorQueries.prefix(cursor.document(), cursor.offset(), Tokens.Kind.NAME);
    for (var input : inputs(definition.block())) {
      if (!assigned.contains(input.spelling())) {
        EditorQueries.add(
            items,
            prefix,
            input.spelling(),
            EditorQuery.CompletionKind.MEMBER,
            definition.block().name().spelling());
      }
    }
  }

  static List<Token> inputs(Block block) {
    return block.header().parameters().map(Parameters::names).orElse(List.of());
  }

  /// Read each argument at its written site, without repeating a common argument for each row.
  static List<EditorHeaders.Slot> arguments(Block block) {
    var slots = new ArrayList<EditorHeaders.Slot>();
    block
        .header()
        .call()
        .flatMap(EditorHeaders.Call::arguments)
        .ifPresent(parameters -> slots.addAll(parameters.slots()));
    var rows = block.row().map(List::of).orElseGet(block::children);
    for (var child : rows) {
      if (child.header().row()) {
        child.header().parameters().ifPresent(parameters -> slots.addAll(parameters.slots()));
      }
    }
    return slots;
  }

  /// A row in an ordinary block cannot borrow the enclosing block's member vocabulary.
  static boolean inInvalidRow(Block root, int offset) {
    if (root.children().isEmpty()) return false;
    return blocks(root).stream()
        .filter(block -> block.header().definition() || block.header().call().isEmpty())
        .flatMap(block -> block.children().stream())
        .anyMatch(row ->
            row.header().row()
                && row.kind().end() < offset
                && (offset < row.end() || (!row.complete() && offset == row.end())));
  }

  /// Keep the written range, including the dollar sign for a placeholder, even without binding.
  Optional<EditorQuery.Hover> hover(String path, Token token) {
    var document = queries.documents().get(path);
    if (document == null) return Optional.empty();
    for (var root : document.blocks()) {
      if (token.start() < root.start() || token.start() >= root.end()) continue;
      for (var block : blocks(root)) {
        var header = block.header();
        if (header.definition()
            && (header.keyword().filter(token::equals).isPresent() || block.name().equals(token))) {
          return hover(
              path,
              token,
              "template " + block.kind().spelling() + " " + block.name().spelling(),
              "Defines a template for one block.");
        }
        var call = header.call().flatMap(EditorHeaders.Call::name);
        if (call.filter(token::equals).isPresent()) {
          return hover(
              path,
              token,
              block.kind().spelling() + " " + block.name().spelling() + " = " + token.spelling(),
              "Uses a template of kind `" + block.kind().spelling() + "`.");
        }
        for (var child : block.children()) {
          if (child.header().row() && (child.kind().equals(token) || child.name().equals(token))) {
            return rowHover(path, root, block, child, token);
          }
        }
      }
    }
    return selected(path, token.start())
        .filter(Selection::input)
        .flatMap(selection ->
            hover(
                path,
                token,
                token.spelling(),
                "Input of template `" + selection.definition().block().name().spelling() + "`."));
  }

  /// Explain the written name and the identity that will appear in the compiled design.
  private Optional<EditorQuery.Hover> rowHover(
      String path, Block root, Block owner, Block row, Token token) {
    String title = "each " + row.name().spelling();
    var call = owner.header().call().flatMap(EditorHeaders.Call::name);
    if (call.isEmpty() || owner.header().definition()) {
      return hover(path, token, title, "Use a named row only in a block made from a template.");
    }
    String name = owner.at(token.start()).instanceName();
    if (!owner.equals(root)) {
      name =
          queries
              .registered(path, root)
              .flatMap(kind -> NestedQueries.at(kind, root, token.start()))
              .map(NestedQueries.Row::path)
              .orElse(name);
    }
    String written = owner.kind().spelling() + " " + owner.name().spelling();
    return hover(
        path,
        token,
        title,
        "`"
            + name
            + "` is made from `"
            + written
            + "` using template `"
            + call.orElseThrow().spelling()
            + "`.");
  }

  /// Attach the template contract to the token the reader selected.
  private static Optional<EditorQuery.Hover> hover(
      String path, Token token, String title, String summary) {
    var doc =
        new EditorQuery.HoverDoc(
            title,
            summary,
            List.of(),
            Optional.empty(),
            List.of(),
            List.of("contracts/templates.md"));
    return Optional.of(new EditorQuery.Hover(doc, range(path, token)));
  }

  /// A template name denotes the whole definition. An input denotes its declaration token.
  private record Selection(Declaration definition, Token name, boolean input) {}

  /// Return the written definition or input declaration at a template use.
  Optional<List<EditorQuery.Range>> definition(String path, int offset) {
    return selected(path, offset)
        .map(selection -> {
          var definition = selection.definition();
          return List.of(
              selection.input()
                  ? range(definition.path(), selection.name())
                  : new EditorQuery.Range(
                      definition.path(), definition.block().start(), definition.block().end()));
        });
  }

  /// Resolve placeholders in the enclosing definition and argument names in the called one.
  private Optional<Selection> selected(String path, int offset) {
    var document = queries.documents().get(path);
    if (document == null) return Optional.empty();
    var found = EditorQueries.tokenAt(document, offset);
    if (found.isEmpty()) return Optional.empty();
    var token = found.orElseThrow();
    for (var root : document.blocks()) {
      if (offset < root.start() || offset >= root.end()) continue;
      if (root.header().definition()) {
        var definition = new Declaration(path, root);
        if (root.name().equals(token)) return Optional.of(new Selection(definition, token, false));
        if (inputs(root).contains(token))
          return Optional.of(new Selection(definition, token, true));
        if (token.kind() == Tokens.Kind.PLACEHOLDER) {
          return input(definition, token.spelling().substring(1));
        }
      }
      for (var block : blocks(root)) {
        if (block.header().call().isEmpty()) continue;
        var call = block.header().call().orElseThrow();
        if (call.name().filter(token::equals).isPresent()) {
          return target(path, block)
              .map(definition -> new Selection(definition, definition.block().name(), false));
        }
        if (arguments(block).stream()
            .anyMatch(slot -> slot.name().filter(token::equals).isPresent())) {
          return target(path, block).flatMap(definition -> input(definition, token.spelling()));
        }
      }
    }
    return Optional.empty();
  }

  /// An ambiguous input has no single declaration to navigate to.
  private static Optional<Selection> input(Declaration definition, String name) {
    var matches =
        inputs(definition.block()).stream().filter(token -> token.spelling().equals(name)).toList();
    return matches.size() == 1
        ? Optional.of(new Selection(definition, matches.getFirst(), true))
        : Optional.empty();
  }

  /// Collect the call sites or the argument and placeholder tokens in source order.
  Optional<List<EditorQuery.Range>> references(
      String path, int offset, EditorQuery.Declaration include) {
    return selected(path, offset)
        .map(selection -> {
          var places = new ArrayList<EditorQuery.Range>();
          var definition = selection.definition();
          if (include == EditorQuery.Declaration.INCLUDE)
            places.add(range(definition.path(), selection.name()));
          if (selection.input()) {
            var root = definition.block();
            var document = Objects.requireNonNull(queries.documents().get(definition.path()));
            document.tokens().stream()
                .filter(token -> token.start() >= root.start() && token.end() <= root.end())
                .filter(token ->
                    token.kind() == Tokens.Kind.PLACEHOLDER
                        && token.spelling().equals("$" + selection.name().spelling()))
                .forEach(token -> places.add(range(definition.path(), token)));
          }
          queries
              .documents()
              .forEach((file, document) -> {
                for (var root : document.blocks()) {
                  for (var block : blocks(root)) {
                    if (target(file, block).filter(definition::equals).isEmpty()) continue;
                    var call = block.header().call().orElseThrow();
                    if (selection.input()) {
                      arguments(block).stream()
                          .flatMap(slot -> slot.name().stream())
                          .filter(token -> token.spelling().equals(selection.name().spelling()))
                          .forEach(token -> places.add(range(file, token)));
                    } else {
                      places.add(range(file, call.name().orElseThrow()));
                    }
                  }
                }
              });
          places.sort(
              Comparator.comparing(EditorQuery.Range::path, CodePointOrder.INSTANCE)
                  .thenComparingInt(EditorQuery.Range::start));
          return List.copyOf(places);
        });
  }

  /// Walk the written tree once, including calls nested inside another block.
  static List<Block> blocks(Block root) {
    var blocks = new ArrayList<Block>();
    blocks.add(root);
    for (int index = 0; index < blocks.size(); index++) blocks.addAll(blocks.get(index).children());
    return blocks;
  }

  private static EditorQuery.Range range(String path, Token token) {
    return new EditorQuery.Range(path, token.start(), token.end());
  }
}

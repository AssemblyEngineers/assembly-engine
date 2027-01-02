package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.Field;
import org.assemblyengine.engine.language.explain.EditorHeaders.Parameters;
import org.assemblyengine.engine.language.explain.EditorQueries.Cursor;
import org.assemblyengine.engine.language.explain.EditorQueries.Declaration;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;

/// Only fields with an enumerable vocabulary contribute words. Follow forwarding without expanding
/// instances, and intersect the vocabularies of all uses of the same input.
final class TemplateValues {
  private final EditorQueries queries;
  private final Map<Input, Boolean> elementInputs = new LinkedHashMap<>();

  TemplateValues(EditorQueries queries) {
    this.queries = queries;
  }

  private record Input(Declaration definition, String name) {}

  /// A literal default belongs to its definition, while an explicit argument belongs to the caller.
  List<Token> elementNames(String path, Block root) {
    if (!root.header().definition()
        && root.header().call().isEmpty()
        && root.children().isEmpty()) {
      return List.of();
    }
    var names = new ArrayList<Token>();
    if (root.header().definition()) {
      root.header()
          .parameters()
          .ifPresent(parameters -> collectElements(new Declaration(path, root), parameters, names));
    }
    for (var block : TemplateQueries.blocks(root)) {
      var arguments = block.header().call().flatMap(EditorHeaders.Call::arguments);
      if (arguments.isEmpty()) continue;
      queries
          .templates()
          .target(path, block)
          .ifPresent(definition -> collectElements(definition, arguments.orElseThrow(), names));
    }
    return names;
  }

  private void collectElements(Declaration definition, Parameters parameters, List<Token> names) {
    for (var slot : parameters.slots()) {
      if (slot.name().isEmpty() || slot.value().size() != 1) continue;
      var value = slot.value().getFirst();
      if (value.kind() != Tokens.Kind.NAME) continue;
      var input = new Input(definition, slot.name().orElseThrow().spelling());
      if (elementInputs.computeIfAbsent(
          input,
          key ->
              uses(key).stream()
                  .anyMatch(field ->
                      field.type().equals("ELEMENT") || field.type().equals("ELEMENTS")))) {
        names.add(value);
      }
    }
  }

  void offer(
      String path,
      Block root,
      Declaration definition,
      String name,
      Cursor cursor,
      Map<String, EditorQuery.Completion> items) {
    var fields = uses(new Input(definition, name));
    String prefix = EditorQueries.valuePrefix(cursor.document(), cursor.offset());
    if (fields.stream().anyMatch(field -> field.type().equals("RESOURCE_ID"))) {
      if (fields.stream()
          .allMatch(field -> field.type().equals("RESOURCE_ID") || field.type().equals("STRING"))) {
        queries.offerResources(prefix, items);
      }
      return;
    }
    boolean first = true;
    for (var field : fields) {
      var allowed = new LinkedHashMap<String, EditorQuery.Completion>();
      switch (field.type()) {
        case "CHOICE" ->
            EditorQueries.offerChoices(
                allowed, field.choices(), EditorResult.MemberPresentation.EMPTY);
        case "ELEMENT", "ELEMENTS" ->
            queries.offerElements(root, field.name(), field.rule(), prefix, allowed);
        case "NAME" -> {
          if (field.names().isEmpty()) continue;
          var names = field.names().orElseThrow();
          if (names.use() != EditorResult.NameUse.REFERS) continue;
          queries.offerNames(names, queries.localNames(path, root), prefix, allowed);
        }
        default -> {
          items.clear();
          return;
        }
      }
      if (first) items.putAll(allowed);
      else items.keySet().retainAll(allowed.keySet());
      first = false;
    }
  }

  /// A forwarded input can branch or rejoin. Visit each declaration and input pair just once.
  private List<Field> uses(Input first) {
    if (TemplateQueries.inputs(first.definition().block()).stream()
        .noneMatch(token -> token.spelling().equals(first.name()))) return List.of();
    var pending = new ArrayList<Input>();
    var seen = new LinkedHashSet<Input>();
    var fields = new ArrayList<Field>();
    pending.add(first);
    for (int index = 0; index < pending.size(); index++) {
      var input = pending.get(index);
      if (!seen.add(input)) continue;
      var definition = input.definition();
      String placeholder = "$" + input.name();
      for (var block : TemplateQueries.blocks(definition.block())) {
        for (var member : block.members()) {
          if (contains(member.value(), placeholder)) {
            fields.addAll(fields(definition.path(), block, member, placeholder));
          }
        }
        var arguments = block.header().call().flatMap(EditorHeaders.Call::arguments);
        if (arguments.isEmpty()) continue;
        for (var slot : arguments.orElseThrow().slots()) {
          if (!contains(slot.value(), placeholder)) continue;
          queries
              .templates()
              .target(definition.path(), block)
              .ifPresent(target ->
                  slot.name().ifPresent(name -> pending.add(new Input(target, name.spelling()))));
        }
      }
    }
    return fields;
  }

  private static boolean contains(List<Token> tokens, String placeholder) {
    return tokens.stream().anyMatch(token -> token.spelling().equals(placeholder));
  }

  private List<Field> fields(String path, Block block, Member member, String placeholder) {
    String name = member.name().spelling();
    String type = queries.members(path, block).get(name);
    if ("RECORDS".equals(type)) {
      return recordFields(
          member, placeholder, queries.recordFields(path, block).getOrDefault(name, List.of()));
    }
    if (type != null) {
      var names = queries.registered(path, block).map(kind -> kind.names().get(name));
      var choices = queries.choices(path, block).getOrDefault(name, List.of());
      var rule =
          queries.registered(path, block)
              .map(kind -> kind.rules().getOrDefault(name, EditorResult.NameRule.NONE))
              .orElse(EditorResult.NameRule.NONE);
      return List.of(new Field(name, type, false, choices, names, rule));
    }
    return queries.result().metadata().stream()
        .flatMap(metadata -> metadata.kinds().stream())
        .filter(kind -> queries.used(path).contains(kind.component()))
        .flatMap(kind ->
            kind.nestedBlocks().stream()
                .filter(word -> word.word().text().equals(block.kind().spelling()))
                .flatMap(
                    word -> kind.fields().getOrDefault(word.member().text(), List.of()).stream()))
        .filter(field -> field.name().equals(name))
        .toList();
  }

  private static List<Field> recordFields(Member member, String placeholder, List<Field> fields) {
    var uses = new ArrayList<Field>();
    var tokens = member.value();
    for (int index = 0; index < tokens.size(); index++) {
      if (!tokens.get(index).spelling().equals("{")) continue;
      int close = EditorSyntax.closing(tokens, index, tokens.size());
      int end = close < 0 ? tokens.size() : close;
      for (var field : EditorSyntax.members(tokens, index + 1, end)) {
        if (!contains(field.value(), placeholder)) continue;
        fields.stream()
            .filter(candidate -> candidate.name().equals(field.name().spelling()))
            .forEach(uses::add);
      }
      index = end;
    }
    return uses;
  }
}

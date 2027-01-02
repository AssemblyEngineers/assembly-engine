package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.assemblyengine.canonical.json.CodePointOrder;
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
  private final Map<Input, List<Field>> inputFields = new LinkedHashMap<>();

  TemplateValues(EditorQueries queries) {
    this.queries = queries;
  }

  /// The same spelling may identify different inputs in different definitions.
  private record Input(Declaration definition, String name) {}

  /// Find the supplied words whose uses require element references.
  List<Token> elementNames(String path, Block root) {
    var names = new ArrayList<Token>();
    writtenNames(
        path,
        root,
        (value, field) -> {
          if (field.type().equals("ELEMENT") || field.type().equals("ELEMENTS")) names.add(value);
        });
    return names;
  }

  /// A supplied word can reach several fields through forwarding. Keep every use at this token.
  List<Field> fieldsAt(String path, Block root, int offset) {
    var fields = new ArrayList<Field>();
    writtenNames(
        path,
        root,
        (value, field) -> {
          if (value.start() == offset) fields.add(field);
        });
    return fields;
  }

  /// Resolve scoped names against the element that supplies the argument.
  List<LocalNameQueries.Written> localNames(String path, Block root) {
    var names = new ArrayList<LocalNameQueries.Written>();
    writtenNames(
        path,
        root,
        (value, field) ->
            field
                .names()
                .filter(scope -> scope.use() != EditorResult.NameUse.DEFINES)
                .ifPresent(scope -> names.add(new LocalNameQueries.Written(path, value, scope))));
    if (root.header().definition()) {
      definingInputs(new Declaration(path, root), path, List.of(), names);
    }
    return names.stream().distinct().toList();
  }

  /// Only one token supplies each defining input. An explicit argument replaces its default.
  void definingInputs(
      Declaration target,
      String path,
      List<EditorHeaders.Slot> arguments,
      List<LocalNameQueries.Written> names) {
    var supplied = new LinkedHashSet<String>();
    for (var argument : arguments) {
      argument.name().ifPresent(name -> supplied.add(name.spelling()));
      definingInput(target, path, argument, names);
    }
    target
        .block()
        .header()
        .parameters()
        .ifPresent(parameters -> {
          for (var slot : parameters.slots()) {
            if (slot.name().isEmpty() || supplied.contains(slot.name().orElseThrow().spelling()))
              continue;
            definingInput(target, target.path(), slot, names);
          }
        });
  }

  /// Retain the supplying token only when this input defines a name in a local scope.
  private void definingInput(
      Declaration target,
      String path,
      EditorHeaders.Slot slot,
      List<LocalNameQueries.Written> names) {
    collectName(
        target,
        slot,
        (value, field) ->
            field
                .names()
                .filter(scope -> scope.use() == EditorResult.NameUse.DEFINES)
                .ifPresent(scope -> names.add(new LocalNameQueries.Written(path, value, scope))));
  }

  /// A literal default belongs to its definition, while an explicit argument belongs to the caller.
  private void writtenNames(String path, Block root, BiConsumer<Token, Field> accept) {
    if (!root.header().definition()
        && root.header().call().isEmpty()
        && root.children().isEmpty()) {
      return;
    }
    if (root.header().definition()) {
      root.header()
          .parameters()
          .ifPresent(parameters -> collectNames(new Declaration(path, root), parameters, accept));
    }
    for (var block : TemplateQueries.blocks(root)) {
      if (block.header().call().isEmpty()) continue;
      queries
          .templates()
          .target(path, block)
          .ifPresent(definition ->
              TemplateQueries.arguments(block)
                  .forEach(slot -> collectName(definition, slot, accept)));
    }
  }

  /// Look up each written word's constraints once across repeated calls.
  private void collectNames(
      Declaration definition, Parameters parameters, BiConsumer<Token, Field> accept) {
    for (var slot : parameters.slots()) collectName(definition, slot, accept);
  }

  /// Only a single literal word can supply a name directly at this slot.
  private void collectName(
      Declaration definition, EditorHeaders.Slot slot, BiConsumer<Token, Field> accept) {
    if (slot.name().isEmpty() || slot.value().size() != 1) return;
    var value = slot.value().getFirst();
    if (value.kind() != Tokens.Kind.NAME) return;
    var input = new Input(definition, slot.name().orElseThrow().spelling());
    inputFields.computeIfAbsent(input, this::uses).forEach(field -> accept.accept(value, field));
  }

  /// Intersect the finite vocabularies required by all uses of the input.
  void offer(
      String path,
      Block root,
      Declaration definition,
      String name,
      Cursor cursor,
      Map<String, EditorQuery.Completion> items) {
    var fields = uses(new Input(definition, name));
    String prefix = EditorQueries.valuePrefix(cursor.document(), cursor.offset());
    offerWords(path, root, fields, prefix, items);
  }

  /// Advice uses the complete vocabulary, with the same intersection as completion.
  List<String> candidates(String path, Block root, List<Field> fields) {
    var items = new LinkedHashMap<String, EditorQuery.Completion>();
    offerWords(path, root, fields, "", items);
    return List.copyOf(items.keySet());
  }

  /// Intersect required choices and references. Open names can suggest words but impose no limit.
  private void offerWords(
      String path,
      Block root,
      List<Field> fields,
      String prefix,
      Map<String, EditorQuery.Completion> items) {
    if (fields.stream().anyMatch(field -> field.type().equals("RESOURCE_ID"))) {
      if (fields.stream()
          .allMatch(field -> field.type().equals("RESOURCE_ID") || field.type().equals("STRING"))) {
        queries.offerResources(prefix, items);
      }
      return;
    }
    var open = new LinkedHashMap<String, EditorQuery.Completion>();
    boolean first = true;
    for (var field : fields) {
      var allowed = new LinkedHashMap<String, EditorQuery.Completion>();
      switch (field.type()) {
        case "CHOICE" ->
            EditorQueries.offerChoices(
                allowed, field.choices(), field.socket()
                    .map(socket -> new EditorResult.MemberPresentation(
                        new org.assemblyengine.canonical.json.JsonObject(Map.of("socket", socket.wire())), Map.of()))
                    .orElse(EditorResult.MemberPresentation.EMPTY));
        case "ELEMENT", "ELEMENTS" ->
            queries.offerElements(path, root, field.name(), field.rule(), prefix, allowed);
        case "NAME" -> {
          if (field.names().isEmpty()) continue;
          var names = field.names().orElseThrow();
          if (names.use() == EditorResult.NameUse.DEFINES) continue;
          if (names.use() == EditorResult.NameUse.OPEN) {
            queries.offerNames(names, List.of(), prefix, open);
            continue;
          }
          queries.candidates(names, queries.localNames(path, root)).stream()
              .sorted(CodePointOrder.INSTANCE)
              .forEach(word ->
                  EditorQueries.add(
                      allowed, prefix, word, EditorQuery.CompletionKind.LOCAL_NAME, names.scope()));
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
    if (first) items.putAll(open);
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
        if (block.header().row()) continue;
        for (var member : writtenMembers(block)) {
          if (contains(member.value(), placeholder)) {
            fields.addAll(fields(definition.path(), block, member, placeholder));
          }
        }
        if (block.header().call().isEmpty()) continue;
        for (var slot : TemplateQueries.arguments(block)) {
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

  /// Row additions use the call's kind. Read each written member once, even when several rows share
  /// the common body.
  private static List<Member> writtenMembers(Block block) {
    if (!block.hasRows()) return block.members();
    var members = new ArrayList<>(block.members());
    for (var child : block.children()) {
      if (child.header().row()) members.addAll(child.members());
    }
    return members;
  }

  private static boolean contains(List<Token> tokens, String placeholder) {
    return tokens.stream().anyMatch(token -> token.spelling().equals(placeholder));
  }

  /// Resolve the field in the definition's own kind or in its nested record declaration.
  private List<Field> fields(String path, Block block, Member member, String placeholder) {
    String name = member.name().spelling();
    var schema = queries.nestedSchema(path, block);
    if (schema.isPresent()) {
      return schema.orElseThrow().fields().stream()
          .filter(field -> field.name().equals(name))
          .toList();
    }
    String type = queries.members(path, block).get(name);
    if ("RECORDS".equals(type)) {
      return recordFields(
          member, placeholder, queries.recordFields(path, block).getOrDefault(name, List.of()));
    }
    if (type != null) {
      var names = queries.registered(path, block).map(kind -> kind.names().get(name));
      var choices = queries.choices(path, block).getOrDefault(name, List.of());
      var rule =
          queries
              .registered(path, block)
              .map(kind -> kind.rules().getOrDefault(name, EditorResult.NameRule.NONE))
              .orElse(EditorResult.NameRule.NONE);
      var socket = queries.presentation(path, block)
          .flatMap(presentation -> org.assemblyengine.engine.editor.SocketFacts.from(presentation.member(name).facts()));
      return List.of(new Field(name, type, false, choices, names, rule, socket));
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

  /// Only the record fields containing this placeholder constrain the input.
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

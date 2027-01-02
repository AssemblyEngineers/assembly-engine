package org.assemblyengine.engine.language.explain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorQuery.HoverDoc;
import org.assemblyengine.engine.editor.EditorQuery.HoverSection;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorQueries.Declaration;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.assemblyengine.extension.api.NestedBlock;
import org.jspecify.annotations.Nullable;

/// Local names belong to one element and scope, even when a template supplies their tokens.
final class LocalNameQueries {
  // The grammar's `Name`, which a local name is.
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
  // The editor can see unfinished calls before binding checks the instance work limit.
  private static final int INSTANCE_LIMIT = 10_000;

  private LocalNameQueries() {}

  /// One value of a member or a field of type `NAME`, as a block writes it.
  record Written(String path, Token word, EditorResult.LocalNames names, String text) {
    Written(String path, Token word, EditorResult.LocalNames names) {
      this(path, word, names, word.spelling());
    }

    boolean is(String scope, String text) {
      return names.scope().equals(scope) && this.text.equals(text);
    }
  }

  /// The value under the cursor, with every value of type `NAME` of its element.
  record Selected(Written value, List<Written> element) {
    /// The values that hold the same name in the same scope, in order of place.
    List<Written> same() {
      return element.stream()
          .filter(other -> other.is(value.names().scope(), value.text()))
          .toList();
    }

    /// The values that define the selected name.
    List<Written> definitions() {
      return same().stream()
          .filter(other -> other.names().use() == EditorResult.NameUse.DEFINES)
          .toList();
    }
  }

  /// The names of a block, including inherited row headers. A standalone row template uses its
  /// parent kind's record schema instead of that kind's top-level members.
  static List<Written> written(
      TemplateQueries templates,
      TemplateValues values,
      String path,
      EditorResult.Kind kind,
      Block block,
      @Nullable NestedBlock parent) {
    var written = new ArrayList<Written>();
    if (parent == null) members(path, kind, block, written, Contribution.ALL);
    var rows = NestedQueries.rows(kind, block, parent, NestedQueries.prefix(block));
    for (var row : rows) {
      for (var field : row.fields(kind)) {
        if (field.names().isEmpty()) continue;
        var names = field.names().orElseThrow();
        if (field.name().equals(row.word().nameField().text())) {
          written.add(new Written(path, row.block().name(), names, row.path()));
        } else if (!row.inferred(field.name())) {
          row.block().members().stream()
              .filter(member -> member.name().spelling().equals(field.name()))
              .filter(member -> member.value().size() == 1)
              .map(member -> member.value().getFirst())
              .filter(token -> token.kind() == Tokens.Kind.NAME)
              .forEach(token -> written.add(new Written(path, token, names)));
        }
      }
    }
    if (block.header().call().isPresent() || !rows.isEmpty()) {
      inherited(templates, values, kind, path, block, parent, rows, written);
    }
    return written;
  }

  /// Only the defining sites of an inherited body belong to the caller's lookup.
  private enum Contribution {
    ALL,
    DEFINITIONS
  }

  /// Include each direct name and names defined in record lists under the same scope rules.
  private static void members(
      String path,
      EditorResult.Kind kind,
      Block block,
      List<Written> written,
      Contribution contribution) {
    for (Member member : block.members()) {
      String name = member.name().spelling();
      EditorResult.LocalNames names = kind.names().get(name);
      if (names != null
          && (contribution == Contribution.ALL || names.use() == EditorResult.NameUse.DEFINES)
          && member.value().size() == 1
          && member.value().getFirst().kind() == Tokens.Kind.NAME) {
        written.add(new Written(path, member.value().getFirst(), names));
      }
      records(
          path, member.value(), kind.fields().getOrDefault(name, List.of()), written, contribution);
    }
  }

  /// A template contributes descendants, not a second header for the block that calls it.
  private record Body(
      Declaration definition,
      Declaration caller,
      @Nullable NestedBlock parent,
      String prefix,
      boolean leaving) {}

  /// Follow each call in its own file and retain the instance path at that call. A repeated
  /// definition at another path is a separate instance. Bound work even for unfinished cycles.
  private static void inherited(
      TemplateQueries templates,
      TemplateValues values,
      EditorResult.Kind kind,
      String path,
      Block root,
      @Nullable NestedBlock parent,
      List<NestedQueries.Row> rows,
      List<Written> written) {
    var pending = new ArrayDeque<Body>();
    templates
        .target(path, root)
        .ifPresent(target ->
            pending.push(
                new Body(
                    target,
                    new Declaration(path, root),
                    parent,
                    NestedQueries.prefix(root),
                    false)));
    calls(templates, path, rows, pending);
    var active = new LinkedHashSet<Declaration>();
    int remaining = INSTANCE_LIMIT;
    while (!pending.isEmpty() && remaining > 0) {
      var body = pending.pop();
      var source = body.definition();
      if (body.leaving()) {
        active.remove(source);
        continue;
      }
      if (!active.add(source)) continue;
      pending.push(new Body(source, body.caller(), body.parent(), body.prefix(), true));
      var children = NestedQueries.rows(kind, source.block(), body.parent(), body.prefix());
      remaining -= children.size() + 1;
      if (remaining < 0) return;
      var arguments =
          body.caller()
              .block()
              .header()
              .call()
              .flatMap(EditorHeaders.Call::arguments)
              .map(EditorHeaders.Parameters::slots)
              .orElse(List.of());
      values.definingInputs(source, body.caller().path(), arguments, written);
      if (body.parent() == null) {
        members(source.path(), kind, source.block(), written, Contribution.DEFINITIONS);
      }
      for (var row : children) {
        for (var field : row.fields(kind)) {
          if (!field.name().equals(row.word().nameField().text())) continue;
          field
              .names()
              .filter(names -> names.use() == EditorResult.NameUse.DEFINES)
              .ifPresent(names ->
                  written.add(new Written(source.path(), row.block().name(), names, row.path())));
        }
      }
      templates
          .target(source.path(), source.block())
          .ifPresent(target ->
              pending.push(new Body(target, source, body.parent(), body.prefix(), false)));
      calls(templates, source.path(), children, pending);
    }
  }

  /// Visit each nested call with its own path so inherited names belong to the right row.
  private static void calls(
      TemplateQueries templates,
      String path,
      List<NestedQueries.Row> rows,
      ArrayDeque<Body> pending) {
    for (var row : rows) {
      templates
          .target(path, row.block())
          .ifPresent(target ->
              pending.push(
                  new Body(
                      target, new Declaration(path, row.block()), row.word(), row.path(), false)));
    }
  }

  /// Adds the values of the name fields that the records of a list assign, leaving out whatever is
  /// nested further and an assignment whose value is not written yet.
  private static void records(
      String path,
      List<Token> value,
      List<EditorResult.Field> fields,
      List<Written> written,
      Contribution contribution) {
    int depth = 0;
    for (int i = 0; i < value.size(); i++) {
      String text = value.get(i).spelling();
      if (text.equals("{") || text.equals("[")) {
        depth++;
      } else if (text.equals("}") || text.equals("]")) {
        depth--;
      } else if (depth == 2 && assignsWord(value, i)) {
        Token word = value.get(i + 2);
        fields.stream()
            .filter(field -> field.name().equals(text))
            .flatMap(field -> field.names().stream())
            .filter(names ->
                contribution == Contribution.ALL || names.use() == EditorResult.NameUse.DEFINES)
            .findFirst()
            .ifPresent(names -> written.add(new Written(path, word, names)));
      }
    }
  }

  /// Whether the token at the index is assigned a word, which is not the name of the next field.
  private static boolean assignsWord(List<Token> tokens, int at) {
    return at + 2 < tokens.size()
        && tokens.get(at + 1).spelling().equals("=")
        && tokens.get(at + 2).kind() == Tokens.Kind.NAME
        && (at + 3 >= tokens.size() || !tokens.get(at + 3).spelling().equals("="));
  }

  /// The value of type `NAME` that holds the code point offset.
  static Optional<Selected> selected(EditorQueries queries, String path, int offset) {
    Document document = queries.documents().get(path);
    if (document == null) return Optional.empty();
    for (Block block : document.blocks()) {
      if (offset < block.start() || offset >= block.end()) continue;
      List<Written> element = queries.localNames(path, block);
      for (Written value : element) {
        if (value.path().equals(path)
            && value.word().start() <= offset
            && offset < value.word().end()) {
          return Optional.of(new Selected(value, element));
        }
      }
    }
    return Optional.empty();
  }

  /// The names an element defines in a scope, which are what a reference to the scope can take.
  static List<String> defined(List<Written> element, String scope) {
    var counts = new java.util.LinkedHashMap<String, Integer>();
    element.stream()
        .filter(value ->
            value.names().scope().equals(scope)
                && value.names().use() == EditorResult.NameUse.DEFINES)
        .map(Written::text)
        .forEach(word -> counts.merge(word, 1, Integer::sum));
    return counts.keySet().stream().filter(word -> counts.getOrDefault(word, 0) == 1).toList();
  }

  /// The one word that defines the name a reference holds.
  static List<EditorQuery.Range> definition(Selected selected) {
    if (selected.value().names().use() != EditorResult.NameUse.REFERS) return List.of();
    List<Written> definitions = selected.definitions();
    return definitions.size() == 1 ? List.of(range(definitions.getFirst())) : List.of();
  }

  /// Every reference to a looked-up name in its scope, with its definition when asked for. An open
  /// value refers to nothing, so it has no references and is never one of another value's.
  static List<EditorQuery.Range> references(Selected selected, EditorQuery.Declaration include) {
    if (selected.value().names().use() == EditorResult.NameUse.OPEN) return List.of();
    return selected.same().stream()
        .filter(value ->
            switch (value.names().use()) {
              case DEFINES -> include == EditorQuery.Declaration.INCLUDE;
              case REFERS -> true;
              case OPEN -> false;
            })
        .map(LocalNameQueries::range)
        .toList();
  }

  /// The word a rename would change, when the name can be renamed from here.
  static Optional<EditorQuery.Range> renamable(Selected selected) {
    return refusal(selected).isEmpty() ? Optional.of(range(selected.value())) : Optional.empty();
  }

  /// The words that change when the selected name takes a new one: its definition and every
  /// reference to it.
  static EditorQuery.Rename rename(Selected selected, String name) {
    Optional<String> refusal = refusal(selected).or(() -> taken(selected, name));
    if (refusal.isPresent()) {
      return new EditorQuery.Rename.Refused(refusal.orElseThrow());
    }
    return new EditorQuery.Rename.Changes(
        selected.same().stream()
            .filter(value -> value.names().use() != EditorResult.NameUse.OPEN)
            .map(LocalNameQueries::range)
            .toList());
  }

  /// Why the selected name cannot be renamed at all, in one sentence.
  private static Optional<String> refusal(Selected selected) {
    if (selected.definitions().stream()
        .anyMatch(value -> !value.word().spelling().equals(value.text()))) {
      return Optional.of(
          "This name comes from a block path and cannot be renamed as a single word.");
    }
    if (selected.value().names().use() == EditorResult.NameUse.OPEN) {
      return Optional.of("The design files do not define this name, so it cannot be renamed here.");
    }
    String word = selected.value().text();
    String scope = selected.value().names().scope();
    return switch (selected.definitions().size()) {
      case 0 ->
          Optional.of("This element does not define `" + word + "` in the scope `" + scope + "`.");
      case 1 -> Optional.empty();
      default ->
          Optional.of(
              "This element defines `" + word + "` more than once in the scope `" + scope + "`.");
    };
  }

  /// Why the new name cannot replace the selected one, in one sentence. A name that the scope
  /// already holds would merge two names into one.
  private static Optional<String> taken(Selected selected, String name) {
    if (!NAME.matcher(name).matches()) {
      return Optional.of(
          "A name starts with a lowercase letter and holds only lowercase letters, digits and"
              + " underscores.");
    }
    String scope = selected.value().names().scope();
    boolean held =
        selected.element().stream()
            .anyMatch(
                value -> value.is(scope, name) && value.names().use() != EditorResult.NameUse.OPEN);
    return held
        ? Optional.of("This element already uses `" + name + "` in the scope `" + scope + "`.")
        : Optional.empty();
  }

  /// What a value of type `NAME` is: its scope, and where the name is defined when the element
  /// looks it up.
  static HoverDoc hover(Selected selected, Map<String, Document> documents) {
    String word = selected.value().text();
    String scope = selected.value().names().scope();
    List<Written> definitions = selected.definitions();
    String summary =
        switch (selected.value().names().use()) {
          case DEFINES -> "Defines a name of the scope `" + scope + "` of this element.";
          case REFERS ->
              definitions.isEmpty()
                  ? "This element does not define it in the scope `" + scope + "`."
                  : "Refers to a name of the scope `" + scope + "` of this element.";
          case OPEN -> "An open name in the scope `" + scope + "` of this assembly.";
        };
    List<HoverSection> sections =
        selected.value().names().use() == EditorResult.NameUse.OPEN || definitions.isEmpty()
            ? List.of()
            : List.of(
                new HoverSection(
                    "Defined at",
                    definitions.stream()
                        .map(value ->
                            place(Objects.requireNonNull(documents.get(value.path())), value))
                        .toList()));
    return new HoverDoc(
        scope + " " + word, summary, sections, Optional.empty(), List.of(), List.of());
  }

  /// The scope and use of a name member or field, as a hover lists them.
  static HoverSection declaration(EditorResult.LocalNames names) {
    String use =
        switch (names.use()) {
          case DEFINES -> "defines";
          case REFERS -> "refers";
          case OPEN -> "open";
        };
    return new HoverSection("Local name", List.of("scope: " + names.scope(), "use: " + use));
  }

  private static String place(Document document, Written value) {
    var at = document.source().lineColumn(value.word().start());
    return value.path() + ":" + at.line() + ":" + at.column();
  }

  private static EditorQuery.Range range(Written value) {
    return new EditorQuery.Range(value.path(), value.word().start(), value.word().end());
  }
}

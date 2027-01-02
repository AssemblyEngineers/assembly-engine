package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorQuery.HoverDoc;
import org.assemblyengine.engine.editor.EditorQuery.HoverSection;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;

/// What the editor answers about the names an element gives things of its own. A name is looked up
/// only within the element that writes it, and only in its scope, so every answer stays inside one
/// block.
final class LocalNameQueries {
  // The grammar's `Name`, which a local name is.
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

  private LocalNameQueries() {}

  /// One value of a member or a field of type `NAME`, as a block writes it.
  record Written(Token word, EditorResult.LocalNames names, String text) {
    Written(Token word, EditorResult.LocalNames names) {
      this(word, names, word.spelling());
    }

    boolean is(String scope, String text) {
      return names.scope().equals(scope) && this.text.equals(text);
    }
  }

  /// The value under the cursor, with every value of type `NAME` of its element.
  record Selected(String path, Written value, List<Written> element) {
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

  /// The values of type `NAME` of a block of the kind, in order of place. Only words are values.
  static List<Written> written(EditorResult.Kind kind, Block block) {
    var written = new ArrayList<Written>();
    for (Member member : block.members()) {
      String name = member.name().spelling();
      EditorResult.LocalNames names = kind.names().get(name);
      if (names != null
          && member.value().size() == 1
          && member.value().getFirst().kind() == Tokens.Kind.NAME) {
        written.add(new Written(member.value().getFirst(), names));
      }
      records(member.value(), kind.fields().getOrDefault(name, List.of()), written);
    }
    for (var row : NestedQueries.rows(kind, block)) {
      for (var field : row.fields(kind)) {
        if (field.names().isEmpty()) continue;
        var names = field.names().orElseThrow();
        if (field.name().equals(row.word().nameField().text())) {
          written.add(new Written(row.block().name(), names, row.path()));
        } else if (!row.inferred(field.name())) {
          row.block().members().stream()
              .filter(member -> member.name().spelling().equals(field.name()))
              .filter(member -> member.value().size() == 1)
              .map(member -> member.value().getFirst())
              .filter(token -> token.kind() == Tokens.Kind.NAME)
              .forEach(token -> written.add(new Written(token, names)));
        }
      }
    }
    return written;
  }

  /// Adds the values of the name fields that the records of a list assign, leaving out whatever is
  /// nested further and an assignment whose value is not written yet.
  private static void records(
      List<Token> value, List<EditorResult.Field> fields, List<Written> written) {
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
            .findFirst()
            .ifPresent(names -> written.add(new Written(word, names)));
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
      List<Written> element = queries.localNames(path, block);
      for (Written value : element) {
        if (value.word().start() <= offset && offset < value.word().end()) {
          return Optional.of(new Selected(path, value, element));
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
    return definitions.size() == 1
        ? List.of(range(selected.path(), definitions.getFirst()))
        : List.of();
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
        .map(value -> range(selected.path(), value))
        .toList();
  }

  /// The word a rename would change, when the name can be renamed from here.
  static Optional<EditorQuery.Range> renamable(Selected selected) {
    return refusal(selected).isEmpty()
        ? Optional.of(range(selected.path(), selected.value()))
        : Optional.empty();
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
            .map(value -> range(selected.path(), value))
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
  static HoverDoc hover(Selected selected, Document document) {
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
                        .map(value -> place(selected.path(), document, value))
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

  private static String place(String path, Document document, Written value) {
    var at = document.source().lineColumn(value.word().start());
    return path + ":" + at.line() + ":" + at.column();
  }

  private static EditorQuery.Range range(String path, Written value) {
    return new EditorQuery.Range(path, value.word().start(), value.word().end());
  }
}

package org.assemblyengine.engine.language.explain;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.explain.Explainer.Located;

/// Spellings are advice. The author decides whether to change the word or add a declaration.
final class FieldAdvice {
  private FieldAdvice() {}

  /// Use the same candidates as completion, with the full written word.
  static void name(Explainer explainer, Draft draft, Located at) {
    if (at.block().isEmpty()) return;
    var queries = explainer.queries();
    var block = at.block().orElseThrow();
    String word = ((Finding.Named) draft.finding()).name();
    if (draft.finding().code() == Code.ELEMENT_REFERENCE) {
      element(explainer, draft, at, block, word);
      return;
    }
    if (draft.finding().cause() != Cause.UNDEFINED_NAME) return;
    LocalNameQueries.selected(queries, at.path(), at.offset())
        .ifPresent(selected -> {
          var scope = selected.value().names();
          var candidates = queries.candidates(scope, selected.element());
          if (scope.use() == EditorResult.NameUse.OPEN) {
            draft.summary("Nothing in the scope `" + scope.scope() + "` defines `" + word + "`.");
          }
          if (!candidates.isEmpty()) {
            draft.step(step(word, candidates, "Choose " + values(word, candidates) + "."));
            if (Near.single(word, candidates).isPresent()) {
              draft.detail("The scope offers " + values(word, candidates) + ".");
            }
          }
        });
  }

  /// A wrong kind identifies both the actual kind and the kinds that fit.
  private static void element(
      Explainer explainer, Draft draft, Located at, Block block, String word) {
    var queries = explainer.queries();
    var kind = queries.registered(at.path(), block);
    if (kind.isEmpty()) return;
    var declared = kind.orElseThrow();
    var field = field(explainer, at, declared, word);
    if (field.isEmpty()) return;
    var reference = field.orElseThrow();
    var lookup = queries.names();
    var candidates = lookup.targets(reference.rule(), declared.name(), reference.name());
    var allowed = reference.rule().kinds().orElse(List.of());
    String expected =
        allowed.isEmpty() ? "an existing element" : "an element of kind " + quoted(allowed);
    String reason =
        draft.finding().cause() == Cause.WRONG_KIND
            ? "`" + word + "` has kind `" + lookup.kind(word) + "`"
            : "no element is named `" + word + "`";
    draft.summary(
        "The field `" + reference.name() + "` requires " + expected + ", but " + reason + ".");
    String available =
        candidates.isEmpty()
            ? "Declare " + expected + " or choose another field value."
            : "Choose " + values(word, candidates) + ".";
    draft.step(step(word, candidates, available));
    if (!candidates.isEmpty() && Near.single(word, candidates).isPresent()) {
      draft.step(available);
    }
  }

  /// The field that supplied this particular reference.
  private record Reference(String name, EditorResult.NameRule rule) {}

  /// A default has no written field, so its finding points at the element's name.
  private static Optional<Reference> field(
      Explainer explainer, Located at, EditorResult.Kind kind, String word) {
    if (at.member().isEmpty()) {
      return kind.members().keySet().stream()
          .filter(kind.rules()::containsKey)
          .filter(
              name -> kind.presentation().member(name).text("default").equals(Optional.of(word)))
          .map(name -> new Reference(name, Objects.requireNonNull(kind.rules().get(name))))
          .findFirst();
    }
    Member member = at.member().orElseThrow();
    String name = member.name().spelling();
    var record = explainer.recordAtField(at);
    if (record.isEmpty())
      return Optional.of(
          new Reference(name, kind.rules().getOrDefault(name, EditorResult.NameRule.NONE)));
    if (at.row().isEmpty()) {
      int end = EditorSyntax.firstIndex(member.value(), token -> token.start() >= at.offset());
      name =
          EditorQueries.activeField(
                  member.value().subList(0, end), explainer.rowStart(at, member), at.offset())
              .orElse("");
    }
    return record.orElseThrow().field(name).map(field -> new Reference(field.name(), field.rule()));
  }

  static String step(String written, List<String> words, String otherwise) {
    return Near.single(written, words).map(word -> "Write `" + word + "`.").orElse(otherwise);
  }

  /// Keep short lists in declaration order and point to completion for longer lists.
  static String values(String written, List<String> words) {
    if (words.size() <= 8) return "one of " + quoted(words);
    var near = new Near.Names(words).closest(written, java.util.Set.of(), 3);
    return (near.isEmpty() ? "an accepted value" : "one of " + quoted(near))
        + ". Use completion to see all "
        + words.size()
        + " values";
  }

  private static String quoted(List<String> words) {
    return String.join(", ", words.stream().map(word -> "`" + word + "`").toList());
  }
}

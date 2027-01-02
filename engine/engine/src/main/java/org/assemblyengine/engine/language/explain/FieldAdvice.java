package org.assemblyengine.engine.language.explain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.explain.Explainer.Located;

/// Spellings are advice. The author decides whether to change the word or add a declaration.
final class FieldAdvice {
  private final Map<EditorQuery.Range, Words> blocks = new LinkedHashMap<>();
  private final Map<String, Candidates> open = new LinkedHashMap<>();
  private final Map<Target, Candidates> targets = new LinkedHashMap<>();

  /// A block's written names by position, and the local choices each scope permits.
  private record Words(Map<Integer, EditorResult.LocalNames> at, Map<String, Candidates> local) {}

  /// The same candidates are shared by every finding for this field of this kind.
  private record Target(String owner, Reference field, Optional<String> library) {}

  /// Keep the declaration order for display and prepare the spelling index once for all typos.
  private record Candidates(List<String> words, Near.Names near) {
    Candidates(List<String> words) {
      this(words, new Near.Names(words));
    }

    /// List short vocabularies in order and show at most three close words from longer ones.
    String values(String written) {
      if (words.size() <= 8) return "one of " + quoted(words);
      var close = near.closest(written, Set.of(), 3);
      return (close.isEmpty() ? "an accepted value" : "one of " + quoted(close))
          + ". Use completion to see all "
          + words.size()
          + " values";
    }
  }

  /// Use the same candidates as completion, with the full written word.
  void name(Explainer explainer, Draft draft, Located at) {
    if (at.block().isEmpty()) return;
    var queries = explainer.queries();
    var block = at.block().orElseThrow();
    var finding = (Finding.Named) draft.finding();
    String word = finding.name();
    if (draft.finding().code() == Code.ELEMENT_REFERENCE) {
      element(explainer, draft, at, block, finding);
      return;
    }
    if (draft.finding().cause() != Cause.UNDEFINED_NAME) return;
    var range = Explainer.range(at.path(), block.kind().start(), block.end());
    var index = blocks.computeIfAbsent(range, _ -> words(queries, at.path(), block));
    var scope = index.at().get(at.offset());
    if (scope == null) return;
    var candidates = index.local().get(scope.scope());
    if (scope.use() == EditorResult.NameUse.OPEN) {
      draft.summary("Nothing in the scope `" + scope.scope() + "` defines `" + word + "`.");
      candidates =
          open.computeIfAbsent(
              scope.scope(), _ -> new Candidates(queries.names().open(scope.scope())));
    }
    if (candidates == null || candidates.words().isEmpty()) return;
    var near = candidates.near().single(word);
    String available = candidates.values(word);
    draft.step(near.map(FieldAdvice::write).orElse("Choose " + available + "."));
    if (near.isPresent()) draft.detail("The scope offers " + available + ".");
  }

  /// Read only the located block, including words supplied by its nested rows.
  private static Words words(EditorQueries queries, String path, Block block) {
    var written = queries.localNames(path, block);
    var at = new LinkedHashMap<Integer, EditorResult.LocalNames>();
    var local = new LinkedHashMap<String, Candidates>();
    for (var value : written) {
      var scope = value.names();
      at.put(value.word().start(), scope);
      if (scope.use() == EditorResult.NameUse.REFERS) {
        local.computeIfAbsent(
            scope.scope(), _ -> new Candidates(queries.candidates(scope, written)));
      }
    }
    return new Words(at, local);
  }

  /// Explain the requirement on the field that supplied this reference.
  private void element(
      Explainer explainer, Draft draft, Located at, Block block, Finding.Named finding) {
    String word = finding.name();
    var queries = explainer.queries();
    var kind = queries.registered(at.path(), block);
    if (kind.isEmpty()) return;
    var declared = kind.orElseThrow();
    var lookup = queries.names();
    var values = new TemplateValues(queries);
    var uses = values.fieldsAt(at.path(), block, at.offset());
    var failed =
        uses.stream()
            .filter(use -> lookup.refusal(use.rule(), word).isPresent())
            .map(use -> new Reference(use.name(), use.rule()))
            .findFirst();
    var field = failed.or(() -> field(explainer, at, declared, finding));
    if (field.isEmpty()) return;
    var reference = field.orElseThrow();
    var candidates =
        failed.isPresent()
            ? new Candidates(values.candidates(at.path(), block, uses))
            : targets.computeIfAbsent(
                new Target(declared.name(), reference, queries.library(at.path())),
                _ ->
                    new Candidates(
                        queries.elementTargets(
                            at.path(), block, reference.name(), reference.rule())));
    if (!reference.rule().aspects().isEmpty()) {
      aspect(draft, reference, word, candidates);
      return;
    }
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
        candidates.words().isEmpty()
            ? "Declare " + expected + " or choose another field value."
            : "Choose " + candidates.values(word) + ".";
    offer(draft, word, candidates, available);
  }

  /// The alternatives belong to the declaration, even if only some have claimants.
  private static void aspect(Draft draft, Reference reference, String word, Candidates candidates) {
    var ids = reference.rule().aspects().stream().map(EditorResult.Aspects::label).toList();
    String required = String.join(" or ", ids.stream().map(id -> "`" + id + "`").toList());
    String reason =
        draft.finding().cause() == Cause.UNKNOWN_ELEMENT
            ? "is missing"
            : switch (ids.size()) {
              case 1 -> "lacks it";
              case 2 -> "has neither";
              default -> "has none of them";
            };
    draft.summary(
        "`" + reference.name() + "` needs " + required + ". `" + word + "` " + reason + ".");
    String available =
        candidates.words().isEmpty()
            ? "No elements fit."
            : "Choose " + candidates.values(word) + ".";
    offer(draft, word, candidates, available);
  }

  private static void offer(Draft draft, String word, Candidates candidates, String available) {
    var near = candidates.near().single(word);
    draft.step(near.map(FieldAdvice::write).orElse(available));
    if (near.isPresent()) draft.step(available);
  }

  /// The field that supplied this particular reference.
  private record Reference(String name, EditorResult.NameRule rule) {}

  /// A default has no written field, so its finding points at the element's name.
  private static Optional<Reference> field(
      Explainer explainer, Located at, EditorResult.Kind kind, Finding.Named finding) {
    if (at.member().isEmpty()) {
      String name = finding.reason();
      return Optional.ofNullable(kind.rules().get(name)).map(rule -> new Reference(name, rule));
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
    return Near.single(written, words).map(FieldAdvice::write).orElse(otherwise);
  }

  private static String write(String word) {
    return "Write `" + word + "`.";
  }

  /// Keep short lists in declaration order and point to completion for longer lists.
  static String values(String written, List<String> words) {
    if (words.size() <= 8) return "one of " + quoted(words);
    return new Candidates(words).values(written);
  }

  private static String quoted(List<String> words) {
    return String.join(", ", words.stream().map(word -> "`" + word + "`").toList());
  }
}

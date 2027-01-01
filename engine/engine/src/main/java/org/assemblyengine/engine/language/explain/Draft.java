package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.Explanation.Category;
import org.jspecify.annotations.Nullable;

/// One explanation as it is written: each handler adds what it knows, and [#done] freezes it.
final class Draft {
  private final EditorResult.Diagnostic diagnostic;
  private Category category;
  private String summary;
  private final List<Explanation.Fact> facts = new ArrayList<>();
  private final List<String> details = new ArrayList<>();
  private final List<Explanation.Step> steps = new ArrayList<>();
  // What can be done with the finding's file left as it is, which is all a locked library allows.
  private final List<Explanation.Step> leavingFile = new ArrayList<>();
  private final List<Explanation.Related> related = new ArrayList<>();
  private EditorQuery.@Nullable Range primary;
  private @Nullable String label;
  private final List<Explanation.Fix> fixes = new ArrayList<>();
  private final List<String> references = new ArrayList<>();
  // At most one: the finding this one follows from.
  private final List<Finding> roots = new ArrayList<>();

  /// Starts a draft whose summary is the catalog message until a handler writes a better one.
  Draft(EditorResult.Diagnostic diagnostic, Category category) {
    this.diagnostic = diagnostic;
    this.category = category;
    this.summary = Prose.summary(diagnostic.finding());
  }

  EditorResult.Diagnostic diagnostic() {
    return diagnostic;
  }

  Finding finding() {
    return diagnostic.finding();
  }

  Draft category(Category value) {
    category = value;
    return this;
  }

  Draft summary(String value) {
    summary = value;
    return this;
  }

  Draft fact(String name, String value) {
    facts.add(new Explanation.Fact(name, value));
    return this;
  }

  Draft detail(String text) {
    details.add(text);
    return this;
  }

  /// A next step that changes the file the finding is in.
  Draft step(String text) {
    steps.add(new Explanation.Step(text, Optional.empty()));
    return this;
  }

  /// A next step that leaves the finding's file as it is, since it changes another of the site's
  /// own files or none of them.
  Draft stepElsewhere(String text) {
    leavingFile.add(new Explanation.Step(text, Optional.empty()));
    return step(text);
  }

  /// The part of a step that leaves the finding's file as it is, given in place of the step only
  /// when that file cannot be changed.
  Draft stepIfLocked(String text) {
    leavingFile.add(new Explanation.Step(text, Optional.empty()));
    return this;
  }

  /// A next step that changes the file the finding is in, with the text it would leave there.
  Draft step(String text, String example) {
    steps.add(new Explanation.Step(text, Optional.of(example)));
    return this;
  }

  void primary(EditorQuery.Range range) {
    primary = range;
  }

  void label(String message) {
    label = message;
  }

  Draft related(EditorQuery.Range range, String message) {
    related.add(new Explanation.Related(range, message));
    return this;
  }

  Draft fix(Explanation.Fix fix) {
    fixes.add(fix);
    return this;
  }

  /// Drops each fix that has an edit `refused` picks, and says whether it dropped one.
  boolean withholdFixes(Predicate<Explanation.Edit> refused) {
    return fixes.removeIf(fix -> fix.edits().stream().anyMatch(refused));
  }

  /// Keeps only the steps that leave the finding's file as it is.
  Draft leaveFile() {
    steps.clear();
    steps.addAll(leavingFile);
    return this;
  }

  Draft reference(String path) {
    if (!references.contains(path)) references.add(path);
    return this;
  }

  Draft root(Finding value) {
    roots.clear();
    roots.add(value);
    return this;
  }

  /// The summary as written so far, for a handler that adds a sentence to it.
  String summaryText() {
    return summary;
  }

  /// The first fix offered, which a handler that wrote no step leaves as the step.
  Optional<Explanation.Fix> firstFix() {
    return fixes.stream().findFirst();
  }

  /// Whether a handler has written any next step.
  boolean hasSteps() {
    return !steps.isEmpty();
  }

  /// The finished explanation.
  Explanation done() {
    return new Explanation(
        finding(),
        category,
        summary,
        facts,
        details,
        steps,
        Optional.ofNullable(primary)
            .map(range -> new Explanation.Related(range, label == null ? summary : label)),
        related,
        fixes,
        roots.stream().findFirst(),
        references);
  }
}

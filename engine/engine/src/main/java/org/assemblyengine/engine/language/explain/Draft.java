package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.Explanation.Category;

/// One explanation as it is written: each handler adds what it knows, and [#done] freezes it.
final class Draft {
  private final Finding finding;
  private Category category;
  private String summary;
  private final List<Explanation.Fact> facts = new ArrayList<>();
  private final List<String> details = new ArrayList<>();
  private final List<Explanation.Step> steps = new ArrayList<>();
  private final List<Explanation.Related> related = new ArrayList<>();
  private final List<Explanation.Fix> fixes = new ArrayList<>();
  private final List<String> references = new ArrayList<>();
  // At most one: the finding this one follows from.
  private final List<Finding> roots = new ArrayList<>();

  /// Starts a draft whose summary is the catalog message until a handler writes a better one.
  Draft(Finding finding, Category category) {
    this.finding = finding;
    this.category = category;
    this.summary = finding.message();
  }

  Finding finding() {
    return finding;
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

  Draft step(String text) {
    steps.add(new Explanation.Step(text, Optional.empty()));
    return this;
  }

  Draft step(String text, String example) {
    steps.add(new Explanation.Step(text, Optional.of(example)));
    return this;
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

  /// Puts one step in place of whatever the handlers said to do.
  Draft onlyStep(String text) {
    steps.clear();
    return step(text);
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
        finding,
        category,
        summary,
        facts,
        details,
        steps,
        related,
        fixes,
        roots.stream().findFirst(),
        references);
  }
}

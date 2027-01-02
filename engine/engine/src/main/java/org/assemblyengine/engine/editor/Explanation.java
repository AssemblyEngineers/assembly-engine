package org.assemblyengine.engine.editor;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.Finding;

/// What one finding means to the person or agent who has to act on it: a short summary naming the
/// construct, the requirement and the actual value, the evidence behind it as named facts, what to
/// do next, related places in the designs, and the edits that are safe to offer.
///
/// The finding keeps its code, cause and catalog message; an explanation adds to it and never
/// replaces it. Every fact, candidate and edit comes from the compile that raised the finding:
/// nothing is guessed from a name or offered unless the engine checked it.
///
/// @param finding the finding explained
/// @param category who can resolve it and where
/// @param summary one or two sentences that say what is wrong and why it matters
/// @param facts the evidence, as names and values an agent can read without parsing prose
/// @param details further context: background, consequences and limits of what was checked
/// @param steps what to do next, most direct first
/// @param primary the range at the finding's point and what it shows, when captured
/// @param related other places in the designs that bear on the finding
/// @param fixes tested edits and their confidence when the author must choose
/// @param root the finding this one follows from, when it is a consequence of another
/// @param references documentation for the rule, as paths relative to the repository root
public record Explanation(
    Finding finding,
    Category category,
    String summary,
    List<Fact> facts,
    List<String> details,
    List<Step> steps,
    Optional<Related> primary,
    List<Related> related,
    List<Fix> fixes,
    Optional<Finding> root,
    List<String> references) {
  /// Copies the lists.
  public Explanation {
    facts = List.copyOf(facts);
    details = List.copyOf(details);
    steps = List.copyOf(steps);
    related = List.copyOf(related);
    fixes = List.copyOf(fixes);
    references = List.copyOf(references);
  }

  /// Attach the located stops in report order to the job's single refusal.
  public Explanation withStops(List<Related> stops) {
    if (stops.isEmpty()) return this;
    return new Explanation(
        finding,
        category,
        summary,
        facts,
        details,
        steps,
        Optional.of(stops.getFirst()),
        stops.subList(1, stops.size()),
        fixes,
        root,
        references);
  }

  /// Who can resolve a finding, and so where its next step leads.
  public enum Category {
    /// The design files are wrong, and an edit to them resolves it.
    SOURCE,
    /// A stored snapshot or registry dump is missing, cannot be read or does not fit the site.
    INPUT,
    /// A component or block pack the lock names cannot be loaded or broke its contract; its author
    /// or the lock has to change, not the design.
    COMPONENT,
    /// The site's own files other than designs, such as `ae.lock` or `data/`, need a change.
    ENVIRONMENT,
    /// The engine itself failed; it should be reported with the evidence given.
    ENGINE
  }

  /// One named piece of evidence.
  ///
  /// @param name a stable snake_case name, such as `member` or `expected_type`
  /// @param value its value as text
  public record Fact(String name, String value) {}

  /// A next step and, when it helps, an example of the result written with the design's own names.
  public record Step(String text, Optional<String> example) {}

  /// A place and what it shows.
  public record Related(EditorQuery.Range range, String message) {}

  /// An edit that resolves a finding.
  ///
  /// @param title what the edit does, as an editor lists it
  /// @param effect what the design means once the edit is made
  /// @param edits the text replacements, in one file or several
  /// @param preferred whether it is the one obvious resolution
  /// @param sure the confidence of a tested syntax edit, `certain` or `likely`, absent otherwise
  public record Fix(
      String title, String effect, List<Edit> edits, boolean preferred, Optional<String> sure) {
    /// Copies the edits.
    public Fix {
      edits = List.copyOf(edits);
      if (sure.isPresent() && !sure.get().equals("certain") && !sure.get().equals("likely")) {
        throw new IllegalArgumentException("Expected certain or likely fix confidence.");
      }
    }

    /// An edit governed by the existing semantic fix rules.
    public Fix(String title, String effect, List<Edit> edits, boolean preferred) {
      this(title, effect, edits, preferred, Optional.empty());
    }
  }

  /// One replacement of a code point range by text.
  public record Edit(EditorQuery.Range range, String text) {}
}

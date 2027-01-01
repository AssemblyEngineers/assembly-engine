package org.assemblyengine.engine.language.explain;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation.Category;
import org.assemblyengine.engine.language.explain.Explainer.Located;

/// What the explanation of a finding about a locked library's file says to do. The library's files
/// are held to its fingerprint, so every step and fix that would change one is withheld, whichever
/// handler wrote it. What the site can still do, in its own files or outside them, stays, and the
/// reader is sent to the library's author or to another version.
final class LibraryExplanations {
  // A library that a component carries is locked under the component's id and changes with the
  // component's version, so the words cover both ways of locking one.
  private static final String AUTHOR =
      "Tell the library's author, or lock another version of the library, or of the component that"
          + " carries it. Do not edit the file here: a change to a locked library's file breaks its"
          + " fingerprint.";
  private static final String COMPONENT =
      "Report it to the author of the component that registers the element's kind.";
  private static final String WIDEN =
      "Widen `bounds` in `assembly.ae` if the assembly really is larger.";

  /// What the site can do about a finding whose handler says nothing of it, mostly one explained by
  /// the catalog's remedy, which is worded for a reader who can change the file.
  ///
  /// @param causes the causes it holds for, or none when it holds for every cause of the code
  private record Remedy(Code code, Set<Cause> causes, String step) {
    private Remedy {
      causes = Set.copyOf(causes);
    }

    private Remedy(Code code, String step) {
      this(code, Set.of(), step);
    }

    boolean fits(Finding finding) {
      return code == finding.code() && (causes.isEmpty() || causes.contains(finding.cause()));
    }
  }

  private static final List<Remedy> REMEDIES =
      List.of(
          new Remedy(Code.OUTSIDE_BOUNDS, WIDEN),
          new Remedy(Code.VIEW_OUTSIDE_BOUNDS, WIDEN),
          new Remedy(Code.PLAN_CELLS, Set.of(Cause.OUTSIDE_BOUNDS), WIDEN),
          new Remedy(
              Code.PLAN_CELLS,
              Set.of(Cause.UNLISTED_BLOCK),
              "If the block comes from a mod, select a registry dump fetched from a server with"
                  + " that mod."),
          new Remedy(
              Code.PLAN_CELLS,
              Set.of(Cause.UNKNOWN_CONTENT),
              "Fetch a snapshot that covers the element's cells."),
          new Remedy(
              Code.PLAN_CELLS,
              Set.of(Cause.CLAIMED),
              "Roll back the apply that recorded the claim."),
          new Remedy(
              Code.PLAN_CELLS,
              Set.of(Cause.PROTECTED),
              "If the protection is your own, move or remove it, or name the element in its"
                  + " `allows`."),
          new Remedy(
              Code.PLAN_CELLS,
              Set.of(Cause.BLOCK_ENTITY),
              "Lock a block pack whose `families.json` declares the block with a"
                  + " `default_payload`."),
          new Remedy(Code.PLAN_CELLS, Set.of(Cause.UNDECLARED_FIELD, Cause.FIELD_TYPE), COMPONENT),
          new Remedy(
              Code.PLAN_UNDESCRIBED,
              "Lock a block pack that describes how the block follows its neighbors."),
          new Remedy(
              Code.PLAN_POST,
              Set.of(Cause.UNKNOWN_NEIGHBOR),
              "Fetch a snapshot that reads each cell beside and above the element's walls."),
          new Remedy(
              Code.PLAN_POST,
              Set.of(Cause.UNKNOWN_SHAPE),
              "If the block above the wall is your own, move it, or change it to one whose bottom"
                  + " face is full."),
          new Remedy(
              Code.PLAN_POST,
              Set.of(Cause.UNSETTLED_NEIGHBOR),
              "Add a `cells` element of your own that sets the neighbor (the wall above, or the"
                  + " block beside the wall, such as a stair or a slab) to the state it has."),
          new Remedy(
              Code.PLAN_SUPPORT,
              "Add a `cells` element of your own that sets air where the block that leans on this"
                  + " element stands."),
          new Remedy(
              Code.PLAN_UNCHANGED,
              "Nothing needs fixing when the element is meant to stay as it is."),
          new Remedy(
              Code.PLAN_FILL_SKIPPED, "Review the skipped area against the current snapshot."),
          new Remedy(
              Code.LOWERING,
              Set.of(Cause.NO_GROUND, Cause.UNKNOWN_GROUND),
              "Fetch a snapshot that covers the column."),
          new Remedy(
              Code.LOWERING,
              Set.of(Cause.UNSEEN_GROUND),
              "If an element of your own changes a cell the ground read reaches, move it."),
          new Remedy(
              Code.LOWERING,
              Set.of(Cause.UNSETTLED_FACET, Cause.COMPOSED_UNSETTLED),
              "If an element of your own changes the cells of the element this one reads, move"
                  + " it."),
          new Remedy(
              Code.LOWERING,
              Set.of(
                  Cause.INVALID_PAYLOAD,
                  Cause.MALFORMED_RESOURCE_ID,
                  Cause.MALFORMED_PROPERTY,
                  Cause.MALFORMED_TAG,
                  Cause.MALFORMED_REPORT),
              COMPONENT),
          new Remedy(
              Code.PHYSICAL_COMPONENT,
              "Add elements of your own that support what is unsupported, or join it to ground."),
          new Remedy(
              Code.PHYSICAL_FLOATING_BUILD,
              "Nothing needs fixing when the element is meant to float."),
          new Remedy(
              Code.PHYSICAL_FALLING,
              "Add an element of your own that sets a block that does not fall under the falling"
                  + " block."),
          new Remedy(
              Code.PHYSICAL_LEAF,
              "Add an element of your own that sets a log fewer than 7 steps from the leaf"
                  + " through leaves."),
          new Remedy(
              Code.PHYSICAL_SEAM,
              "Add an element of your own at the seam cell: one of a kind the component's seam"
                  + " condition lists, or one that sets a block the condition lists."),
          new Remedy(
              Code.PHYSICAL_SUPPORT,
              "Add an element of your own that sets the neighbor to a block the role's support"
                  + " condition accepts."),
          new Remedy(
              Code.PHYSICAL_UNCARRIED_SPAN, "Add an element of your own that carries the span."),
          new Remedy(Code.PHYSICAL_EMPTY_SPAN, COMPONENT),
          new Remedy(
              Code.PHYSICAL_SHARED_STRETCH,
              "If the other element is your own, delete it, or shorten it so that each element"
                  + " carries its own part."));

  /// The findings placed at each of the things that clash, with what the site can do about the one
  /// in its own files, which resolves the finding in the library's too. `%s` names those files.
  private static final List<Remedy> CLASHES =
      List.of(
          new Remedy(
              Code.DUPLICATE_ELEMENT,
              "Rename your own block of that name in %s, and update any member of yours that names"
                  + " it."),
          new Remedy(
              Code.OWNS,
              Set.of(Cause.SEVERAL),
              "Remove your own `owns` block of that element from %s."),
          new Remedy(
              Code.DOWNGRADE,
              Set.of(Cause.DUPLICATE_CODE),
              "Remove the repeated code from your own `downgrade` block in %s."),
          new Remedy(
              Code.OVERLAPPING_PROTECTIONS,
              "If your protection in %s is the one that overlaps this one, shrink or move it."),
          new Remedy(
              Code.CONFLICT,
              "If an element of yours in %s sets cells this one also sets, move or shrink it, or"
                  + " change what it sets there."));

  private LibraryExplanations() {}

  /// Turns the explanation of a finding about a library's file, or of one with a fix that would
  /// edit such a file, into one its reader can act on. Any other explanation is left as it is.
  static void apply(Explainer explainer, Draft draft, Located at) {
    boolean withheld = draft.withholdFixes(edit -> library(explainer, edit.range().path()));
    var duplicates = duplicatePaths(explainer, draft.finding());
    if (!withheld
        && !library(explainer, subject(draft.finding(), at))
        && duplicates.stream().noneMatch(path -> library(explainer, path))) return;

    restate(draft);
    String header = explainer.queries().assemblyHeader();
    REMEDIES.stream()
        .filter(remedy -> remedy.fits(draft.finding()))
        .map(Remedy::step)
        .map(step -> step.replace("assembly.ae", header))
        .forEach(draft::stepIfLocked);
    elementStep(explainer, draft, at);
    otherSide(explainer, draft, duplicates);
    draft.leaveFile();
    // With no step of the site's left, no edit of the site's resolves the finding.
    if (!draft.hasSteps()) draft.category(Category.ENVIRONMENT);
    draft.step(AUTHOR);
  }

  private static boolean library(Explainer explainer, String path) {
    return explainer.queries().library(path).isPresent();
  }

  /// The path a finding is about. Those of the reserved solved directory are placed at `world.ae`,
  /// and their names start with the path.
  private static String subject(Finding finding, Located at) {
    boolean namesPath =
        finding.code() == Code.ORPHAN_SOLVED_FILE || finding.code() == Code.RESERVED_PATH_SPELLING;
    return namesPath && finding instanceof Finding.Named named ? named.name() : at.path();
  }

  /// States the findings whose catalog message orders an edit of the locked file without the order.
  private static void restate(Draft draft) {
    if (!(draft.finding() instanceof Finding.Named named)) return;
    if (named.code() == Code.WRITTEN_SOLVED_MEMBER) {
      draft.summary(
          "`"
              + named.name()
              + "` is a solved member, read from its solved file, and the library's design writes"
              + " it.");
    }
    if (named.code() == Code.ORPHAN_SOLVED_FILE) {
      draft.summary(
          "`"
              + named.name()
              + "` is a solved file of a locked library, and no element of the library declares"
              + " it.");
    }
  }

  /// Adds the step that turns on more than the code and the cause: what the element is, or what the
  /// site has written about it.
  private static void elementStep(Explainer explainer, Draft draft, Located at) {
    Finding finding = draft.finding();
    if (finding.code() == Code.PLAN_CELLS && finding.cause() == Cause.NO_BLOCK_ENTITY) {
      // A `cells` element's payload comes from the block pack, any other's from its lowerer.
      boolean cells =
          at.block().filter(block -> block.kind().spelling().equals("cells")).isPresent();
      draft.stepIfLocked(cells ? "Lock the block pack that matches the registry dump." : COMPONENT);
    }
    if (finding.code() == Code.PHYSICAL_MISSING_SEAM && finding instanceof Finding.Named element) {
      // An `owns` block of the site's may have dropped the roles the seams stand on.
      draft.stepIfLocked(
          siteOwns(explainer, element.name())
              .map(path ->
                  "If your `owns` block of `"
                      + element.name()
                      + "` in `"
                      + path
                      + "` leaves out a role the element's seams stand on, list that role in it.")
              .orElse(COMPONENT));
    }
  }

  /// The first of the site's own files with an `owns` block of the element.
  private static Optional<String> siteOwns(Explainer explainer, String element) {
    return explainer.queries().documents().entrySet().stream()
        .filter(file -> !library(explainer, file.getKey()))
        .filter(file ->
            file.getValue().blocks().stream()
                .anyMatch(block ->
                    block.kind().spelling().equals("owns")
                        && block.name().spelling().equals(element)))
        .map(Map.Entry::getKey)
        .findFirst();
  }

  /// A duplicate name has one finding for every declaration taken together.
  private static List<String> duplicatePaths(Explainer explainer, Finding finding) {
    if (finding.code() != Code.DUPLICATE_ELEMENT || !(finding instanceof Finding.Named named)) {
      return List.of();
    }
    return explainer.designNames(named.name()).stream()
        .map(declaration -> declaration.path())
        .toList();
  }

  /// Adds the step for the site's side of a clash, when the other side is in the site's own files.
  private static void otherSide(Explainer explainer, Draft draft, List<String> duplicates) {
    Finding finding = draft.finding();
    List<Remedy> fitting = CLASHES.stream().filter(clash -> clash.fits(finding)).toList();
    // The other side takes every finding of the compile to find, so only a code that has advice
    // about it looks.
    if (fitting.isEmpty()) return;

    List<String> own =
        (duplicates.isEmpty()
                ? explainer.result().findings().stream()
                    .map(EditorResult.Diagnostic::finding)
                    .filter(other -> clashes(finding, other))
                    .map(Finding::place)
                    .filter(Place.Position.class::isInstance)
                    .map(place -> ((Place.Position) place).path())
                : duplicates.stream())
            .filter(path -> !library(explainer, path))
            .distinct()
            .map(path -> "`" + path + "`")
            .toList();
    if (own.isEmpty()) return;

    String files = String.join(" and ", own);
    fitting.forEach(clash -> draft.stepIfLocked(String.format(Locale.ROOT, clash.step(), files)));
  }

  /// Whether two findings are about one clash, as far as their codes, causes and names tell.
  private static boolean clashes(Finding finding, Finding other) {
    if (finding.code() != other.code() || finding.cause() != other.cause()) return false;
    // A conflict names its own contender and an overlap names nothing, so neither pairs by name.
    if (finding.code() == Code.CONFLICT || finding.code() == Code.OVERLAPPING_PROTECTIONS) {
      return true;
    }
    return finding instanceof Finding.Named named
        && other instanceof Finding.Named theirs
        && named.name().equals(theirs.name());
  }
}

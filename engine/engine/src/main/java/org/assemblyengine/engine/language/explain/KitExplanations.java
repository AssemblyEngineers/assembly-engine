package org.assemblyengine.engine.language.explain;

import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.Explanation.Category;
import org.assemblyengine.engine.language.Formatter;

/// What the findings inside a kit mean for its author. A kit is no design file, so no handler that
/// reads a design's blocks applies to one, and these say what a finding means from its cause and
/// the name it gives. A kit that cannot be read as the grammar is explained as any file is.
final class KitExplanations {
  private KitExplanations() {}

  /// Whether a finding is one of a kit's own that is explained here.
  static boolean explains(Finding finding, String path) {
    return finding.code() != Code.SYNTAX && Formatter.isKit(path);
  }

  /// Explains a finding placed in a kit (`AE1004`, `AE2003`, `AE2004` and `AE2600` to `AE2605`).
  static void explain(Draft draft, String path) {
    // A kit lies under `data/`, among the site's files that are not designs.
    draft.category(Category.ENVIRONMENT).fact("kit", path);
    if (!(draft.finding() instanceof Finding.Named named)) return;

    Code code = named.code();
    Cause cause = named.cause();
    String name = named.name();
    draft.fact("name", name);
    if (code == Code.MEMBER) {
      member(draft, cause, name);
    } else if (code == Code.VALUE) {
      value(draft, cause, name);
    } else if (code == Code.KIT_ENTRY) {
      entry(draft, cause, name);
    } else if (code == Code.KIT_BLOCK) {
      block(draft, cause, name);
    } else if (code == Code.KIT_NAME) {
      reference(draft, cause, name);
    } else if (code == Code.KIT_SECTION) {
      section(draft, cause, name);
    } else if (code == Code.KIT_PART) {
      part(draft, cause, name);
    } else if (code == Code.KIT_SURFACE && cause == Cause.INVALID_REQUEST) {
      draft
          .summary("The kit height request is invalid.")
          .step(
              "Use a project-relative kit path, a role and a positive height within the cell budget.");
    } else if (code == Code.KIT_SURFACE) {
      draft
          .summary("The surface `" + name + "` has an invalid set of partial heights.")
          .step(
              "Give each surface one or more distinct blocks at distinct heights strictly between 0 and 1.");
    }
  }

  /// `AE2003`: a key of an entry that is unknown, missing or written more than once.
  private static void member(Draft draft, Cause cause, String name) {
    if (cause == Cause.MISSING) {
      draft
          .summary("An entry of the kit, or a cell of a part, leaves out its `" + name + "`.")
          .step("Add `" + name + "` where the finding is.");
    } else if (cause == Cause.DUPLICATE) {
      draft
          .summary(
              "`" + name + "` is written more than once, so the kit does not say which applies.")
          .step("Keep the `" + name + "` you mean and delete the others.");
    } else {
      draft
          .summary("`" + name + "` is not a key the kit takes here.")
          .step(
              "Remove `"
                  + name
                  + "`, or rename it to a key the entry takes. A legend takes letters from `a` to"
                  + " `z`.");
    }
  }

  /// `AE2004`: a value of another type than its key takes.
  private static void value(Draft draft, Cause cause, String name) {
    if (cause == Cause.QUOTED_WORD) {
      draft
          .summary("`" + name + "` takes a word, which is written without quotes.")
          .step("Remove the quotes.");
      return;
    }
    draft
        .summary("`" + name + "` holds a value of another type than it takes.")
        .step(
            "Write a block string for a role or a slope band, a word for a letter, `role` or"
                + " `else`, an integer for `version` or `bay`, a list of integers for `at`, a list"
                + " of strings for `rows`, a list of records for `cells`, and a record for `roles`"
                + " or `legend`.");
  }

  /// `AE2600`: an entry the file cannot hold, or a version of the format that is not read.
  private static void entry(Draft draft, Cause cause, String name) {
    if (cause == Cause.UNKNOWN_ENTRY) {
      draft
          .summary("A kit has no `" + name + "` entry, so nothing inside it is read.")
          .step("Make it a `brace`, a `section` or a `part`, or remove it.");
    } else if (cause == Cause.NO_KIT) {
      draft
          .summary("The file has no `kit` entry, which names the kit and gives its roles.")
          .step("Add a `kit` entry with `version = 1`, `roles` and `legend`.");
    } else if (cause == Cause.SEVERAL) {
      draft
          .summary("`" + name + "` is a second `kit` entry, and a file holds one.")
          .step("Move its roles and letters into the first `kit` entry and remove it.");
    } else if (cause == Cause.DUPLICATE_NAME) {
      draft
          .summary(
              "`"
                  + name
                  + "` names two entries of one type, or a brace and a role, so a reference to it"
                  + " does not say which it means.")
          .step("Rename all but one of the things called `" + name + "`.");
    } else {
      draft
          .summary(
              "The kit `"
                  + name
                  + "` is written for a version of the kit format this engine does not read.")
          .step(
              "Use version 1 for ordinary kits, version 2 with surfaces, or an engine that reads the file's version.")
          .stepIfLocked("Use an engine that reads the version it was written for.");
    }
  }

  /// `AE2601`: a string that gives no block the kit can use.
  private static void block(Draft draft, Cause cause, String name) {
    if (cause == Cause.MALFORMED_BLOCK) {
      draft
          .summary("`" + name + "` is not written as a block of a kit.")
          .step(
              "Write the block's id, then any properties in brackets with no spaces, such as"
                  + " `minecraft:lantern[hanging=true]`.");
    } else if (cause == Cause.UNLISTED_BLOCK) {
      draft
          .summary("The registry dump the world is compiled with lists no block `" + name + "`.")
          .step("Use a block the dump lists, or select the dump of the server that has this one.")
          .stepIfLocked("Select the dump of the server that has this block, if one does.");
    } else if (cause == Cause.UNDESCRIBED_STATE) {
      draft
          .summary(
              "No locked block pack says how the sides or shape of the block `"
                  + name
                  + "` follow its neighbors, and the string does not give them.")
          .step(
              "Lock a block pack that describes the block, use another block, or write its sides or"
                  + " shape out, such as `minecraft:rail[shape=east_west]`.")
          .stepIfLocked("Lock a block pack that describes the block.");
    } else {
      draft
          .summary(
              "`"
                  + name
                  + "` gives its block a property it does not have, or a value the property does"
                  + " not take.")
          .step("Correct the property, or leave it out to take the block's default.");
    }
  }

  /// `AE2602`: a letter, part or role the kit refers to and does not declare.
  private static void reference(Draft draft, Cause cause, String name) {
    if (cause == Cause.UNDECLARED_LETTER) {
      draft
          .summary("`" + name + "` stands in a row, but the legend gives it no paint.")
          .step("Add `" + name + "` to the `legend`, or write a dot for an empty cell.");
    } else if (cause == Cause.UNDECLARED_PART) {
      draft
          .summary("`else` names `" + name + "`, but the kit has no part of that name.")
          .step("Add the part `" + name + "`, or correct the name.");
    } else {
      draft
          .summary(
              "`"
                  + name
                  + "` names no role of the kit, and a cell of a part takes a role alone while a"
                  + " letter takes a role or a brace.")
          .step("Add `" + name + "` to the `roles`, or correct the name.");
    }
  }

  /// `AE2603`: a section whose grid, position or bay cannot be used.
  private static void section(Draft draft, Cause cause, String name) {
    String section = "The section `" + name + "` ";
    if (cause == Cause.EMPTY_GRID) {
      draft
          .summary(section + "has no row, or its first row is empty, so it draws nothing.")
          .step("Give `rows` a first row with a character for each cell across.");
    } else if (cause == Cause.ROW_LENGTH) {
      draft
          .summary(section + "has a row that is longer or shorter than its first.")
          .step("Make the row as long as the first, using dots for empty cells.");
    } else if (cause == Cause.OUTSIDE_GRID) {
      draft
          .summary(section + "puts the path at a cell its grid does not have.")
          .step("Give `at` a column and a row of the grid, counted from 0 at the top left.");
    } else {
      draft.summary(section + "has a `bay` below 1.").step("Give `bay` a value of 1 or more.");
    }
  }

  /// `AE2604`: a part with two cells at one place, or one that its own `else` leads back to.
  private static void part(Draft draft, Cause cause, String name) {
    if (cause == Cause.DUPLICATE_CELL) {
      draft
          .summary("The part `" + name + "` has two cells at one place.")
          .step("Keep one cell at this place, or move the other.");
    } else {
      draft
          .summary(
              "Following `else` from the part `"
                  + name
                  + "` comes back to it, so the search for a part that fits might never end.")
          .step("End the chain in a part with no `else`.");
    }
  }
}

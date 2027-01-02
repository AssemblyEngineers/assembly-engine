package org.assemblyengine.engine.language.explain;

/// The part of the guide that is the same in every world: the language and the order of work.
///
/// A test compiles each example and breaks each rule, so the page cannot drift from the compiler.
final class GuidePage {
  private static final String FOLDER = "$FOLDER";

  private GuidePage() {}

  /// The rules of the language.
  ///
  /// @param assembly the folder of the designs, or a placeholder when no world is open
  static String language(String assembly) {
    return """
        # How to write a design

        A design is every file that ends in `.ae` in the folder `$FOLDER/`, in its subfolders too. A \
        new file is found by itself. A design file outside that folder is not read. Leave `world.ae` \
        and `$FOLDER/assembly.ae` alone: they hold the setup.

        An element is a kind, a name and members in braces:

        ```
        # A stone floor, 16 by 16 blocks.
        cells floor {
          box = { min = [0, 64, 0] max = [15, 64, 15] }
          block = "minecraft:stone"
        }
        ```

        - Write `name = value`. Put a space or a new line between members, never a comma.
        - Put commas between the items of a list, and none after the last one.
        - Text and block ids have double quotes: `"minecraft:stone"`. Words such as `north` and the \
        names of elements have none.
        - `#` starts a comment.
        - Names have lower case letters, digits and `_`, and start with a letter. Use a name once in \
        the whole assembly, over all files and kinds.
        - Order matters only where two elements of one file share cells.

        A position is `[x, y, z]` in whole blocks of the world, and y is up. A box holds both of its \
        corners, so `min = [0, 64, 0] max = [15, 64, 15]` is one block high. \
        `{ at = [0, 64, 0] size = [16, 1, 16] }` is the same box. Every box has to lie inside the \
        bounds in `$FOLDER/assembly.ae`.

        Two `cells` elements in one file may overlap: the later one takes the shared cells. In two \
        files they conflict, and only `ae plan` reports that. Elements that touch are fine.

        A template is a block to use again. `$` marks what each use fills in, and `each` makes one \
        element for every row:

        ```
        template cells post(at, height = 3) {
          box = { at = $at size = [1, $height, 1] }
          block = "minecraft:oak_log"
        }
        cells corner = post(at = [0, 65, 0])
        cells gate = post(height = 4) {
          each left(at = [6, 65, 0]) {}
          each right(at = [9, 65, 0]) {}
        }
        ```

        This makes `corner`, `gate_left` and `gate_right`. The language has no loops, conditions or \
        calculations.
        """
        .replace(FOLDER, assembly);
  }

  /// The commands in the order of work.
  static String work(String assembly) {
    return """
        # Order of work

        1. `ae guide <kind>` shows every member of a kind. Read it before you use the kind.
        2. `ae query` prints the blocks of a stored snapshot. Check the height of the ground there \
        instead of guessing it.
        3. Write the design in `$FOLDER/`.
        4. `ae fmt` rewrites the design files in their usual layout.
        5. `ae validate` checks the designs. Repair what it reports and run it again.
        6. `ae solve` computes the members that a solver fills in, for the kinds that have some. Its \
        result waits for review.
        7. `ae plan` lists every block that would change. It writes a plan into the world folder and \
        changes nothing on a server.
        8. `ae render` draws a plan.
        9. `ae apply` changes the blocks on the server, and `ae rollback` takes that back. An agent \
        leaves both to a person.

        Every command explains its options with `--help`, and `ae explain <code>` explains a finding.
        """
        .replace(FOLDER, assembly);
  }

  /// What to do in a folder that belongs to no world.
  static String newWorld() {
    return """
        This folder is not part of a world. `ae world create --help` shows how to start one. In a \
        world, the guide also lists the kinds of its extensions.
        """;
  }
}

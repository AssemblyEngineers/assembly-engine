package org.assemblyengine.engine.language.explain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/// The meaning of the kernel's block types and members, with examples for editor hover.
final class KernelDocs {
  private KernelDocs() {}

  /// A kernel block type's purpose, where it may appear, its members and an example.
  ///
  /// @param summary what a block of the type does
  /// @param allowed which files may hold it
  /// @param members each member's meaning, in declaration order
  /// @param example a short valid block
  record Block(String summary, String allowed, Map<String, String> members, String example) {
    Block {
      members = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(members));
    }
  }

  /// The documentation of a kernel block type.
  static Optional<Block> block(String kind) {
    return Optional.ofNullable(
        switch (kind) {
          case "site" -> SITE;
          case "cells" -> CELLS;
          case "protection" -> PROTECTION;
          case "owns" -> OWNS;
          case "downgrade" -> DOWNGRADE;
          case "view" -> VIEW;
          case "settings" -> SETTINGS;
          default -> null;
        });
  }

  /// The meaning of a box's own members.
  static Map<String, String> box() {
    return BOX;
  }

  /// The meaning of a part element's kernel members.
  static Map<String, String> part() {
    return PART;
  }

  private static Map<String, String> members(String... pairs) {
    var members = new LinkedHashMap<String, String>();
    for (int i = 0; i < pairs.length; i += 2) members.put(pairs[i], pairs[i + 1]);
    return members;
  }

  private static final Map<String, String> BOX =
      members(
          "min",
          "The lowest corner, `[x, y, z]`. Each coordinate is at or below `max`'s.",
          "max",
          "The highest corner, `[x, y, z]`. The box holds every cell between the two"
              + " corners, both included.",
          "at",
          "The lowest corner, `[x, y, z]`, when the box gives its extent with `size`.",
          "size",
          "The positive number of cells on each axis, `[x, y, z]`, starting at `at`.");

  private static final Map<String, String> PART =
      members(
          "on", "The host: the name of the element whose sweep has the slot this part binds to.",
          "slot", "The name of the host's slot this part binds to.");

  private static final Block SITE =
      new Block(
          "Declares the original format: the language version it is written in, the dimension it builds in"
              + " and the box of cells a plan may write. The original header has exactly one such block.",
          "`site.ae`, exactly once",
          members(
              "language",
              "The language version, which must be `1`.",
              "dimension",
              "The dimension the assembly is in, as a resource id such as"
                  + " `\"minecraft:overworld\"`. A stored snapshot must be of this dimension.",
              "bounds",
              "A box: the only cells any plan of this assembly may write.",
              "uses",
              "Optional. The ids of the locked components whose element kinds the design"
                  + " files may use, such as `[\"example.pulses\"]`."),
          "site hall {\n  language = 1\n  dimension = \"minecraft:overworld\"\n"
              + "  bounds = { min = [0, 0, 0] max = [15, 15, 15] }\n}");

  private static final Block CELLS =
      new Block(
          "Fills a box of cells with one block. It is the kernel's own element: other elements"
              + " cannot read it, since it publishes no facets or features. Where this element shares"
              + " cells with another structure element in the same design file, the one written"
              + " later takes them; with one in another file, the two conflict. An element that"
              + " sets air, earth or an envelope there gives the cells up to this element,"
              + " wherever it is written.",
          "design files",
          members(
              "box", "A box: the cells the element fills.",
              "block",
                  "The block that fills them, as a resource id such as"
                      + " `\"minecraft:stone\"`. With a registry selected, the plan checks it exists.",
              "adopt",
                  "Optional. The word `in_place` adopts the cells that already hold the block,"
                      + " so the plan confirms them instead of writing them.",
              "properties",
                  "Optional. The block's state: each member names a property of the block and gives"
                      + " its value, as a word or a whole number, such as `facing = north`. A"
                      + " property left out keeps the value the registry dump gives as its default."
                      + " For a block two cells tall, such as a door, the plan writes both halves,"
                      + " and the `half` property need not be given. Properties the block pack's"
                      + " connection rules predict, such as a fence's sides, are set by the plan."),
          "cells floor {\n  box = { min = [0, 0, 0] max = [15, 0, 15] }\n"
              + "  block = \"minecraft:stone\"\n}");

  private static final Block PROTECTION =
      new Block(
          "Marks a box of cells that no plan may write, except for the elements its `allows` member"
              + " names.",
          "design files",
          members(
              "box",
              "A box: the cells no plan may write.",
              "allows",
              "Optional. The names of the `cells` and extension elements that may write in the"
                  + " box, such as `[north_pulse]`. Every other element is held out, including"
                  + " what a named element carries, requires or is composed with. The server is"
                  + " not told of a protection with this member, so it guards only the plans of"
                  + " this assembly. Two protections that both have it may share cells."),
          "protection well {\n  box = { min = [4, 0, 4] max = [6, 3, 6] }\n}");

  private static final Block OWNS =
      new Block(
          "Says which roles an element composes under. Its name is the name of the element it"
              + " describes, so it does not count as a second block of that name.",
          "design files",
          members(
              "roles",
              "The roles the element composes, such as `[\"core:base\"]`: `core:base`"
                  + " or a role a used component registers, each once."),
          "owns floor {\n  roles = [\"core:base\"]\n}");

  private static final Block DOWNGRADE =
      new Block(
          "Turns one downgradable finding of an element into a warning, with the reason the"
              + " design is as intended. Its name is the name of the element it describes.",
          "design files",
          members(
              "code",
                  "The finding code to downgrade; only `AE4090`, `AE4170`, `AE4171`, `AE4173`"
                      + " and `AE5009` are downgradable.",
              "reason",
                  "Why the element is as the design means it to be. The plan records it,"
                      + " so it must not be blank."),
          "downgrade pulse {\n  code = \"AE4170\"\n  reason = \"The far end meets the next"
              + " stage.\"\n}");

  private static final Block SETTINGS =
      new Block(
          "Holds the settings of one group that a component declares, which hold for the whole"
              + " assembly. Its name is the group's, and its members are the settings the group"
              + " declares, so hover a member to see its type. An assembly writes at most one block for"
              + " a group, and a library writes none.",
          "the assembly's design files",
          members(),
          "settings transport {\n  min_radius = 48\n}");

  private static final Block VIEW =
      new Block(
          "Names a view that `ae render` draws of the plan: a box of cells and the direction it"
              + " looks from.",
          "design files",
          members(
              "look", "The direction to look from: the word `top` or `iso`.",
              "box", "A box: the cells the view frames."),
          "view overview {\n  look = iso\n  box = { min = [0, 0, 0] max = [15, 15, 15] }\n}");
}

package org.assemblyengine.engine.language.explain;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.editor.EditorQuery.HoverDoc;
import org.assemblyengine.engine.editor.EditorQuery.HoverSection;
import org.assemblyengine.engine.kit.KitForm;

/// What the entries of a kit hold and what their keys and those of a cell take, in the words of the
/// kit format.
final class KitDocs {
  /// The type and the meaning of a key.
  private record Key(String type, String meaning) {}

  private static final Map<String, String> ENTRIES =
      Map.of(
          "kit",
          "The kit: the blocks its roles name and the letters that the rows of its sections are drawn"
              + " with. A file holds one.",
          "brace",
          "A block for each slope band of a run. A cell painted with a brace takes the block of the"
              + " band the path climbs at there.",
          "section",
          "A cross-section of a path, drawn as it is seen looking along the path. Each character of"
              + " its rows is a cell: a dot is empty, and a letter is painted as the legend says.",
          "part",
          "A small stamp of cells, each placed by how far forward, up and right of the placing point"
              + " it lies.");

  private static final Map<String, Key> KEYS =
      Map.ofEntries(
          Map.entry(
              "kit.version",
              new Key("integer", "Use 1 for ordinary kits and 2 for kits with surfaces.")),
          Map.entry(
              "kit.surfaces",
              new Key("record of lists", "Partial block heights for existing roles in version 2.")),
          Map.entry(
              "kit.roles",
              new Key("record of block strings", "A name for each block the kit builds with.")),
          Map.entry(
              "kit.legend",
              new Key(
                  "record of words",
                  "A letter from `a` to `z` for each role or brace that rows are drawn with.")),
          Map.entry(
              "brace.flat", new Key("block string", "The block where the path does not climb.")),
          Map.entry(
              "brace.gentle",
              new Key(
                  "block string",
                  "The block where the path rises less than half as far as it runs.")),
          Map.entry(
              "brace.diagonal",
              new Key(
                  "block string",
                  "The block where the path rises from half to twice as far as it runs.")),
          Map.entry(
              "brace.steep",
              new Key(
                  "block string",
                  "The block where the path rises more than twice as far as it runs.")),
          Map.entry(
              "section.bay",
              new Key(
                  "integer",
                  "How many blocks a preview repeats the section over. It changes nothing that is"
                      + " built.")),
          Map.entry(
              "section.at",
              new Key(
                  "list of two integers",
                  "The cell that lies on the path, as its column and row counted from 0 at the top"
                      + " left.")),
          Map.entry(
              "section.rows",
              new Key(
                  "list of strings",
                  "The rows of the cross-section, the top one first and each from left to right.")),
          Map.entry(
              "part.cells",
              new Key(
                  "list of records",
                  "The cells of the stamp, each with its offset as `at` and its role as `role`.")),
          Map.entry(
              "part.else",
              new Key("word, optional", "The part to use where this one does not fit.")),
          Map.entry(
              "cell.at",
              new Key("list of three integers", "How far forward, up and right the cell lies.")),
          Map.entry("cell.role", new Key("word", "The role whose block the cell takes.")));

  private KitDocs() {}

  /// The type of a key of an entry, or of a cell for the entry `cell`.
  static String type(String entry, String key) {
    Key found = KEYS.get(entry + "." + key);
    return found == null ? "" : found.type();
  }

  /// What an entry type holds, with its keys.
  static HoverDoc entry(String entry) {
    List<String> keys =
        KitForm.keys(entry).stream()
            .map(key -> "`" + key + "` (" + type(entry, key) + "): " + meaning(entry, key))
            .toList();
    return doc(entry + " <name> { ... }", ENTRIES.getOrDefault(entry, ""), "Keys", keys);
  }

  /// What a key of an entry takes and means.
  static HoverDoc key(String entry, String key) {
    return new HoverDoc(
        key + " = " + type(entry, key),
        meaning(entry, key),
        List.of(),
        Optional.empty(),
        List.of(),
        List.of());
  }

  private static String meaning(String entry, String key) {
    Key found = KEYS.get(entry + "." + key);
    return found == null ? "" : found.meaning();
  }

  /// A hover with one list under a heading.
  private static HoverDoc doc(String title, String summary, String heading, List<String> items) {
    return new HoverDoc(
        title,
        summary,
        List.of(new HoverSection(heading, items)),
        Optional.empty(),
        List.of(),
        List.of());
  }
}

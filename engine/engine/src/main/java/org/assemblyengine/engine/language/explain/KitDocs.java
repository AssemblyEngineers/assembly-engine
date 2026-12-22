package org.assemblyengine.engine.language.explain;

import java.util.Map;

/// What the keys of a kit's entries and cells take, in the words of the kit format.
final class KitDocs {
  private static final Map<String, String> TYPES =
      Map.ofEntries(
          Map.entry("kit.version", "integer"),
          Map.entry("kit.roles", "record of block strings"),
          Map.entry("kit.legend", "record of words"),
          Map.entry("brace.flat", "block string"),
          Map.entry("brace.gentle", "block string"),
          Map.entry("brace.diagonal", "block string"),
          Map.entry("brace.steep", "block string"),
          Map.entry("section.bay", "integer"),
          Map.entry("section.at", "list of two integers"),
          Map.entry("section.rows", "list of strings"),
          Map.entry("part.cells", "list of records"),
          Map.entry("part.else", "word, optional"),
          Map.entry("cell.at", "list of three integers"),
          Map.entry("cell.role", "word"));

  private KitDocs() {}

  /// The type of a key of an entry, or of a cell for the entry `cell`.
  static String type(String entry, String key) {
    return TYPES.getOrDefault(entry + "." + key, "");
  }
}

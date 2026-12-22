package org.assemblyengine.engine.kit;

import java.util.ArrayList;
import java.util.List;

/// The entries a kit can hold and the keys of each, as [KitReader] takes them, for what offers or
/// describes them.
public final class KitForm {
  private KitForm() {}

  /// The types of entry, in code point order.
  public static List<String> entries() {
    return List.of("brace", "kit", "part", "section");
  }

  /// The keys of an entry of a type, in the order the reader lists them, none for another type.
  public static List<String> keys(String entry) {
    return switch (entry) {
      case "kit" -> KitReader.KIT_KEYS;
      case "brace" -> KitReader.BRACE_KEYS;
      case "section" -> SectionReader.KEYS;
      case "part" -> {
        var keys = new ArrayList<>(PartReader.REQUIRED);
        keys.addAll(PartReader.OPTIONAL);
        yield List.copyOf(keys);
      }
      default -> List.of();
    };
  }

  /// The keys of a cell of a part.
  public static List<String> cellKeys() {
    return PartReader.CELL_KEYS;
  }
}

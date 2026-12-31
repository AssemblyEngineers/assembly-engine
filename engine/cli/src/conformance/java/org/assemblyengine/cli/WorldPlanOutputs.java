package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/// Project only the public names and paths in original plan command expectations. The original
/// cases still fix exact diagnostic text, positions, ordering, status, and the other output.
final class WorldPlanOutputs {
  private static final Pattern ID = Pattern.compile("p-([0-9a-f]{16})");
  private static final Map<String, String> IDS = ids();

  private WorldPlanOutputs() {}

  /// The ordinary commands have no complete golden directory. Pin each distinct manifest identity
  /// to its original case, including equal IDs when two cases must publish identical plans.
  private static Map<String, String> ids() {
    var table = new LinkedHashMap<String, String>();
    Path source =
        Path.of(System.getProperty("assembly.fixtureRoot"), "worlds", "plan-case-ids.txt");
    try {
      for (var line : CaseFiles.lines(source)) {
        if (!line.matches("[0-9a-f]{16} [0-9a-f]{16}")
            || table.putIfAbsent(line.substring(0, 16), line.substring(17)) != null)
          throw new IllegalArgumentException("Invalid plan identity: " + line);
      }
    } catch (IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
    return Map.copyOf(table);
  }

  /// Paths in findings become visible world paths, while extension data values stay local.
  static String project(String text) {
    return ID.matcher(text)
        .replaceAll(match -> "p-" + IDS.getOrDefault(match.group(1), match.group(1)))
        .replace(".ae/", ".ae-world/")
        .replaceAll("(?<= )index/", ".ae-world/ownership/")
        .replaceAll("(?<= )receipts(?=[: /])", ".ae-world/history/entries")
        .replaceAll("(?<= )data/", "bay/data/")
        .replaceAll("(?<= )([a-z_]+[.]ae)(?=[: ])", "bay/$1")
        .replaceAll("(?<=\"path\":\")([a-z_]+[.]ae)", "bay/$1")
        .replaceAll("(?<=\"name\":\")([a-z_]+)", "bay.$1")
        .replaceAll(
            "(The cells of |The element |The solved data for |The post of a wall |"
                + "The downgrade for |No element carries this span of )([a-z_]+)",
            "$1bay.$2")
        .replaceAll("(?<=: )([a-z_]+)(?= wrote nothing| carries the same stretch)", "bay.$1");
  }
}

package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;

/// Check the additional refusal evidence against the named transactions, including supports,
/// confirmations and the later write over a released position.
final class WorldRollbackEvidence {
  private WorldRollbackEvidence() {}

  static String output(Path directory, Map<String, byte[]> original, String text) {
    String message = WorldHistoryCases.paths(text);
    if (text.contains("render_changed")) {
      message = message.replace(WorldHistoryCases.LEGACY, ".ae-world/plans/");
    }
    if (!text.startsWith("AE6009") || !text.endsWith("\n")) return message;
    return switch (directory.getFileName().toString()) {
      case "refused-touched", "refused-touched-index-refused" ->
          message + writes(original, 2, "touched");
      case "refused-claimed" -> message + writes(original, 2, "claimed bay.paint");
      case "refused-later-stage" -> message + writes(original, 2, "later_stage");
      case "refused-released-touched" -> message + writes(original, 4, "touched bay.floor");
      case "refused-index-only-touched" ->
          message
              + blockers(
                  4,
                  "touched bay.footing",
                  List.of("[0,-2,0]", "[1,-2,0]", "[0,-1,0]", "[1,-1,0]"));
      case "settled-dependent" -> message + blockers(2, "dependent", List.of("[7,0,1]"));
      default -> message;
    };
  }

  private static String writes(Map<String, byte[]> original, int number, String reason) {
    String path = "receipts/" + id(number) + "/request.json";
    var request =
        (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(original.get(path))).value();
    var units = (JsonArray) request.members().get("units");
    var cells =
        units.elements().stream()
            .flatMap(unit -> ((JsonArray) unit).elements().stream())
            .map(cell -> (JsonArray) ((JsonObject) cell).members().get("at"))
            .sorted(
                Comparator.comparingLong((JsonArray at) -> coordinate(at, 1))
                    .thenComparingLong(at -> coordinate(at, 2))
                    .thenComparingLong(at -> coordinate(at, 0)))
            .map(at ->
                "[" + coordinate(at, 0) + "," + coordinate(at, 1) + "," + coordinate(at, 2) + "]")
            .toList();
    return blockers(number, reason, cells);
  }

  private static long coordinate(JsonArray at, int axis) {
    return ((JsonInteger) at.elements().get(axis)).value();
  }

  private static String blockers(int number, String reason, List<String> cells) {
    String receipt = id(number);
    var text = new StringBuilder();
    for (String cell : cells) {
      text.append(receipt)
          .append(" bay minecraft:overworld ")
          .append(cell)
          .append(" ")
          .append(reason)
          .append("\n");
    }
    return text.append("Undo ").append(receipt).append(" first.\n").toString();
  }

  private static String id(int number) {
    return "r-%012d".formatted(number);
  }
}

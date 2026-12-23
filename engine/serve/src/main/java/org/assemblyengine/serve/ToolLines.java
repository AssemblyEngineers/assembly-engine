package org.assemblyengine.serve;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Checks range lines at the worker boundary, so that no client measures against a line outside the
/// limits it was promised. The front does not know a tool's declarations, so whether a range is
/// declared is left to the worker.
final class ToolLines {
  private static final Set<String> MEMBERS = Set.of("range", "start", "cells");
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
  private static final int MAX_CELLS = 65_536;
  private static final long WORLD = 30_000_000;

  private ToolLines() {}

  /// Whether a state has no `lines`, or lines of the closed shape, one to a range, within the
  /// limits.
  static boolean valid(JsonObject state) {
    JsonValue lines = state.members().get("lines");
    return lines == null || (lines instanceof JsonArray array && together(array.elements()));
  }

  /// The lines of one state name each range once and have at most `MAX_CELLS` cells together.
  private static boolean together(List<JsonValue> lines) {
    var ranges = new LinkedHashSet<String>();
    int total = 0;
    for (JsonValue value : lines) {
      if (!(value instanceof JsonObject line)
          || !line.members().keySet().equals(MEMBERS)
          || !(line.members().get("range") instanceof JsonString(String range))
          || !ranges.add(range)
          || !(line.members().get("start") instanceof JsonInteger(long start))
          || !(line.members().get("cells") instanceof JsonArray(List<JsonValue> cells))
          || !line(range, start, cells)) {
        return false;
      }
      // A line by itself is within the limit, so the total cannot overflow before it is refused.
      total += cells.size();
      if (total > MAX_CELLS) {
        return false;
      }
    }
    return true;
  }

  /// A line has a name, at least one cell and a signed 64-bit station for its last one.
  private static boolean line(String range, long start, List<JsonValue> cells) {
    return NAME.matcher(range).matches()
        && !cells.isEmpty()
        && cells.size() <= MAX_CELLS
        && start <= Long.MAX_VALUE - (cells.size() - 1)
        && cells(cells);
  }

  /// Each cell is one of the world, and can come after the one before it.
  private static boolean cells(List<JsonValue> cells) {
    for (int index = 0; index < cells.size(); index++) {
      if (!cell(cells.get(index))
          || (index > 0 && !follows(cells.get(index - 1), cells.get(index)))) {
        return false;
      }
    }
    return true;
  }

  /// A cell is exactly three integers within the world's distance of 0.
  private static boolean cell(JsonValue value) {
    return value instanceof JsonArray cell
        && cell.elements().size() == 3
        && cell.elements().stream()
            .allMatch(axis -> axis instanceof JsonInteger(long at) && at >= -WORLD && at <= WORLD);
  }

  /// Whether a cell can come next after another: it is another cell, at most 1 away in x and in z.
  /// Both are cells of the world, so their differences cannot overflow.
  private static boolean follows(JsonValue before, JsonValue after) {
    return !before.equals(after) && near(before, after, 0) && near(before, after, 2);
  }

  private static boolean near(JsonValue before, JsonValue after, int axis) {
    return Math.abs(coordinate(after, axis) - coordinate(before, axis)) <= 1;
  }

  private static long coordinate(JsonValue cell, int axis) {
    return ((JsonInteger) ((JsonArray) cell).elements().get(axis)).value();
  }
}

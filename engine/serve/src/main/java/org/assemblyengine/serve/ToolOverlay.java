package org.assemblyengine.serve;

import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.jspecify.annotations.Nullable;

/// Checks drawing-only marks, and any range lines beside them, at the worker boundary before any
/// handle-bearing state reaches clients.
final class ToolOverlay {
  private static final Set<String> STYLES = Set.of("guide", "proposed", "warning");
  private static final Set<String> LINE = Set.of("type", "points", "style");
  private static final Set<String> OUTLINE = Set.of("type", "points", "closed", "style");
  private static final Set<String> COLUMN = Set.of("type", "x", "z", "fromY", "toY", "style");

  private ToolOverlay() {}

  /// Validates every worker message that carries session handles.
  static boolean valid(Messages.Sent message) {
    return switch (message) {
      case Messages.Response response -> validState(response.content());
      case Messages.Notice notice ->
          notice.params().value().map(ToolOverlay::validState).orElse(true);
    };
  }

  private static boolean validState(JsonValue value) {
    return !(value instanceof JsonObject state)
        || !state.members().containsKey("handles")
        || (valid(state) && ToolLines.valid(state));
  }

  /// A sequence preview is drawing-only and can never carry a handle change or an edit.
  static boolean validSequencePreview(JsonValue value, @Nullable String session) {
    if (!(value instanceof JsonObject state)
        || !(state.members().get("session") instanceof JsonString(String id))
        || !id.equals(session)
        || !valid(state)) {
      return false;
    }
    if (!state.members().containsKey("text")) return state.members().size() == 2;
    return state.members().size() == 3
        && state.members().get("text") instanceof JsonString(String text)
        && !text.isEmpty()
        && text.codePointCount(0, text.length()) <= 200
        && text.indexOf('\r') < 0
        && text.indexOf('\n') < 0;
  }

  /// Requires an explicit ordered overlay even when the tool draws nothing.
  static boolean valid(JsonObject state) {
    return state.members().get("overlay") instanceof JsonArray overlay
        && overlay.elements().stream().allMatch(ToolOverlay::mark);
  }

  /// Distinguishes the three closed wire variants and checks their coordinate constraints.
  private static boolean mark(JsonValue value) {
    if (!(value instanceof JsonObject mark)
        || !(mark.members().get("type") instanceof JsonString(String type))
        || !(mark.members().get("style") instanceof JsonString(String style))
        || !STYLES.contains(style)) {
      return false;
    }
    return switch (type) {
      case "line" -> mark.members().keySet().equals(LINE) && points(mark, 2);
      case "outline" ->
          mark.members().keySet().equals(OUTLINE)
              && mark.members().get("closed") instanceof JsonBoolean
              && points(mark, 3);
      case "column" ->
          mark.members().keySet().equals(COLUMN)
              && mark.members().get("x") instanceof JsonInteger
              && mark.members().get("z") instanceof JsonInteger
              && mark.members().get("fromY") instanceof JsonInteger(long from)
              && mark.members().get("toY") instanceof JsonInteger(long to)
              && from <= to;
      default -> false;
    };
  }

  /// Every vertex consists of exactly three signed integer cell coordinates.
  private static boolean points(JsonObject mark, int minimum) {
    if (!(mark.members().get("points") instanceof JsonArray points)
        || points.elements().size() < minimum) {
      return false;
    }
    return points.elements().stream()
        .allMatch(value ->
            value instanceof JsonArray point
                && point.elements().size() == 3
                && point.elements().stream().allMatch(JsonInteger.class::isInstance));
  }
}

package org.assemblyengine.serve;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.jspecify.annotations.Nullable;

/// The parameters of an `ae/job/start` that starts a survey, read as far as their shape. A worker
/// with authoring parts and one without refuse by the same shape.
///
/// @param component the id of the component whose survey is named
/// @param survey the survey's name
/// @param boxes the boxes in the order of the request
/// @param settings the value of each given setting, an integer or a text
/// @param path the design file for new elements
/// @param snapshot the snapshot the request names, if it names one
/// @param written the parameters as given, which tell one request from another
public record SurveyParams(
    String component,
    String survey,
    List<EditorResult.Box> boxes,
    Map<String, JsonValue> settings,
    String path,
    Optional<String> snapshot,
    JsonObject written) {
  private static final Set<String> MEMBERS =
      Set.of("component", "survey", "boxes", "settings", "path", "snapshot", "assembly");
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
  private static final Pattern SNAPSHOT = Pattern.compile("[0-9a-f]{64}");
  private static final int MAX_BOXES = 64;
  private static final int MAX_SETTINGS = 32;

  /// Copies the lists.
  public SurveyParams {
    boxes = List.copyOf(boxes);
    settings = Map.copyOf(settings);
  }

  /// Whether the parameters of a start are meant for a survey, whatever their shape.
  public static boolean names(JsonValue params) {
    return params instanceof JsonObject(var members) && members.containsKey("survey");
  }

  /// A world start names the initialized assembly. Original sites omit the member.
  public Optional<String> assembly() {
    return written.members().get("assembly") instanceof JsonString(String name)
        ? Optional.of(name)
        : Optional.empty();
  }

  /// The parameters, or empty when their shape is not a survey's.
  public static Optional<SurveyParams> read(JsonValue params) {
    if (!(params instanceof JsonObject object) || !MEMBERS.containsAll(object.members().keySet())) {
      return Optional.empty();
    }
    var members = object.members();
    if (!validAssembly(members)) return Optional.empty();
    if (!(members.get("component") instanceof JsonString(String component))
        || component.isEmpty()
        || !(members.get("survey") instanceof JsonString(String survey))
        || !NAME.matcher(survey).matches()
        || !(members.get("path") instanceof JsonString(String path))
        || path.isEmpty()) return Optional.empty();

    var boxes = boxes(members.get("boxes"));
    var settings = settings(members.get("settings"));
    var snapshot = Optional.ofNullable(members.get("snapshot"));
    boolean otherSnapshot =
        snapshot
            .filter(value ->
                !(value instanceof JsonString(String hex) && SNAPSHOT.matcher(hex).matches()))
            .isPresent();
    if (boxes.isEmpty() || settings.isEmpty() || otherSnapshot) return Optional.empty();
    return Optional.of(
        new SurveyParams(
            component,
            survey,
            boxes.orElseThrow(),
            settings.orElseThrow(),
            path,
            snapshot.map(value -> ((JsonString) value).value()),
            object));
  }

  private static boolean validAssembly(Map<String, JsonValue> members) {
    return !members.containsKey("assembly")
        || (members.get("assembly") instanceof JsonString(String name)
            && NAME.matcher(name).matches());
  }

  /// From 1 to 64 boxes, none with a coordinate of `min` above that of `max`.
  private static Optional<List<EditorResult.Box>> boxes(@Nullable JsonValue value) {
    if (!(value instanceof JsonArray(List<JsonValue> items))
        || items.isEmpty()
        || items.size() > MAX_BOXES) return Optional.empty();
    var boxes = new ArrayList<EditorResult.Box>(items.size());
    for (JsonValue item : items) {
      if (!(item instanceof JsonObject(var corners)) || corners.size() != 2) {
        return Optional.empty();
      }
      var min = point(corners.get("min"));
      var max = point(corners.get("max"));
      if (min.isEmpty() || max.isEmpty()) return Optional.empty();
      long[] low = min.orElseThrow();
      long[] high = max.orElseThrow();
      if (low[0] > high[0] || low[1] > high[1] || low[2] > high[2]) return Optional.empty();
      boxes.add(new EditorResult.Box(low[0], low[1], low[2], high[0], high[1], high[2]));
    }
    return Optional.of(boxes);
  }

  /// A corner from an array of its three coordinates.
  private static Optional<long[]> point(@Nullable JsonValue value) {
    if (value instanceof JsonArray(List<JsonValue> items)
        && items.size() == 3
        && items.get(0) instanceof JsonInteger(long x)
        && items.get(1) instanceof JsonInteger(long y)
        && items.get(2) instanceof JsonInteger(long z)) {
      return Optional.of(new long[] {x, y, z});
    }
    return Optional.empty();
  }

  /// At most 32 settings by name, each an integer or a text that is not empty.
  private static Optional<Map<String, JsonValue>> settings(@Nullable JsonValue value) {
    if (!(value instanceof JsonObject(var given)) || given.size() > MAX_SETTINGS) {
      return Optional.empty();
    }
    boolean shaped =
        given.entrySet().stream()
            .allMatch(entry ->
                NAME.matcher(entry.getKey()).matches()
                    && (entry.getValue() instanceof JsonInteger
                        || (entry.getValue() instanceof JsonString(String text)
                            && !text.isEmpty())));
    return shaped ? Optional.of(given) : Optional.empty();
  }
}

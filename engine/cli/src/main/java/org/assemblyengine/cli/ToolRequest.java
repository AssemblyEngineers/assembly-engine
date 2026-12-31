package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.BoxInput;
import org.assemblyengine.authoring.api.GestureInput;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.space.Position;

/// A typed tool message, before the worker resolves its binding or session.
sealed interface ToolRequest {
  /// The three operations that name a point.
  enum PointOperation {
    MOVE,
    INSERT,
    REMOVE
  }

  /// A retained element selected by its path and client position.
  record Target(String path, int line, int character, Optional<String> snapshot) {}

  /// Opens a session on an existing element.
  record Begin(String component, String tool, Target target) implements ToolRequest {}

  /// Opens a session on a new element.
  record Scratch(
      String component,
      String tool,
      String path,
      String kind,
      String name,
      Optional<String> snapshot)
      implements ToolRequest {}

  /// Identifies a point within the session's state.
  record PointKey(String session, String handle, long index) {}

  /// Moves a point.
  record Move(PointKey key, Point position) implements ToolRequest {}

  /// Inserts a point.
  record Insert(PointKey key, Point position) implements ToolRequest {}

  /// Removes a point.
  record Remove(PointKey key) implements ToolRequest {}

  /// Replaces a declared ordered element selection.
  record Pick(String session, String pick, List<String> elements) implements ToolRequest {}

  /// Replaces a declared numeric interval using exact endpoint spellings.
  record Range(String session, String range, String from, String to) implements ToolRequest {}

  /// A draft asks for a drawing. A placement submits a completed gesture.
  enum GestureOperation {
    PREVIEW,
    PLACE
  }

  /// All whole-cell coordinates of one draft or completed gesture.
  record Gesture(
      String session, GestureInput input, List<Integer> explicitHeights, GestureOperation operation)
      implements ToolRequest {
    boolean preview() {
      return operation == GestureOperation.PREVIEW;
    }

    /// The input's wire discriminator, also used in request refusals.
    String type() {
      return switch (input) {
        case BoxInput _ -> "box";
        case SequenceInput _ -> "sequence";
      };
    }
  }

  /// Commits a session.
  record Commit(String session) implements ToolRequest {}

  /// Cancels a session.
  record Cancel(String session) implements ToolRequest {}

  /// Reads one operation's parameters, refusing a missing or mistyped part.
  static Optional<ToolRequest> read(String method, JsonValue value) {
    if (!(value instanceof JsonObject params)) {
      return Optional.empty();
    }
    return switch (method) {
      case "ae/tool/begin" -> begin(params);
      case "ae/tool/scratch" -> scratch(params);
      case "ae/tool/move" -> point(PointOperation.MOVE, params);
      case "ae/tool/insert" -> point(PointOperation.INSERT, params);
      case "ae/tool/remove" -> point(PointOperation.REMOVE, params);
      case "ae/tool/pick" -> pick(params);
      case "ae/tool/range" -> range(params);
      case "ae/tool/gesture" -> gesture(params, GestureOperation.PLACE);
      case "ae/tool/preview-sequence" -> gesture(params, GestureOperation.PREVIEW);
      case "ae/tool/commit" -> string(params, "session").map(Commit::new);
      case "ae/tool/cancel" -> string(params, "session").map(Cancel::new);
      default -> Optional.empty();
    };
  }

  /// Validates all names before resolving the session or its declarations.
  private static Optional<ToolRequest> pick(JsonObject params) {
    var session = string(params, "session");
    var pick = string(params, "pick").filter(ToolRequest::name);
    if (session.isEmpty()
        || pick.isEmpty()
        || !(params.members().get("elements") instanceof JsonArray elements)) {
      return Optional.empty();
    }
    var names = new ArrayList<String>();
    for (JsonValue element : elements.elements()) {
      if (!(element instanceof JsonString(String text))
          || new Form.Element().read(text).isEmpty()) {
        return Optional.empty();
      }
      names.add(text);
    }
    return Optional.of(new Pick(session.orElseThrow(), pick.orElseThrow(), List.copyOf(names)));
  }

  /// Checks endpoint types here, leaving spelling errors to operation-specific validation.
  private static Optional<ToolRequest> range(JsonObject params) {
    var session = string(params, "session");
    var range = string(params, "range").filter(ToolRequest::name);
    var from = string(params, "from");
    var to = string(params, "to");
    if (session.isEmpty() || range.isEmpty() || from.isEmpty() || to.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        new Range(
            session.orElseThrow(), range.orElseThrow(), from.orElseThrow(), to.orElseThrow()));
  }

  /// Reads exactly one box or sequence and leaves declaration and count checks to the session.
  private static Optional<ToolRequest> gesture(JsonObject params, GestureOperation operation) {
    if (params.members().size() != 2
        || !(params.members().get("session") instanceof JsonString(String session))
        || !(params.members().get("gesture") instanceof JsonObject input)
        || !(input.members().get("type") instanceof JsonString(String type))) {
      return Optional.empty();
    }
    return switch (type) {
      case "box" ->
          operation == GestureOperation.PREVIEW
              ? Optional.empty()
              : box(input).map(gesture -> new Gesture(session, gesture, List.of(), operation));
      case "sequence" -> sequence(session, input, operation);
      default -> Optional.empty();
    };
  }

  /// Reads the box corners in collection order, with no handle snapping or clamping.
  private static Optional<GestureInput> box(JsonObject input) {
    if (input.members().size() != 3) {
      return Optional.empty();
    }
    var first = Optional.ofNullable(input.members().get("first"));
    var second = Optional.ofNullable(input.members().get("second"));
    return first
        .flatMap(value -> coordinates(value, Position::new))
        .flatMap(a ->
            second
                .flatMap(value -> coordinates(value, Position::new))
                .map(b -> new BoxInput(a, b)));
  }

  /// Reads every submitted position, even when a later session count check would refuse the input.
  private static Optional<ToolRequest> sequence(
      String session, JsonObject input, GestureOperation operation) {
    boolean explicit = input.members().containsKey("explicitHeights");
    if (input.members().size() != (explicit ? 3 : 2)
        || !(input.members().get("points") instanceof JsonArray points)) {
      return Optional.empty();
    }
    var ordered = new ArrayList<Position>(points.elements().size());
    for (JsonValue value : points.elements()) {
      var position = coordinates(value, Position::new);
      if (position.isEmpty()) {
        return Optional.empty();
      }
      ordered.add(position.orElseThrow());
    }
    var sequence = new SequenceInput(ordered);
    if (!explicit) {
      return Optional.of(new Gesture(session, sequence, List.of(), operation));
    }
    if (!(input.members().get("explicitHeights") instanceof JsonArray indexes)
        || indexes.elements().isEmpty()) {
      return Optional.empty();
    }
    var heights = new ArrayList<Integer>();
    int previous = -1;
    for (JsonValue value : indexes.elements()) {
      if (!(value instanceof JsonInteger(long index))
          || index <= previous
          || index >= ordered.size()) {
        return Optional.empty();
      }
      previous = (int) index;
      heights.add(previous);
    }
    return Optional.of(new Gesture(session, sequence, List.copyOf(heights), operation));
  }

  private static boolean name(String text) {
    return text.matches("[a-z][a-z0-9_]*");
  }

  /// Reads the component, tool and element identity of a begin.
  private static Optional<ToolRequest> begin(JsonObject params) {
    var component = string(params, "component");
    var tool = string(params, "tool");
    if (component.isEmpty()
        || tool.isEmpty()
        || !(params.members().get("target") instanceof JsonObject target)
        || !(target.members().get("start") instanceof JsonObject start)) {
      return Optional.empty();
    }
    var path = string(target, "path");
    var line = count(start, "line");
    var character = count(start, "character");
    if (path.isEmpty()
        || line.isEmpty()
        || character.isEmpty()
        || !optionalString(target, "snapshot")) {
      return Optional.empty();
    }
    return Optional.of(
        new Begin(
            component.orElseThrow(),
            tool.orElseThrow(),
            new Target(
                path.orElseThrow(),
                line.orElseThrow(),
                character.orElseThrow(),
                string(target, "snapshot"))));
  }

  /// Reads the component, tool and proposed element identity of a scratch.
  private static Optional<ToolRequest> scratch(JsonObject params) {
    var component = string(params, "component");
    var tool = string(params, "tool");
    var path = string(params, "path");
    var kind = string(params, "kind");
    var name = string(params, "name");
    if (component.isEmpty()
        || tool.isEmpty()
        || path.isEmpty()
        || kind.isEmpty()
        || name.isEmpty()
        || !optionalString(params, "snapshot")) {
      return Optional.empty();
    }
    return Optional.of(
        new Scratch(
            component.orElseThrow(),
            tool.orElseThrow(),
            path.orElseThrow(),
            kind.orElseThrow(),
            name.orElseThrow(),
            string(params, "snapshot")));
  }

  /// Reads a point key and, when the operation needs one, its new position.
  private static Optional<ToolRequest> point(PointOperation operation, JsonObject params) {
    var session = string(params, "session");
    var handle = string(params, "handle");
    var index = integer(params, "index");
    if (session.isEmpty() || handle.isEmpty() || index.isEmpty()) {
      return Optional.empty();
    }
    var key = new PointKey(session.orElseThrow(), handle.orElseThrow(), index.orElseThrow());
    if (operation == PointOperation.REMOVE) {
      return Optional.of(new Remove(key));
    }
    var position =
        Optional.ofNullable(params.members().get("position"))
            .flatMap(value -> coordinates(value, Point::new));
    if (position.isEmpty()) {
      return Optional.empty();
    }
    return operation == PointOperation.MOVE
        ? Optional.of(new Move(key, position.orElseThrow()))
        : Optional.of(new Insert(key, position.orElseThrow()));
  }

  /// Constructs a position in the units of the current operation.
  interface CoordinateFactory<T> {
    /// Keeps the three coordinates exactly as read.
    T make(long x, long y, long z);
  }

  /// Reads three integral site coordinates without changing their units.
  private static <T> Optional<T> coordinates(JsonValue value, CoordinateFactory<T> factory) {
    if (!(value instanceof JsonArray array)
        || array.elements().size() != 3
        || !(array.elements().get(0) instanceof JsonInteger(long x))
        || !(array.elements().get(1) instanceof JsonInteger(long y))
        || !(array.elements().get(2) instanceof JsonInteger(long z))) {
      return Optional.empty();
    }
    return Optional.of(factory.make(x, y, z));
  }

  private static Optional<String> string(JsonObject object, String key) {
    return object.members().get(key) instanceof JsonString(String value)
        ? Optional.of(value)
        : Optional.empty();
  }

  private static boolean optionalString(JsonObject object, String key) {
    return !object.members().containsKey(key) || object.members().get(key) instanceof JsonString;
  }

  private static Optional<Long> integer(JsonObject object, String key) {
    return object.members().get(key) instanceof JsonInteger(long value)
        ? Optional.of(value)
        : Optional.empty();
  }

  /// Reads a nonnegative index representable by the authoring API.
  private static Optional<Integer> count(JsonObject object, String key) {
    return object.members().get(key) instanceof JsonInteger(long value)
            && value >= 0
            && value <= Integer.MAX_VALUE
        ? Optional.of((int) value)
        : Optional.empty();
  }
}

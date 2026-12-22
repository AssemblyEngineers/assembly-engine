package org.assemblyengine.lsp;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult.Box;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.Field;
import org.assemblyengine.engine.editor.EditorResult.Group;
import org.assemblyengine.engine.editor.EditorResult.Kind;
import org.assemblyengine.engine.editor.EditorResult.LocalNames;
import org.assemblyengine.engine.editor.EditorResult.MemberPresentation;
import org.assemblyengine.engine.editor.EditorResult.Presentation;
import org.assemblyengine.engine.editor.EditorResult.Setting;
import org.assemblyengine.engine.editor.EditorResult.Source;
import org.assemblyengine.engine.editor.EditorResult.Value;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.lsp.SourcePositions.Position;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CellRuns;

/// Projects a retained binding checkpoint into immutable LSP result values.
final class SnapshotProjection {
  private static final Comparator<BoundSnapshot.Entry> ORDER =
      Comparator.comparing(
              (BoundSnapshot.Entry entry) -> entry.element().start().path(),
              CodePointOrder.INSTANCE)
          .thenComparingInt(entry -> entry.element().start().line())
          .thenComparingInt(entry -> entry.element().start().column());

  private SnapshotProjection() {}

  /// Whether the current compile finished without findings.
  enum Freshness {
    CURRENT,
    STALE
  }

  /// The kind of writable declarations being projected.
  private enum Mode {
    MEMBERS,
    SETTINGS,
    SETTINGS_IN_EFFECT
  }

  /// The effective inputs of one component's settings.
  private record GroupValues(Presentation presentation, Map<String, Value> written) {
    private static final GroupValues EMPTY = new GroupValues(Presentation.EMPTY, Map.of());

    /// Gets the authored value first and the captured default only when the setting is absent.
    JsonValue effective(String name) {
      Value value = written.get(name);
      return value == null ? fallback(presentation.member(name).facts()) : value.value();
    }
  }

  /// Projects the elements in source order using the source retained with the checkpoint.
  static JsonObject elements(BoundSnapshot snapshot, Encoding encoding, Freshness freshness) {
    List<JsonValue> elements =
        snapshot.elements().stream()
            .sorted(ORDER)
            .map(entry -> element(snapshot, entry, encoding))
            .toList();
    var members = common(snapshot, freshness);
    members.put("elements", new JsonArray(elements));
    return new JsonObject(members);
  }

  /// Projects the runs for an element whose lowering succeeded.
  static JsonObject cells(BoundSnapshot snapshot, BoundSnapshot.Entry entry, Freshness freshness) {
    List<JsonValue> runs =
        entry.runs().orElseThrow().stream().map(SnapshotProjection::run).toList();
    var members = common(snapshot, freshness);
    members.put("runs", new JsonArray(runs));
    return new JsonObject(members);
  }

  /// Projects the editable values unless the checkpoint lacks a declared solved fact.
  static Optional<JsonObject> members(
      BoundSnapshot snapshot, BoundSnapshot.Entry entry, Encoding encoding, Freshness freshness) {
    Element element = entry.element();
    Kind kind =
        snapshot.metadata().orElseThrow().kinds().stream()
            .filter(candidate ->
                candidate.component().equals(element.component())
                    && candidate.name().equals(element.kind()))
            .findFirst()
            .orElseThrow();
    if (!kind.solved().orElse(Set.of()).equals(element.solved().keySet())) return Optional.empty();

    var result = authoringCommon(snapshot, freshness);
    result.put(
        "element",
        new JsonObject(
            Map.of(
                "name",
                new JsonString(element.name()),
                "kind",
                new JsonString(element.kind()),
                "component",
                new JsonString(element.component()))));
    result.put(
        "members",
        declarations(
            snapshot,
            encoding,
            kind.editableMembers(),
            kind.optional(),
            kind.choices(),
            kind.fields(),
            kind.names(),
            element.members(),
            kind.presentation(),
            Mode.MEMBERS,
            inheritedSettings(snapshot, element.component())));
    if (!kind.presentation().groups().isEmpty()) {
      result.put("groups", new JsonArray(kind.presentation().groups()));
    }
    if (!element.solved().isEmpty()) {
      var solved = new LinkedHashMap<String, JsonValue>();
      element
          .solved()
          .forEach((name, state) ->
              solved.put(name, new JsonString(state.name().toLowerCase(Locale.ROOT))));
      result.put("solved", new JsonObject(solved));
    }
    return Optional.of(new JsonObject(result));
  }

  /// Projects settings in code point order by group name, then component. The optional facts come
  /// from the same binding as the groups.
  static Map<String, JsonValue> settings(
      BoundSnapshot snapshot,
      Encoding encoding,
      Freshness freshness,
      QueryParameters.Settings query) {
    var result = authoringCommon(snapshot, freshness);
    Mode mode = query.effective() ? Mode.SETTINGS_IN_EFFECT : Mode.SETTINGS;
    List<JsonValue> groups =
        snapshot.metadata().orElseThrow().groups().stream()
            .filter(group -> used(snapshot, group))
            .sorted(
                Comparator.comparing(Group::name, CodePointOrder.INSTANCE)
                    .thenComparing(Group::component, CodePointOrder.INSTANCE))
            .map(group -> group(snapshot, encoding, group, mode))
            .toList();
    result.put("groups", new JsonArray(groups));
    return result;
  }

  /// Only captured constraints establish completeness, including an empty list. The names determine
  /// the wire order even though the reply carries only the boxes.
  static JsonArray protectionBoxes(Map<String, Box> protections) {
    return new JsonArray(
        protections.entrySet().stream()
            .sorted(Map.Entry.comparingByKey(CodePointOrder.INSTANCE))
            .map(entry -> box(entry.getValue()))
            .toList());
  }

  /// Uses the captured site declaration rather than inferring usage from locked components.
  static boolean used(BoundSnapshot snapshot, Group group) {
    return snapshot.registeredLoad().isEmpty()
        || snapshot.registeredLoad().orElseThrow().uses().contains(group.component());
  }

  /// Adds the binding number to the shared snapshot identity.
  static Map<String, JsonValue> authoringCommon(BoundSnapshot snapshot, Freshness freshness) {
    var result = common(snapshot, freshness);
    result.put("compile", new JsonInteger(snapshot.compile().orElseThrow()));
    return result;
  }

  /// Finds captured settings by component, not by the potentially shared group name.
  private static GroupValues inheritedSettings(BoundSnapshot snapshot, String component) {
    for (Group group : snapshot.metadata().orElseThrow().groups()) {
      if (group.component().equals(component)) {
        var settings = block(snapshot, group);
        return new GroupValues(
            group.presentation(), settings.map(Setting::members).orElse(Map.of()));
      }
    }
    return GroupValues.EMPTY;
  }

  /// Finds a captured block only if it belongs to the declaring component.
  private static Optional<Setting> block(BoundSnapshot snapshot, Group group) {
    return snapshot.settings().stream()
        .filter(value ->
            value.group().equals(group.name()) && value.component().equals(group.component()))
        .findFirst();
  }

  /// Projects a declaration with its retained settings block when present.
  private static JsonValue group(
      BoundSnapshot snapshot, Encoding encoding, Group group, Mode mode) {
    var setting = block(snapshot, group);
    Map<String, Value> values = setting.map(Setting::members).orElse(Map.of());
    JsonValue block =
        setting
            .<JsonValue>map(value ->
                new JsonObject(
                    Map.of(
                        "path",
                        new JsonString(value.start().path()),
                        "range",
                        range(snapshot, encoding, value.start(), value.end()))))
            .orElse(JsonNull.NULL);
    var result = new LinkedHashMap<String, JsonValue>();
    result.put("group", new JsonString(group.name()));
    result.put("component", new JsonString(group.component()));
    result.put(
        "members",
        declarations(
            snapshot,
            encoding,
            group.members(),
            group.optional(),
            group.choices(),
            group.fields(),
            // A group of settings holds no local name.
            Map.of(),
            values,
            group.presentation(),
            mode,
            GroupValues.EMPTY));
    result.put("block", block);
    if (!group.presentation().groups().isEmpty()) {
      result.put("groups", new JsonArray(group.presentation().groups()));
    }
    return new JsonObject(result);
  }

  /// Pairs each declaration with the value captured at binding.
  private static JsonArray declarations(
      BoundSnapshot snapshot,
      Encoding encoding,
      Map<String, String> types,
      Set<String> optional,
      Map<String, List<String>> choices,
      Map<String, List<Field>> fields,
      Map<String, LocalNames> names,
      Map<String, Value> values,
      Presentation presentation,
      Mode mode,
      GroupValues inherited) {
    List<JsonValue> members =
        types.entrySet().stream()
            .map(entry -> {
              String name = entry.getKey();
              String type = entry.getValue();
              Value value = values.get(name);
              MemberPresentation facts = presentation.member(name);
              var result = new LinkedHashMap<String, JsonValue>();
              result.put("name", new JsonString(name));
              result.put("type", new JsonString(type));
              result.put(
                  "presence", new JsonString(optional.contains(name) ? "optional" : "required"));
              Optional.ofNullable(names.get(name)).ifPresent(local -> describe(result, local));
              result.put(
                  "words",
                  type.equals("CHOICE")
                      ? strings(java.util.Objects.requireNonNull(choices.get(name)))
                      : JsonNull.NULL);
              result.put(
                  "fields",
                  type.equals("RECORDS")
                      ? new JsonArray(
                          java.util.Objects.requireNonNull(fields.get(name)).stream()
                              .map(field -> field(field, facts.fields(), inherited))
                              .toList())
                      : JsonNull.NULL);
              result.put("value", value == null ? JsonNull.NULL : value.value());
              result.put(
                  "range",
                  value == null
                      ? JsonNull.NULL
                      : range(snapshot, encoding, value.start(), value.end()));
              result.putAll(facts.facts().members());
              if (mode == Mode.SETTINGS_IN_EFFECT) {
                JsonValue effective = value == null ? fallback(facts.facts()) : value.value();
                String source =
                    value != null ? "written" : effective instanceof JsonNull ? "unset" : "default";
                result.put("effectiveValue", effective);
                result.put("valueSource", new JsonString(source));
              } else if (mode == Mode.MEMBERS) {
                inheritance(result, inherited);
              }
              return (JsonValue) new JsonObject(result);
            })
            .toList();
    return new JsonArray(members);
  }

  /// Projects a record field and its choice words, and its presence when the field is optional.
  private static JsonValue field(
      Field field, Map<String, JsonObject> facts, GroupValues inherited) {
    var result = new LinkedHashMap<String, JsonValue>();
    result.put("name", new JsonString(field.name()));
    result.put("type", new JsonString(field.type()));
    if (field.optional()) {
      result.put("presence", new JsonString("optional"));
    }
    field.names().ifPresent(local -> describe(result, local));
    result.put("words", field.type().equals("CHOICE") ? strings(field.choices()) : JsonNull.NULL);
    JsonObject presentation = facts.get(field.name());
    if (presentation != null) result.putAll(presentation.members());
    inheritance(result, inherited);
    return new JsonObject(result);
  }

  /// Adds the scope and use of a member or a field that holds a local name.
  private static void describe(Map<String, JsonValue> result, LocalNames local) {
    result.put(
        "names",
        new JsonObject(
            Map.of(
                "scope",
                new JsonString(local.scope()),
                "use",
                new JsonString(local.use().name().toLowerCase(Locale.ROOT)))));
  }

  private static JsonValue fallback(JsonObject facts) {
    return facts.members().getOrDefault("default", JsonNull.NULL);
  }

  /// Adds the inherited value without changing the written value or its range.
  private static void inheritance(Map<String, JsonValue> result, GroupValues inherited) {
    if (result.get("inherits") instanceof JsonString(String name)) {
      result.put("inheritedValue", inherited.effective(name));
    }
  }

  private static JsonArray strings(List<String> values) {
    return new JsonArray(values.stream().map(value -> (JsonValue) new JsonString(value)).toList());
  }

  /// Converts a retained source range to the selected encoding.
  static JsonValue range(
      BoundSnapshot snapshot, Encoding encoding, Place.Position start, Place.Position end) {
    Source source = snapshot.sources().get(start.path());
    if (source == null) {
      throw new IllegalStateException("bound value has no captured source: " + start.path());
    }
    var positions =
        new SourcePositions(new String(source.bytes(), StandardCharsets.UTF_8), encoding);
    return new JsonObject(
        Map.of("start", position(positions, start), "end", position(positions, end)));
  }

  /// Projects the identity and versions shared by both custom results.
  private static Map<String, JsonValue> common(BoundSnapshot snapshot, Freshness freshness) {
    var versions = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    snapshot.versions().forEach((path, version) -> versions.put(path, new JsonInteger(version)));
    var result = new LinkedHashMap<String, JsonValue>();
    result.put("snapshot", new JsonString(snapshot.id()));
    result.put("versions", new JsonObject(versions));
    result.put("stale", freshness == Freshness.STALE ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    return result;
  }

  /// Projects one element with its retained range and optional inclusive box.
  private static JsonValue element(
      BoundSnapshot snapshot, BoundSnapshot.Entry entry, Encoding encoding) {
    Element element = entry.element();
    String path = element.start().path();
    Source source = snapshot.sources().get(path);
    if (source == null) {
      throw new IllegalStateException("bound element has no captured source: " + path);
    }
    var positions =
        new SourcePositions(new String(source.bytes(), StandardCharsets.UTF_8), encoding);
    var range =
        new JsonObject(
            Map.of(
                "start",
                position(positions, element.start()),
                "end",
                position(positions, element.end())));
    var result = new LinkedHashMap<String, JsonValue>();
    result.put("name", new JsonString(element.name()));
    result.put("kind", new JsonString(element.kind()));
    result.put("component", new JsonString(element.component()));
    result.put("path", new JsonString(path));
    result.put("range", range);
    result.put("lowered", entry.runs().isPresent() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    taken(entry).ifPresent(taken -> result.put("taken", taken));
    element.box().ifPresent(box -> result.put("box", box(box)));
    return new JsonObject(result);
  }

  /// Converts an engine place to its selected LSP encoding.
  private static JsonValue position(SourcePositions positions, Place.Position place) {
    Position position = positions.atEnginePosition(place).orElseThrow();
    return new JsonObject(
        Map.of(
            "line",
            new JsonInteger(position.line()),
            "character",
            new JsonInteger(position.character())));
  }

  /// Projects the inclusive minimum and maximum coordinates.
  private static JsonValue box(Box box) {
    return new JsonObject(
        Map.of(
            "min",
            coordinates(box.minX(), box.minY(), box.minZ()),
            "max",
            coordinates(box.maxX(), box.maxY(), box.maxZ())));
  }

  private static JsonValue coordinates(long x, long y, long z) {
    return new JsonArray(List.of(new JsonInteger(x), new JsonInteger(y), new JsonInteger(z)));
  }

  /// Projects a run with a block only when its role supplies one.
  private static JsonValue run(CellRuns.Run run) {
    String role =
        switch (run.role()) {
          case WRITE -> "write";
          case CLEAR -> "clear";
          case ADOPT -> "adopt";
        };
    var result = new LinkedHashMap<String, JsonValue>();
    result.put("x", new JsonInteger(run.x()));
    result.put("y", new JsonInteger(run.y()));
    result.put("z", new JsonInteger(run.z()));
    result.put("length", new JsonInteger(run.length()));
    result.put("role", new JsonString(role));
    run.block().ifPresent(block -> result.put("block", new JsonString(block)));
    run.takenBy().ifPresent(by -> result.put("takenBy", new JsonString(by)));
    return new JsonObject(result);
  }

  /// The elements that take this element's cells and how many each takes, in code point order of
  /// name, or none when the element is not lowered or loses no cell.
  private static Optional<JsonValue> taken(BoundSnapshot.Entry entry) {
    var counts = new TreeMap<String, Long>(CodePointOrder.INSTANCE);
    entry
        .runs()
        .ifPresent(runs ->
            runs.forEach(
                run -> run.takenBy().ifPresent(by -> counts.merge(by, run.length(), Long::sum))));
    if (counts.isEmpty()) return Optional.empty();

    var rows = new java.util.ArrayList<JsonValue>();
    counts.forEach((by, cells) ->
        rows.add(
            new JsonObject(Map.of("by", new JsonString(by), "cells", new JsonInteger(cells)))));
    return Optional.of(new JsonArray(rows));
  }
}

package org.assemblyengine.lsp;

import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.EditorQuery.Declaration;
import org.assemblyengine.lsp.SourcePositions.Position;

/// Reads editor and custom request parameters before any request is dispatched.
final class QueryParameters {
  private QueryParameters() {}

  /// A document URI and the selected zero-based position within it.
  record Located(String uri, Position position) {}

  /// A reference query and whether to include the declaration token.
  record References(Located located, Declaration declaration) {}

  /// An element identity within a retained snapshot.
  record ElementCells(String path, Position start, String snapshot) {}

  /// An element identity and optional retained snapshot.
  record Members(String path, Position start, Optional<String> snapshot) {}

  /// The optional retained snapshot for a settings request, and whether the reply carries the value
  /// in effect of each setting.
  record Settings(Optional<String> snapshot, boolean effective) {}

  /// A target is either an element's source identity or a settings group.
  sealed interface PrintTarget permits PrintElement, PrintGroup {}

  /// An element's source identity.
  record PrintElement(String path, Position start) implements PrintTarget {}

  /// A registered settings group.
  record PrintGroup(String group) implements PrintTarget {}

  /// The two forms of a print request.
  sealed interface PrintRequest permits Print, PrintSettings {
    /// The element or settings group the edit is for.
    PrintTarget target();

    /// The retained checkpoint the client expects, when it specified one.
    Optional<String> snapshot();
  }

  /// A member replacement against an optional checkpoint identity.
  record Print(PrintTarget target, String member, JsonValue value, Optional<String> snapshot)
      implements PrintRequest {}

  /// A group write that sets several members of the same new block.
  record PrintSettings(PrintGroup target, Map<String, JsonValue> members, Optional<String> snapshot)
      implements PrintRequest {
    PrintSettings {
      members = Map.copyOf(members);
    }
  }

  /// Reads the complete print request before selecting a retained checkpoint.
  static Optional<PrintRequest> print(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || !(object.members().get("target") instanceof JsonObject target)) {
      return Optional.empty();
    }
    Optional<Settings> selected = snapshot(object);
    Optional<PrintTarget> identity = printTarget(target);
    if (selected.isEmpty() || identity.isEmpty()) {
      return Optional.empty();
    }
    var checkpoint = selected.orElseThrow().snapshot();
    var destination = identity.orElseThrow();
    if (object.members().containsKey("members")) {
      if (!(destination instanceof PrintGroup group)
          || object.members().containsKey("member")
          || object.members().containsKey("value")
          || !(object.members().get("members") instanceof JsonObject values)
          || values.members().isEmpty()
          || values.members().values().stream().anyMatch(value -> value instanceof JsonNull)) {
        return Optional.empty();
      }
      return Optional.of(new PrintSettings(group, values.members(), checkpoint));
    }

    if (!(object.members().get("member") instanceof JsonString member)
        || !object.members().containsKey("value")) return Optional.empty();
    return Optional.of(
        new Print(destination, member.value(), object.members().get("value"), checkpoint));
  }

  /// Keeps the two target forms distinct.
  private static Optional<PrintTarget> printTarget(JsonObject target) {
    if (!target.members().containsKey("path")
        && !target.members().containsKey("start")
        && target.members().get("group") instanceof JsonString group) {
      return Optional.of(new PrintGroup(group.value()));
    }
    if (!target.members().containsKey("group")
        && target.members().get("path") instanceof JsonString path) {
      return Optional.ofNullable(target.members().get("start"))
          .flatMap(QueryParameters::position)
          .map(start -> new PrintElement(path.value(), start));
    }
    return Optional.empty();
  }

  /// Reads an element identity and optional snapshot.
  static Optional<Members> members(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || !(object.members().get("path") instanceof JsonString path)) {
      return Optional.empty();
    }
    Optional<Settings> snapshot = snapshot(object);
    Optional<Position> start =
        Optional.ofNullable(object.members().get("start")).flatMap(QueryParameters::position);
    if (snapshot.isEmpty() || start.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        new Members(path.value(), start.orElseThrow(), snapshot.orElseThrow().snapshot()));
  }

  /// Reads the settings parameters, refusing extra members and a non-boolean `effective`.
  static Optional<Settings> settings(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || object.members().keySet().stream()
            .anyMatch(key -> !key.equals("snapshot") && !key.equals("effective"))) {
      return Optional.empty();
    }

    JsonValue effective = object.members().getOrDefault("effective", JsonBoolean.FALSE);
    if (!(effective instanceof JsonBoolean asked)) {
      return Optional.empty();
    }
    return snapshot(object).map(read -> new Settings(read.snapshot(), asked == JsonBoolean.TRUE));
  }

  /// Reads an optional snapshot without accepting null or other types.
  private static Optional<Settings> snapshot(JsonObject object) {
    JsonValue value = object.members().get("snapshot");
    if (value == null) {
      return Optional.of(new Settings(Optional.empty(), false));
    }
    return value instanceof JsonString string
        ? Optional.of(new Settings(Optional.of(string.value()), false))
        : Optional.empty();
  }

  /// Reads a document URI and position.
  static Optional<Located> located(JsonValue params) {
    if (!(params instanceof JsonObject object)) {
      return Optional.empty();
    }
    Optional<String> uri = SyncParameters.uri(params);
    Optional<Position> position =
        Optional.ofNullable(object.members().get("position")).flatMap(QueryParameters::position);
    if (uri.isEmpty() || position.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new Located(uri.orElseThrow(), position.orElseThrow()));
  }

  /// Reads the required reference context as well as the document position.
  static Optional<References> references(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || !(object.members().get("context") instanceof JsonObject context)
        || !(context.members().get("includeDeclaration") instanceof JsonBoolean include)) {
      return Optional.empty();
    }
    Declaration declaration = include == JsonBoolean.TRUE ? Declaration.INCLUDE : Declaration.OMIT;
    return located(params).map(located -> new References(located, declaration));
  }

  /// Reads the identity and snapshot required for a cell request.
  static Optional<ElementCells> elementCells(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || !(object.members().get("path") instanceof JsonString path)
        || !(object.members().get("snapshot") instanceof JsonString snapshot)) {
      return Optional.empty();
    }
    return Optional.ofNullable(object.members().get("start"))
        .flatMap(QueryParameters::position)
        .map(start -> new ElementCells(path.value(), start, snapshot.value()));
  }

  /// Reads the required formatting options while leaving the canonical form independent of them.
  static Optional<String> formatting(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || !(object.members().get("options") instanceof JsonObject options)
        || !(options.members().get("insertSpaces") instanceof JsonBoolean)
        || !(options.members().get("tabSize") instanceof JsonInteger tabSize)
        || tabSize.value() < 0
        || tabSize.value() > Integer.MAX_VALUE) {
      return Optional.empty();
    }
    return SyncParameters.uri(params);
  }

  /// A document and the range a code action request asks about.
  record Ranged(String uri, Position start, Position end) {}

  /// Reads a code action request's document and range; its context is optional and unused, since
  /// the server finds the diagnostics in the range itself.
  static Optional<Ranged> codeAction(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || !(object.members().get("range") instanceof JsonObject range)) {
      return Optional.empty();
    }
    Optional<String> uri = SyncParameters.uri(params);
    Optional<Position> start =
        Optional.ofNullable(range.members().get("start")).flatMap(QueryParameters::position);
    Optional<Position> end =
        Optional.ofNullable(range.members().get("end")).flatMap(QueryParameters::position);
    if (uri.isEmpty() || start.isEmpty() || end.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new Ranged(uri.orElseThrow(), start.orElseThrow(), end.orElseThrow()));
  }

  /// Reads non-negative LSP line and character values within the signed 32-bit range.
  static Optional<Position> position(JsonValue value) {
    if (!(value instanceof JsonObject object)
        || !(object.members().get("line") instanceof JsonInteger line)
        || !(object.members().get("character") instanceof JsonInteger character)
        || line.value() < 0
        || line.value() > Integer.MAX_VALUE
        || character.value() < 0
        || character.value() > Integer.MAX_VALUE) {
      return Optional.empty();
    }
    return Optional.of(new Position((int) line.value(), (int) character.value()));
  }
}

package org.assemblyengine.lsp;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorQuery.Declaration;
import org.assemblyengine.lsp.SourcePositions.Position;

/// Reads editor and custom request parameters before any request is dispatched.
final class QueryParameters {
  private static final Set<String> SETTINGS_PARAMS = Set.of("snapshot", "effective", "protections");

  private QueryParameters() {}

  /// A document URI and the selected zero-based position within it.
  record Located(String uri, Position position) {}

  /// A reference query and whether to include the declaration token.
  record References(Located located, Declaration declaration) {}

  /// The position of a name and the new name asked for it.
  record Rename(Located located, String newName) {}

  /// An element identity within a retained snapshot.
  record ElementCells(String path, Position start, String snapshot) {}

  /// An authoring request that may require a particular retained checkpoint.
  interface SnapshotRequest {
    /// The checkpoint identity the client expects, when it specified one.
    Optional<String> snapshot();
  }

  /// An element identity and optional retained snapshot.
  record Members(String path, Position start, Optional<String> snapshot)
      implements SnapshotRequest {}

  /// Selects a retained snapshot and optionally includes effective values and site protections.
  record Settings(Optional<String> snapshot, boolean effective, boolean protections)
      implements SnapshotRequest {}

  /// A target is either an element's source identity or a settings group.
  sealed interface PrintTarget permits PrintElement, PrintGroup {}

  /// An element's source identity.
  record PrintElement(String path, Position start) implements PrintTarget {}

  /// A registered settings group.
  record PrintGroup(String group) implements PrintTarget {}

  /// The two forms of a print request.
  sealed interface PrintRequest extends SnapshotRequest permits Print, PrintSettings {
    /// The element or settings group the edit is for.
    PrintTarget target();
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
    Optional<PrintTarget> identity = printTarget(target);
    if (identity.isEmpty()) {
      return Optional.empty();
    }
    PrintTarget destination = identity.orElseThrow();
    return withSnapshot(
        object,
        checkpoint -> {
          if (object.members().containsKey("members")) {
            if (!(destination instanceof PrintGroup group)
                || object.members().containsKey("member")
                || object.members().containsKey("value")
                || !(object.members().get("members") instanceof JsonObject values)
                || values.members().isEmpty()
                || values.members().values().stream()
                    .anyMatch(value -> value instanceof JsonNull)) {
              return Optional.empty();
            }
            return Optional.of(new PrintSettings(group, values.members(), checkpoint));
          }

          if (!(object.members().get("member") instanceof JsonString member)
              || !object.members().containsKey("value")) return Optional.empty();
          return Optional.of(
              new Print(destination, member.value(), object.members().get("value"), checkpoint));
        });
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
    Optional<Position> start =
        Optional.ofNullable(object.members().get("start")).flatMap(QueryParameters::position);
    return withSnapshot(
        object, id -> start.map(position -> new Members(path.value(), position, id)));
  }

  /// Reads the settings parameters, refusing extra members and non-boolean flags.
  static Optional<Settings> settings(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || !SETTINGS_PARAMS.containsAll(object.members().keySet())) {
      return Optional.empty();
    }

    JsonValue effective = object.members().getOrDefault("effective", JsonBoolean.FALSE);
    JsonValue protections = object.members().getOrDefault("protections", JsonBoolean.FALSE);
    if (!(effective instanceof JsonBoolean includeEffective)
        || !(protections instanceof JsonBoolean includeProtections)) {
      return Optional.empty();
    }
    return withSnapshot(
        object,
        id ->
            Optional.of(
                new Settings(
                    id,
                    includeEffective == JsonBoolean.TRUE,
                    includeProtections == JsonBoolean.TRUE)));
  }

  /// Passes a valid selector to the request parser. A JSON null is an invalid selector.
  private static <Q> Optional<Q> withSnapshot(
      JsonObject object, Function<Optional<String>, Optional<Q>> read) {
    JsonValue value = object.members().get("snapshot");
    if (value == null) {
      return read.apply(Optional.empty());
    }
    return value instanceof JsonString string
        ? read.apply(Optional.of(string.value()))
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

  /// Reads the required new name as well as the document position.
  static Optional<Rename> rename(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || !(object.members().get("newName") instanceof JsonString newName)) {
      return Optional.empty();
    }
    return located(params).map(located -> new Rename(located, newName.value()));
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

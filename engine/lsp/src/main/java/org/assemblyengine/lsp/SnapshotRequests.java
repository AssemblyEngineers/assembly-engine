package org.assemblyengine.lsp;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.AuthoringCapture;
import org.assemblyengine.engine.editor.EditorResult.Source;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.editor.MemberEdit.SettingsForm;
import org.assemblyengine.lsp.LspSession.Failure;
import org.assemblyengine.lsp.LspSession.Reply;
import org.assemblyengine.lsp.LspSession.Success;
import org.assemblyengine.lsp.SnapshotProjection.Freshness;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.Workspace;

/// Resolves custom element requests against one retained workspace view.
final class SnapshotRequests {
  private static final String SETTINGS_FILE = "settings.ae";
  private static final byte[] EMPTY_SOURCE = new byte[0];

  private SnapshotRequests() {}

  /// Returns the retained elements or the initial empty result.
  static Reply elements(Workspace.View view, Encoding encoding) {
    if (view.bound().isEmpty()) {
      return new Success(
          new JsonObject(
              Map.of(
                  "versions",
                  new JsonObject(Map.of()),
                  "snapshot",
                  JsonNull.NULL,
                  "stale",
                  JsonBoolean.TRUE,
                  "elements",
                  new JsonArray(List.of()))));
    }
    return new Success(
        SnapshotProjection.elements(view.bound().orElseThrow(), encoding, freshness(view)));
  }

  /// Selects an element using the snapshot identifier and its projected start position.
  static Reply cells(Workspace.View view, Encoding encoding, QueryParameters.ElementCells query) {
    Optional<BoundSnapshot> retained = view.bound();
    if (retained.isEmpty() || !retained.orElseThrow().id().equals(query.snapshot())) {
      return new Failure(-32801, "Content modified");
    }
    BoundSnapshot snapshot = retained.orElseThrow();
    Optional<BoundSnapshot.Entry> entry =
        snapshot.elements().stream()
            .filter(value -> matches(snapshot, value, encoding, query.path(), query.start()))
            .findFirst();
    if (entry.isEmpty()) {
      return new Failure(-32602, "Unknown element");
    }
    if (entry.orElseThrow().runs().isEmpty()) {
      return new Failure(-32602, "Element was not lowered");
    }
    return new Success(SnapshotProjection.cells(snapshot, entry.orElseThrow(), freshness(view)));
  }

  /// Selects the retained element before projecting its declared members.
  static Reply members(Workspace.View view, Encoding encoding, QueryParameters.Members query) {
    Optional<BoundSnapshot> retained = select(view, query);
    if (retained.isEmpty()) {
      return new Failure(-32801, "Content modified");
    }
    BoundSnapshot snapshot = retained.orElseThrow();
    Optional<BoundSnapshot.Entry> entry =
        snapshot.elements().stream()
            .filter(value -> matches(snapshot, value, encoding, query.path(), query.start()))
            .findFirst();
    if (entry.isEmpty()) {
      return new Failure(-32602, "Unknown element");
    }
    return SnapshotProjection.members(snapshot, entry.orElseThrow(), encoding, freshness(view))
        .<Reply>map(Success::new)
        .orElseGet(() -> new Failure(-32801, "Content modified"));
  }

  /// Projects the settings groups from the selected retained checkpoint.
  static Reply settings(Workspace.View view, Encoding encoding, QueryParameters.Settings query) {
    Optional<BoundSnapshot> retained = select(view, query);
    if (retained.isEmpty()) {
      return new Failure(-32801, "Content modified");
    }
    BoundSnapshot snapshot = retained.orElseThrow();
    var result = SnapshotProjection.settings(snapshot, encoding, freshness(view), query);
    // Findings can make the reply stale even when this compile produced the binding.
    if (query.protections()
        && view.stage() instanceof Workspace.Ready ready
        && ready.compile() == snapshot.compile().orElseThrow()) {
      snapshot
          .authoring()
          .flatMap(AuthoringCapture::constraints)
          .ifPresent(constraints ->
              result.put(
                  "protections", SnapshotProjection.protectionBoxes(constraints.protections())));
    }
    return new Success(new JsonObject(result));
  }

  /// Resolves the target and prints against the captured binding, in refusal order.
  static Reply print(
      EditorWorkspace workspace, Workspace.View view, QueryParameters.PrintRequest query) {
    var selected = select(view, query);
    if (selected.isEmpty()
        || selected.orElseThrow().inputs().isEmpty()
        || !(view.stage() instanceof Workspace.Ready ready)) {
      return new Failure(-32801, "Content modified");
    }
    BoundSnapshot snapshot = selected.orElseThrow();
    EditorResult current = ready.result().result();
    return switch (query.target()) {
      case QueryParameters.PrintElement element ->
          printElement(workspace, view, snapshot, current, (QueryParameters.Print) query, element);
      case QueryParameters.PrintGroup group ->
          printGroup(workspace, view, snapshot, current, query, group.group());
    };
  }

  /// Resolves an element only after comparing the entire named file.
  private static Reply printElement(
      EditorWorkspace workspace,
      Workspace.View view,
      BoundSnapshot snapshot,
      EditorResult current,
      QueryParameters.Print query,
      QueryParameters.PrintElement element) {
    if (!sameSource(snapshot, current, element.path())) {
      return new Failure(-32801, "Content modified");
    }
    var entry =
        snapshot.elements().stream()
            .filter(value ->
                matches(snapshot, value, workspace.encoding(), element.path(), element.start()))
            .findFirst();
    if (entry.isEmpty()) return new Failure(-32602, "Unknown element");

    var target = entry.orElseThrow().element();
    var kind =
        snapshot.metadata().orElseThrow().kinds().stream()
            .filter(value ->
                value.component().equals(target.component()) && value.name().equals(target.kind()))
            .findFirst()
            .orElseThrow();
    return printBlock(
        workspace,
        view,
        snapshot,
        query,
        target.start(),
        kind.editableMembers(),
        kind.optional(),
        kind.choices(),
        kind.fields(),
        kind.nestedBlocks());
  }

  /// Resolves a group's block and declarations against the same retained checkpoint.
  private static Reply printGroup(
      EditorWorkspace workspace,
      Workspace.View view,
      BoundSnapshot snapshot,
      EditorResult current,
      QueryParameters.PrintRequest query,
      String groupName) {
    var setting =
        snapshot.settings().stream().filter(value -> value.group().equals(groupName)).findFirst();
    String path =
        setting
            .map(value -> value.start().path())
            .orElse(workspace.engine().designPath(SETTINGS_FILE));
    if (!sameSource(snapshot, current, path)) {
      return new Failure(-32801, "Content modified");
    }
    EditorResult.Group declaration = null;
    for (EditorResult.Group candidate : snapshot.metadata().orElseThrow().groups()) {
      if (!candidate.name().equals(groupName) || !SnapshotProjection.used(snapshot, candidate))
        continue;
      if (declaration != null) return failure(-32602, "Ambiguous group", "group", groupName);
      declaration = candidate;
    }
    if (declaration == null) return failure(-32602, "Unknown group", "group", groupName);

    if (query instanceof QueryParameters.PrintSettings batch) {
      if (setting.isPresent())
        return failure(-32602, "Settings block already exists", "group", groupName);
      return printFirstSettings(
          workspace, view, snapshot, declaration, batch.members(), SettingsForm.BATCH);
    }
    var single = (QueryParameters.Print) query;
    if (setting.isEmpty()) {
      if (single.value() instanceof JsonNull)
        return failure(-32602, "No settings block", "group", groupName);
      var values = Map.of(single.member(), single.value());
      return printFirstSettings(
          workspace, view, snapshot, declaration, values, SettingsForm.SINGLE);
    }
    return printBlock(
        workspace,
        view,
        snapshot,
        single,
        setting.orElseThrow().start(),
        declaration.members(),
        declaration.optional(),
        declaration.choices(),
        declaration.fields(),
        List.of());
  }

  /// Offers the first write without modifying a file on the server.
  private static Reply printFirstSettings(
      EditorWorkspace workspace,
      Workspace.View view,
      BoundSnapshot snapshot,
      EditorResult.Group group,
      Map<String, JsonValue> values,
      SettingsForm form) {
    var unknown =
        values.keySet().stream()
            .filter(name -> !group.members().containsKey(name))
            .min(CodePointOrder.INSTANCE);
    if (unknown.isPresent())
      return failure(-32602, "Unknown member", "member", unknown.orElseThrow());

    var supplied = new ArrayList<MemberEdit.SettingValue>(values.size());
    var missing = new ArrayList<JsonValue>();
    for (var entry : group.members().entrySet()) {
      String name = entry.getKey();
      JsonValue value = values.get(name);
      boolean optional = group.optional().contains(name);
      if (value == null) {
        if (!optional) missing.add(new JsonString(name));
        continue;
      }
      var declaration =
          new MemberEdit.Declaration(
              entry.getValue(),
              optional,
              group.choices().getOrDefault(name, List.of()),
              group.fields().getOrDefault(name, List.of()));
      supplied.add(new MemberEdit.SettingValue(name, declaration, value));
    }

    String path = workspace.engine().designPath(SETTINGS_FILE);
    Source source = snapshot.sources().get(path);
    byte[] bytes = source == null ? EMPTY_SOURCE : source.bytes();
    var first = new MemberEdit.FirstSettings(group.name(), supplied, form);
    var edit = workspace.engine().printFirstSettings(path, bytes, first);
    if (edit instanceof MemberEdit.InvalidSettingValue(String name)) {
      return invalidValue(name, java.util.Objects.requireNonNull(group.members().get(name)));
    }
    if (!(edit instanceof MemberEdit.Edited changed)) {
      throw new IllegalStateException("retained settings file is not printable");
    }

    if (!missing.isEmpty()) {
      var data =
          new JsonObject(
              Map.of("group", new JsonString(group.name()), "members", new JsonArray(missing)));
      return new Failure(-32602, "Missing required settings", Optional.of(data));
    }
    return printed(workspace, view, snapshot, changed);
  }

  /// Compares effective source bytes even when the requested position names no element.
  private static boolean sameSource(BoundSnapshot snapshot, EditorResult current, String path) {
    Source before = snapshot.sources().get(path);
    Source after = current.sources().get(path);
    return before == null
        ? after == null
        : after != null && Arrays.equals(before.bytes(), after.bytes());
  }

  /// Checks the library boundary before asking the engine to validate and print the value.
  private static Reply printBlock(
      EditorWorkspace workspace,
      Workspace.View view,
      BoundSnapshot snapshot,
      QueryParameters.Print query,
      Place.Position start,
      Map<String, String> types,
      Set<String> optional,
      Map<String, List<String>> choices,
      Map<String, List<EditorResult.Field>> fields,
      List<org.assemblyengine.extension.api.NestedBlock> nestedBlocks) {
    String path = start.path();
    var metadata = snapshot.metadata().orElseThrow();
    if (metadata.libraries().keySet().stream().anyMatch(root -> path.startsWith(root + "/"))) {
      return failure(-32803, "Locked library", "path", path);
    }
    var declarations = new LinkedHashMap<String, MemberEdit.Declaration>();
    types.forEach((name, type) ->
        declarations.put(
            name,
            new MemberEdit.Declaration(
                type,
                optional.contains(name),
                choices.getOrDefault(name, List.of()),
                fields.getOrDefault(name, List.of()),
                nestedBlocks.stream().filter(word -> word.member().text().equals(name)).toList())));
    var edit =
        workspace
            .engine()
            .printMember(
                path,
                java.util.Objects.requireNonNull(snapshot.sources().get(path)).bytes(),
                start,
                declarations,
                query.member(),
                query.value(),
                snapshot.inputs().orElseThrow(),
                metadata.libraries(),
                metadata.libraryIds());
    return switch (edit) {
      case MemberEdit.UnknownMember _ ->
          failure(-32602, "Unknown member", "member", query.member());
      case MemberEdit.RequiredMember _ ->
          failure(-32602, "Required member", "member", query.member());
      case MemberEdit.InvalidValue _ ->
          invalidValue(query.member(), java.util.Objects.requireNonNull(types.get(query.member())));
      case MemberEdit.UnknownBlock _, MemberEdit.InvalidSettingValue _ ->
          throw new IllegalStateException("retained block missing");
      case MemberEdit.Edited changed -> printed(workspace, view, snapshot, changed);
    };
  }

  private static Failure invalidValue(String member, String type) {
    var data =
        new JsonObject(Map.of("member", new JsonString(member), "type", new JsonString(type)));
    return new Failure(-32602, "Invalid value", Optional.of(data));
  }

  /// Projects the canonical replacement and current document version.
  private static Reply printed(
      EditorWorkspace workspace,
      Workspace.View view,
      BoundSnapshot snapshot,
      MemberEdit.Edited changed) {
    String path = changed.start().path();
    boolean create = !snapshot.sources().containsKey(path);
    var versions = ((Workspace.Ready) view.stage()).result().versions();
    JsonValue version =
        versions.containsKey(path) ? new JsonInteger(versions.get(path)) : JsonNull.NULL;
    var document =
        new JsonObject(Map.of("uri", new JsonString(workspace.uri(path)), "version", version));
    var edit =
        new JsonObject(
            Map.of(
                "range",
                create
                    ? emptyRange()
                    : SnapshotProjection.range(
                        snapshot, workspace.encoding(), changed.start(), changed.end()),
                "newText",
                new JsonString(changed.block())));
    var documentEdit =
        new JsonObject(Map.of("textDocument", document, "edits", new JsonArray(List.of(edit))));
    var result = SnapshotProjection.authoringCommon(snapshot, freshness(view));
    var changes =
        create
            ? List.<JsonValue>of(
                new JsonObject(
                    Map.of(
                        "kind",
                        new JsonString("create"),
                        "uri",
                        new JsonString(workspace.uri(path)))),
                documentEdit)
            : List.<JsonValue>of(documentEdit);
    result.put("edit", new JsonObject(Map.of("documentChanges", new JsonArray(changes))));
    result.put("text", changed.text().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL));
    return new Success(new JsonObject(result));
  }

  private static JsonObject emptyRange() {
    var zero = new JsonInteger(0);
    var position = new JsonObject(Map.of("line", zero, "character", zero));
    return new JsonObject(Map.of("start", position, "end", position));
  }

  private static Failure failure(int code, String message, String key, String value) {
    return new Failure(
        code, message, Optional.of(new JsonObject(Map.of(key, new JsonString(value)))));
  }

  /// Selects the retained snapshot when the optional identity agrees.
  private static Optional<BoundSnapshot> select(
      Workspace.View view, QueryParameters.SnapshotRequest request) {
    var expected = request.snapshot();
    return view.bound()
        .filter(snapshot -> snapshot.compile().isPresent() && snapshot.metadata().isPresent())
        .filter(snapshot -> expected.isEmpty() || expected.orElseThrow().equals(snapshot.id()));
  }

  /// Compares the identity against the position projected from the retained source.
  private static boolean matches(
      BoundSnapshot snapshot,
      BoundSnapshot.Entry entry,
      Encoding encoding,
      String path,
      SourcePositions.Position requested) {
    var start = entry.element().start();
    if (!start.path().equals(path)) {
      return false;
    }
    Source source = snapshot.sources().get(start.path());
    if (source == null) {
      throw new IllegalStateException("bound element has no captured source: " + start.path());
    }
    var positions =
        new SourcePositions(new String(source.bytes(), StandardCharsets.UTF_8), encoding);
    return positions.atEnginePosition(start).filter(requested::equals).isPresent();
  }

  /// Marks a retained result stale until the latest compile finishes without findings.
  static Freshness freshness(Workspace.View view) {
    return view.stage() instanceof Workspace.Ready ready
            && ready.result().result().findings().isEmpty()
        ? Freshness.CURRENT
        : Freshness.STALE;
  }
}

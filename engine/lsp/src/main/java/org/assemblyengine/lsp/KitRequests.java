package org.assemblyengine.lsp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.KitHeights;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.KitPaint;
import org.assemblyengine.engine.editor.KitRead;
import org.assemblyengine.engine.editor.KitSection;
import org.assemblyengine.lsp.LspSession.Call;
import org.assemblyengine.lsp.LspSession.Failure;
import org.assemblyengine.lsp.LspSession.Reply;
import org.assemblyengine.lsp.LspSession.Success;
import org.assemblyengine.workspace.BoundSnapshot;

/// Answers the requests with which an editor reads a kit's text, paints its grids and shows a
/// section. None waits for a compile or looks at an open document.
final class KitRequests {
  private static final int INVALID_PARAMS = -32602;
  private static final int REQUEST_FAILED = -32803;
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

  private KitRequests() {}

  /// The params of a paint request.
  private record Painting(String text, List<KitPaint.Section> sections) {
    private Painting {
      sections = List.copyOf(sections);
    }
  }

  /// Uses the selected registry and the supplied draft, if any, in one read.
  static Reply heights(Call call, EditorWorkspace workspace) {
    if (!(call.params().orElse(null) instanceof JsonObject params)) return EditorRequests.invalid();
    var fields = params.members();
    if (!Set.of("path", "text", "role", "height").containsAll(fields.keySet())
        || !(fields.get("path") instanceof JsonString path)
        || path.value().isEmpty()
        || fields.values().stream().anyMatch(value -> !(value instanceof JsonString))
        || fields.containsKey("role") != fields.containsKey("height"))
      return EditorRequests.invalid();
    var role = name(fields.getOrDefault("role", JsonNull.NULL));
    var height = string(fields.getOrDefault("height", JsonNull.NULL));
    if (fields.containsKey("role") && (role.isEmpty() || height.orElseThrow().isEmpty())) {
      return EditorRequests.invalid();
    }
    var request = role.map(value -> new KitHeights.Request(value, height.orElseThrow()));
    var query =
        new KitHeights.Query(
            path.value(),
            string(fields.getOrDefault("text", JsonNull.NULL)),
            workspace.context().registry().chosen(),
            request);
    try {
      return switch (workspace.engine().kitHeights(query)) {
        case Outcome.Done<KitHeights> done -> new Success(done.value().json());
        case Outcome.Refused<KitHeights> refused -> heightFindings(refused.findings());
      };
    } catch (EngineIoException invalid) {
      return new Failure(REQUEST_FAILED, "Cannot read the kit or its registry");
    }
  }

  /// Positions are one-based in a kit file, independent of the client's editor encoding.
  private static Reply heightFindings(List<Finding> findings) {
    var rows = new ArrayList<JsonValue>();
    for (Finding finding : findings) {
      var fields = new LinkedHashMap<String, JsonValue>();
      fields.put("code", new JsonString(finding.code().text()));
      fields.put("cause", new JsonString(finding.cause().text()));
      if (finding instanceof Finding.Named named) fields.put("name", new JsonString(named.name()));
      if (finding.place() instanceof Place.Position at) {
        fields.put("path", new JsonString(at.path()));
        fields.put("line", new JsonInteger(at.line()));
        fields.put("column", new JsonInteger(at.column()));
      }
      rows.add(new JsonObject(fields));
    }
    return new Failure(
        REQUEST_FAILED,
        "Cannot resolve kit heights",
        Optional.of(new JsonObject(Map.of("findings", new JsonArray(rows)))));
  }

  /// Answers `ae/workspace/kit` with the kit its text reads as, or with the text's findings.
  static Reply read(Call call, EditorWorkspace workspace) {
    Optional<String> text = call.params().flatMap(KitRequests::text);
    if (text.isEmpty()) return EditorRequests.invalid();

    KitRead read = Engine.readKit(text.orElseThrow());
    EditorResult result = read.findings();
    JsonArray findings =
        findings(
            result,
            workspace.engine().editorExplanations(result),
            workspace.diagnosticRanges(result));
    return new Success(
        new JsonObject(
            Map.of(
                "kit",
                read.kit().<JsonValue>map(kit -> kit).orElse(JsonNull.NULL),
                "findings",
                findings)));
  }

  /// Answers `ae/workspace/paint` with the edits that paint its sections, or with why it cannot.
  static Reply paint(Call call, EditorWorkspace workspace) {
    Optional<Painting> painting = call.params().flatMap(KitRequests::painting);
    if (painting.isEmpty()) return EditorRequests.invalid();

    String text = painting.orElseThrow().text();
    return switch (Engine.paintKit(text, painting.orElseThrow().sections())) {
      case KitPaint.Edited edited -> edits(text, edited.edits(), workspace.encoding());
      case KitPaint.UnreadableKit _ -> new Failure(REQUEST_FAILED, "Unreadable kit");
      case KitPaint.UnknownSection refused ->
          refusal(INVALID_PARAMS, "Unknown section", Map.of("section", refused.section()));
      case KitPaint.InvalidGrid refused ->
          refusal(INVALID_PARAMS, "Invalid grid", Map.of("section", refused.section()));
      case KitPaint.UnknownPaint refused ->
          refusal(
              INVALID_PARAMS,
              "Unknown paint",
              Map.of("section", refused.section(), "paint", refused.paint()));
      case KitPaint.NoLetterLeft refused ->
          refusal(REQUEST_FAILED, "No letter left", Map.of("paint", refused.paint()));
    };
  }

  /// Answers `ae/workspace/section` with a section's blocks as a plan would place them, predicted
  /// from what the retained snapshot's design was captured with when it has a design.
  static Reply section(Call call, EditorWorkspace workspace) {
    Optional<JsonObject> params =
        call.params().flatMap(value -> members(value, Set.of("text", "section")));
    Optional<String> text = params.flatMap(object -> string(member(object, "text")));
    Optional<String> section = params.flatMap(object -> string(member(object, "section")));
    if (text.isEmpty() || section.isEmpty()) return EditorRequests.invalid();

    Optional<BoundSnapshot> bound = workspace.view().bound();
    Optional<DesignRecipe> recipe = bound.flatMap(KitRequests::recipe);
    KitSection answer =
        recipe.isPresent()
            ? Engine.kitSection(text.orElseThrow(), section.orElseThrow(), recipe.orElseThrow())
            : Engine.kitSection(text.orElseThrow(), section.orElseThrow());
    return switch (answer) {
      case KitSection.Shown shown -> {
        JsonValue snapshot =
            recipe.isPresent() ? new JsonString(bound.orElseThrow().id()) : JsonNull.NULL;
        yield new Success(new JsonObject(Map.of("snapshot", snapshot, "rows", shown.rows())));
      }
      case KitSection.UnreadableKit _ -> new Failure(REQUEST_FAILED, "Unreadable kit");
      case KitSection.UnknownSection refused ->
          refusal(INVALID_PARAMS, "Unknown section", Map.of("section", refused.section()));
    };
  }

  private static Optional<DesignRecipe> recipe(BoundSnapshot bound) {
    return bound.availability() instanceof BoundSnapshot.Ready(DesignRecipe recipe)
        ? Optional.of(recipe)
        : Optional.empty();
  }

  private static Failure refusal(int code, String message, Map<String, String> named) {
    var data = new LinkedHashMap<String, JsonValue>();
    named.forEach((member, value) -> data.put(member, new JsonString(value)));
    return new Failure(code, message, Optional.of(new JsonObject(data)));
  }

  /// Each finding with the message and range that its published diagnostic has.
  ///
  /// @param explanations one for each finding of the result, in its order
  /// @param ranges the converter of this result's places, one for all its findings
  static JsonArray findings(
      EditorResult result, List<Explanation> explanations, DiagnosticRanges ranges) {
    var findings = new ArrayList<JsonValue>();
    for (int i = 0; i < explanations.size(); i++) {
      Finding finding = result.findings().get(i).finding();
      Explanation explanation = explanations.get(i);
      findings.add(
          new JsonObject(
              Map.of(
                  "code",
                  new JsonString(finding.code().text()),
                  "cause",
                  new JsonString(finding.cause().text()),
                  "name",
                  finding instanceof Finding.Named named
                      ? new JsonString(named.name())
                      : JsonNull.NULL,
                  "message",
                  new JsonString(DiagnosticProjection.message(explanation)),
                  "range",
                  ranges.range(explanation))));
    }

    return new JsonArray(findings);
  }

  /// Converts the edits' code point offsets to positions of the given text.
  private static Reply edits(
      String text, List<KitPaint.Edit> edits, SourcePositions.Encoding encoding) {
    var positions = new SourcePositions(text, encoding);
    var projected = new ArrayList<JsonValue>();
    for (KitPaint.Edit edit : edits) {
      var range =
          new JsonObject(
              Map.of(
                  "start",
                  position(positions, positions.offsetOfCodePoint(edit.start())),
                  "end",
                  position(positions, positions.offsetOfCodePoint(edit.end()))));
      projected.add(
          new JsonObject(Map.of("range", range, "newText", new JsonString(edit.newText()))));
    }

    return new Success(new JsonObject(Map.of("edits", new JsonArray(projected))));
  }

  private static JsonValue position(SourcePositions positions, int offset) {
    return EditorWorkspace.position(positions.atOffset(offset).orElseThrow());
  }

  /// Reads the params of a kit request: an object with its text and nothing else.
  private static Optional<String> text(JsonValue params) {
    return members(params, Set.of("text")).flatMap(object -> string(member(object, "text")));
  }

  /// Reads the params of a paint request, which give each section once.
  private static Optional<Painting> painting(JsonValue params) {
    Optional<JsonObject> object = members(params, Set.of("text", "sections"));
    if (object.isEmpty()) return Optional.empty();
    Optional<String> text = string(member(object.orElseThrow(), "text"));
    if (text.isEmpty()
        || !(member(object.orElseThrow(), "sections") instanceof JsonArray entries)) {
      return Optional.empty();
    }

    var names = new LinkedHashSet<String>();
    var sections = new ArrayList<KitPaint.Section>();
    for (JsonValue entry : entries.elements()) {
      Optional<KitPaint.Section> section = section(entry);
      if (section.isEmpty() || !names.add(section.orElseThrow().name())) return Optional.empty();
      sections.add(section.orElseThrow());
    }

    return Optional.of(new Painting(text.orElseThrow(), sections));
  }

  /// Reads one section to paint: its name and its rows of cells.
  private static Optional<KitPaint.Section> section(JsonValue value) {
    Optional<JsonObject> object = members(value, Set.of("name", "cells"));
    if (object.isEmpty()) return Optional.empty();
    Optional<String> name = name(member(object.orElseThrow(), "name"));
    if (name.isEmpty() || !(member(object.orElseThrow(), "cells") instanceof JsonArray written)) {
      return Optional.empty();
    }

    var rows = new ArrayList<List<KitPaint.Cell>>();
    for (JsonValue row : written.elements()) {
      if (!(row instanceof JsonArray cells)
          || !cells.elements().stream()
              .allMatch(cell -> cell == JsonNull.NULL || name(cell).isPresent())) {
        return Optional.empty();
      }
      rows.add(cells.elements().stream().map(cell -> new KitPaint.Cell(name(cell))).toList());
    }

    return Optional.of(new KitPaint.Section(name.orElseThrow(), rows));
  }

  /// An object that has exactly the given members.
  private static Optional<JsonObject> members(JsonValue value, Set<String> names) {
    return value instanceof JsonObject object && object.members().keySet().equals(names)
        ? Optional.of(object)
        : Optional.empty();
  }

  /// A member of an object that is known to have it.
  private static JsonValue member(JsonObject object, String name) {
    return Objects.requireNonNull(object.members().get(name));
  }

  private static Optional<String> string(JsonValue value) {
    return value instanceof JsonString string ? Optional.of(string.value()) : Optional.empty();
  }

  /// A string that is a name of the design language.
  private static Optional<String> name(JsonValue value) {
    return string(value).filter(name -> NAME.matcher(name).matches());
  }
}

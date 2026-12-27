package org.assemblyengine.lsp;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.lsp.SourcePositions.Encoding;

/// Projects a tool's source positions and canonical edit in the client's negotiated encoding.
public final class ToolProjection {
  private final Path site;
  private final Encoding encoding;

  private ToolProjection(Path site, Encoding encoding) {
    this.site = site;
    this.encoding = encoding;
  }

  /// Selects the site and encoding from the accepted initialization parameters.
  public static Optional<ToolProjection> from(JsonValue initialization) {
    return Initialize.read(initialization)
        .map(selection -> new ToolProjection(selection.site(), selection.encoding()));
  }

  /// The client position of a place in the given source, when that place exists in it.
  public Optional<JsonObject> position(byte[] source, Place.Position place) {
    var positions = new SourcePositions(new String(source, StandardCharsets.UTF_8), encoding);
    return positions.atEnginePosition(place).map(ToolProjection::position);
  }

  /// A text edit that replaces a range of a text, given by offsets in UTF-16 code units, with its
  /// positions counted in UTF-16 code units whatever a session negotiated.
  public static JsonObject textEdit(String source, int start, int end, String newText) {
    var positions = new SourcePositions(source, Encoding.UTF16);
    var range =
        new JsonObject(
            Map.of(
                "start",
                position(positions.atOffset(start).orElseThrow()),
                "end",
                position(positions.atOffset(end).orElseThrow())));
    return new JsonObject(Map.of("range", range, "newText", new JsonString(newText)));
  }

  /// Replays the ordered UTF-16 splices of a solve offer on the original text. A position outside
  /// the text must fail rather than taking the editor's usual shortcut of clamping it to a line.
  ///
  /// @param source the original design text, empty for a new file
  /// @param edits the ascending, non-overlapping edits against that same text
  /// @return the text after every splice
  /// @throws IllegalArgumentException when an edit is out of order or a position is invalid
  public static String rewritten(String source, JsonArray edits) {
    var positions = new SourcePositions(source, Encoding.UTF16);
    var result = new StringBuilder();
    int previous = 0;
    for (var change : edits.elements()) {
      if (!(change instanceof JsonObject edit)
          || !(edit.members().get("range") instanceof JsonObject range)
          || !(edit.members().get("newText") instanceof JsonString replacement)) {
        throw new IllegalArgumentException("invalid design edit");
      }
      int start = offset(positions, range, "start");
      int end = offset(positions, range, "end");
      if (start < previous || end < start) {
        throw new IllegalArgumentException("overlapping or reversed design edits");
      }
      result.append(source, previous, start);
      result.append(replacement.value());
      previous = end;
    }
    return result.append(source, previous, source.length()).toString();
  }

  /// An exact round trip catches a character beyond the end of the line.
  private static int offset(SourcePositions positions, JsonObject range, String name) {
    if (!(range.members().get(name) instanceof JsonObject point)
        || !(point.members().get("line") instanceof JsonInteger line)
        || !(point.members().get("character") instanceof JsonInteger character)) {
      throw new IllegalArgumentException("invalid design position");
    }
    var at =
        new SourcePositions.Position(
            Math.toIntExact(line.value()), Math.toIntExact(character.value()));
    int offset =
        positions
            .offsetAt(at)
            .orElseThrow(() -> new IllegalArgumentException("invalid design position"));
    if (!positions.atOffset(offset).orElseThrow().equals(at)) {
      throw new IllegalArgumentException("design position outside the line");
    }
    return offset;
  }

  /// The workspace edit for a canonical block replacement and the current document version.
  public JsonObject edit(MemberEdit.Edited changed, byte[] source, JsonValue version) {
    var start = position(source, changed.start()).orElseThrow();
    var end = position(source, changed.end()).orElseThrow();
    var range = new JsonObject(Map.of("start", start, "end", end));
    var textEdit =
        new JsonObject(Map.of("range", range, "newText", new JsonString(changed.block())));
    var document =
        new JsonObject(
            Map.of(
                "uri",
                new JsonString(site.resolve(changed.start().path()).toUri().toString()),
                "version",
                version));
    var documentEdit =
        new JsonObject(Map.of("textDocument", document, "edits", new JsonArray(List.of(textEdit))));
    return new JsonObject(Map.of("documentChanges", new JsonArray(List.of(documentEdit))));
  }

  /// Writes a negotiated client position as a protocol object.
  private static JsonObject position(SourcePositions.Position position) {
    return new JsonObject(
        Map.of(
            "line",
            new JsonInteger(position.line()),
            "character",
            new JsonInteger(position.character())));
  }
}

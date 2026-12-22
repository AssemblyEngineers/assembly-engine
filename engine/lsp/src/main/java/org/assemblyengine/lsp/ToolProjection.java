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

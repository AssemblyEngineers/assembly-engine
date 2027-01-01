package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A file with a finding on every line is scanned once, not once for each finding, and every range
/// is still the one its own place gives.
class DiagnosticRangesTest {
  private static final int ROWS = 500;

  @TempDir Path site;

  @ParameterizedTest
  @EnumSource(Encoding.class)
  void aKitRequestProjectsBothEndsOfACompoundValue(Encoding encoding) {
    String text = "kit k { version = [\r\n  \"😀\"] roles = {} legend = {} }";
    var engine = new Engine(site);
    var result = Engine.readKit(text).findings();
    var ranges =
        new DiagnosticRanges(result, encoding, path -> engine.editorTokenRanges(result, path));
    var findings = KitRequests.findings(result, engine.editorExplanations(result), ranges);
    var finding = (JsonObject) findings.elements().getFirst();
    int[] last = text.lines().toList().getLast().codePoints().toArray();
    assertEquals(
        new JsonObject(
            Map.of(
                "start", position(text.codePoints().toArray(), 1, 18, encoding),
                "end", position(last, 2, 6, encoding))),
        finding.members().get("range"));
  }

  @ParameterizedTest
  @EnumSource(Encoding.class)
  void aRequestScansItsFileOnceAndPlacesEveryFinding(Encoding encoding) {
    String text = kit();
    var engine = new Engine(site);
    EditorResult result = Engine.readKit(text).findings();
    var scanned = new ArrayList<String>();
    var ranges =
        new DiagnosticRanges(
            result,
            encoding,
            path -> {
              scanned.add(path);
              return engine.editorTokenRanges(result, path);
            });

    var findings = KitRequests.findings(result, engine.editorExplanations(result), ranges);

    assertEquals(1, scanned.size(), "files scanned");
    // Three blocks that are not written as one, and each row but the first of each list.
    assertEquals(3 + 2 * ROWS, findings.elements().size());
    for (int i = 0; i < findings.elements().size(); i++) {
      var place = (Place.Position) result.findings().get(i).finding().place();
      var finding = (JsonObject) findings.elements().get(i);
      assertEquals(quoted(text, place, encoding), finding.members().get("range"), place.toString());
    }
  }

  /// A kit whose findings are all at strings: several on one line after characters outside the
  /// basic plane, then rows of the wrong length, first all on one line and then a line each, ended
  /// with carriage returns.
  private static String kit() {
    var text = new StringBuilder("kit k {\n  version = 1\n");
    text.append("  roles = { a = \"\uD83C\uDF3F x\" b = \"\uD83C\uDF3F y\" c = \"z \" }\n");
    text.append("  legend = { d = a }\n}\n");
    text.append("section wide {\n  bay = 1\n  at = [0, 0]\n  rows = [\"dd\"");
    text.append(", \"d\"".repeat(ROWS)).append("]\n}\n");
    text.append("section tall {\r\n  bay = 1\r\n  at = [0, 0]\r\n  rows = [\r\n    \"dd\"");
    text.append(",\r\n    \"ddd\"".repeat(ROWS)).append("\r\n  ]\r\n}\r\n");
    return text.toString();
  }

  /// The range of the string at a finding's place, read from the text alone.
  private static JsonValue quoted(String text, Place.Position place, Encoding encoding) {
    int[] line = text.split("\n", -1)[place.line() - 1].codePoints().toArray();
    int start = place.column() - 1;
    int end = start + 1;
    while (line[end] != '"') end++;

    return new JsonObject(
        Map.of(
            "start", position(line, place.line(), start, encoding),
            "end", position(line, place.line(), end + 1, encoding)));
  }

  private static JsonValue position(int[] line, int number, int column, Encoding encoding) {
    int character = encoding == Encoding.UTF32 ? column : new String(line, 0, column).length();
    return new JsonObject(
        Map.of("line", new JsonInteger(number - 1), "character", new JsonInteger(character)));
  }
}

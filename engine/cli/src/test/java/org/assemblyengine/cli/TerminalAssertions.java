package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// Compare additive events to the original machine fixtures, checking the new object independently.
final class TerminalAssertions {
  private static final Set<String> FIELDS =
      Set.of(
          "standing",
          "category",
          "summary",
          "source",
          "facts",
          "details",
          "steps",
          "primary",
          "related",
          "fixes",
          "root",
          "references");

  private TerminalAssertions() {}

  /// The original bytes of an event stream, with every additional explanation checked first.
  static String legacy(String stream) {
    var text = new StringBuilder();
    for (String line : stream.lines().toList()) {
      var event = object(line);
      var fields = new LinkedHashMap<>(event.members());
      if (fields.get("findings") instanceof JsonArray findings) {
        var original = new ArrayList<JsonValue>();
        for (var item : findings.elements()) {
          var finding = assertInstanceOf(JsonObject.class, item);
          var members = new LinkedHashMap<>(finding.members());
          check(assertInstanceOf(JsonObject.class, members.remove("explanation")));
          original.add(new JsonObject(members));
        }
        fields.put("findings", new JsonArray(original));
      }
      text.append(new String(CanonicalJson.write(new JsonObject(fields)), StandardCharsets.UTF_8))
          .append('\n');
    }
    return text.toString();
  }

  /// Check the shape of every explanation before comparing the original event.
  private static void check(JsonObject explanation) {
    var fields = explanation.members();
    assertEquals(FIELDS, fields.keySet());
    assertTrue(List.of("error", "warning", "pending").contains(string(explanation, "standing")));
    assertTrue(
        List.of("source", "input", "component", "environment", "engine")
            .contains(string(explanation, "category")));
    assertTrue(!string(explanation, "summary").isBlank());
    for (String key : List.of("facts", "details", "steps", "related", "fixes", "references")) {
      assertInstanceOf(JsonArray.class, fields.get(key));
    }
    assertNotNull(fields.get("source"));
    assertNotNull(fields.get("root"));
  }

  /// Each event has to be canonical before its original fields can be compared.
  private static JsonObject object(String line) {
    var read = CanonicalJson.read(line.getBytes(StandardCharsets.UTF_8));
    var accepted = assertInstanceOf(ReadResult.Accepted.class, read);
    var event = assertInstanceOf(JsonObject.class, accepted.value());
    assertEquals(line, new String(CanonicalJson.write(event), StandardCharsets.UTF_8));
    return event;
  }

  private static String string(JsonObject object, String key) {
    return assertInstanceOf(JsonString.class, object.members().get(key)).value();
  }

  /// Compare all text, including the unchanged non-finding lines, against the original fixture with
  /// each finding expanded from the independently captured machine event.
  static String expanded(String expected, String stream) {
    return expanded(expected, stream, Map.of());
  }

  /// Related locations use the independently captured bytes of the case.
  static String expanded(String expected, String stream, Map<String, byte[]> originals) {
    var findings = new ArrayList<JsonObject>();
    for (String line : stream.lines().toList()) {
      if (object(line).members().get("findings") instanceof JsonArray array) {
        for (var item : array.elements()) findings.add(assertInstanceOf(JsonObject.class, item));
      }
    }
    int index = 0;
    var shown = new LinkedHashSet<String>();
    var output = new StringBuilder();
    for (String line : expected.lines().toList()) {
      if (line.matches("AE[0-9]{4} .*")) {
        var finding = findings.get(index++);
        assertEquals(line, original(finding));
        output.append(full(finding, originals, shown));
      } else {
        output.append(line).append('\n');
      }
    }
    assertEquals(findings.size(), index);
    return output.toString();
  }

  /// The exact legacy finding, with the original name and raw cause still in the message.
  private static String original(JsonObject finding) {
    String place = Lines.printable(location(finding));
    return string(finding, "code")
        + " "
        + string(finding, "cause")
        + (place.isEmpty() ? "" : " at " + place)
        + ": "
        + Lines.printable(string(finding, "message"));
  }

  /// Recover the original finding lines for cases that check a finding list separately.
  static String originalFindings(String stream) {
    var original = new StringBuilder();
    for (String line : stream.lines().toList()) {
      if (object(line).members().get("findings") instanceof JsonArray array) {
        for (var item : array.elements()) {
          original.append(original(assertInstanceOf(JsonObject.class, item))).append('\n');
        }
      }
    }
    return original.toString();
  }

  /// A whole file, a point, or a finding without a place.
  private static String location(JsonObject finding) {
    var fields = finding.members();
    if (!fields.containsKey("path")) return "";
    String path = string(finding, "path");
    if (!fields.containsKey("line")) return path;
    return path + ":" + number(finding, "line") + ":" + number(finding, "column");
  }

  private static int number(JsonObject object, String key) {
    return Math.toIntExact(assertInstanceOf(JsonInteger.class, object.members().get(key)).value());
  }

  /// The plain text layout of the stored cases, which use single-line ASCII source.
  private static String full(JsonObject finding, Map<String, byte[]> originals, Set<String> shown) {
    var explanation = assertInstanceOf(JsonObject.class, finding.members().get("explanation"));
    check(explanation);
    var fields = explanation.members();
    var output =
        new StringBuilder(string(explanation, "standing"))
            .append('[')
            .append(string(finding, "code"))
            .append("]: ")
            .append(Lines.printable(string(explanation, "summary")))
            .append('\n');
    String place = location(finding);
    if (!(fields.get("primary") instanceof JsonObject) && !place.isEmpty()) {
      output.append(" --> ").append(place).append('\n');
    }
    excerpts(output, finding, explanation, originals);
    for (var item : assertInstanceOf(JsonArray.class, fields.get("facts")).elements()) {
      var fact = assertInstanceOf(JsonObject.class, item);
      String name = string(fact, "name").replace('_', ' ');
      output
          .append("  = note: ")
          .append(Character.toUpperCase(name.charAt(0)))
          .append(name.substring(1))
          .append(' ')
          .append(Lines.printable(string(fact, "value")))
          .append('\n');
    }
    var steps = assertInstanceOf(JsonArray.class, fields.get("steps")).elements();
    String help = "";
    if (!steps.isEmpty()) {
      var step = assertInstanceOf(JsonObject.class, steps.getFirst());
      help = Lines.printable(string(step, "text"));
      if (step.members().get("example") instanceof JsonString example) {
        help += " " + Lines.printable(example.value());
      }
    } else if (fields.get("fixes") instanceof JsonArray fixes && !fixes.elements().isEmpty()) {
      var fix = assertInstanceOf(JsonObject.class, fixes.elements().getFirst());
      help = Lines.printable(string(fix, "title"));
    }
    if (!help.isEmpty() && shown.add(help)) {
      output.append("  = help: ").append(help);
      output.append('\n');
    }
    return output.toString();
  }

  /// The stored cases use ASCII source. Check each related location against the original line.
  private static void excerpts(
      StringBuilder output,
      JsonObject finding,
      JsonObject explanation,
      Map<String, byte[]> originals) {
    var fields = explanation.members();
    var places =
        assertInstanceOf(JsonArray.class, fields.get("related")).elements().stream()
            .map(item -> assertInstanceOf(JsonObject.class, item))
            .toList();
    int largest = finding.members().containsKey("line") ? number(finding, "line") : 1;
    if (fields.get("primary") instanceof JsonObject primary) {
      largest = coordinate(primary, "start", 0);
    }
    for (var place : places) largest = Math.max(largest, coordinate(place, "start", 0));
    int width = Integer.toString(largest).length();
    if (fields.get("primary") instanceof JsonObject primary) {
      int line = coordinate(primary, "start", 0);
      int start = coordinate(primary, "start", 1);
      int endLine = coordinate(primary, "end", 0);
      int end = coordinate(primary, "end", 1);
      output
          .append(" --> ")
          .append(string(primary, "path"))
          .append(':')
          .append(line)
          .append(':')
          .append(start);
      if (endLine != line) output.append(" to ").append(endLine).append(':').append(end);
      if (!string(primary, "message").equals(string(explanation, "summary"))) {
        output.append(": ").append(Lines.printable(string(primary, "message")));
      }
      output.append('\n');
      if (fields.get("source") instanceof JsonString source) {
        excerpt(
            output,
            width,
            line,
            source.value(),
            start,
            endLine == line ? end : source.value().length() + 1,
            "^");
      }
    } else if (fields.get("source") instanceof JsonString source) {
      int column = number(finding, "column");
      excerpt(output, width, number(finding, "line"), source.value(), column, column, "^");
    }
    for (var place : places) {
      String path = string(place, "path");
      int line = coordinate(place, "start", 0);
      int start = coordinate(place, "start", 1);
      output.append(" --> ").append(path).append(':').append(line).append(':').append(start);
      if (coordinate(place, "end", 0) != line) {
        output
            .append(" to ")
            .append(coordinate(place, "end", 0))
            .append(':')
            .append(coordinate(place, "end", 1));
      }
      output.append(": ").append(string(place, "message")).append('\n');
      if (originals.containsKey(path)) {
        String source =
            new String(originals.get(path), StandardCharsets.UTF_8).split("\\r?\\n", -1)[line - 1];
        int end =
            coordinate(place, "end", 0) == line ? coordinate(place, "end", 1) : source.length() + 1;
        excerpt(output, width, line, source, start, end, "-");
      }
    }
  }

  /// The zero-based slot in the JSON pair is a one-based source line or column.
  private static int coordinate(JsonObject range, String key, int index) {
    var pair = assertInstanceOf(JsonArray.class, range.members().get(key));
    return Math.toIntExact(assertInstanceOf(JsonInteger.class, pair.elements().get(index)).value());
  }

  /// Compare the expected gutter and marks independently for the cases' short lines.
  private static void excerpt(
      StringBuilder output,
      int width,
      int number,
      String source,
      int start,
      int end,
      String marker) {
    String line = Integer.toString(number);
    String gutter = " ".repeat(width);
    int offset = start - 1;
    int length = Math.max(1, end - start);
    if (source.length() > 120) {
      var clipped = TerminalColumns.show(source, start, end);
      source = clipped.text();
      offset = clipped.offset();
      length = clipped.width();
    }
    output
        .append(gutter)
        .append(" |\n")
        .append(" ".repeat(width - line.length()))
        .append(line)
        .append(" | ")
        .append(source)
        .append('\n')
        .append(gutter)
        .append(" | ")
        .append(" ".repeat(offset))
        .append(marker.repeat(length))
        .append('\n');
  }
}

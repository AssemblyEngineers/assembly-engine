package org.assemblyengine.build.fixtures;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// What `ae/workspace/paint` answers, worked out from the parse tree and the rules of the kit grid
/// fixtures' README. It shares nothing with the engine's painter, so an edit both agree on is not
/// one painter's mistake.
final class KitPaintReference {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
  private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz";
  private static final int INVALID_PARAMS = -32602;
  private static final int REQUEST_FAILED = -32803;

  /// The new text of a half-open range of the given text, in code points.
  record Change(int start, int end, String newText) {}

  /// A paint's answer.
  sealed interface Answer permits Painted, Refused {}

  /// The edits in ascending order, and the kit the painted text has to read as.
  record Painted(List<Change> edits, ObjectNode kit) implements Answer {
    Painted {
      edits = List.copyOf(edits);
    }
  }

  /// The error of a paint that cannot be answered, with its `data` when it has one.
  record Refused(int code, String message, Map<String, String> data) implements Answer {
    Refused {
      data = new LinkedHashMap<>(data);
    }

    /// The error object of the response.
    ObjectNode error() {
      ObjectNode error = JSON.createObjectNode().put("code", code).put("message", message);
      if (!data.isEmpty()) {
        ObjectNode named = error.putObject("data");
        data.forEach(named::put);
      }
      return error;
    }
  }

  private final Language.Source source;
  private final List<KitReference.Entry> entries;
  private final ObjectNode kit;
  // The paint of each letter, in the order of the legend, with the new letters at the end.
  private final Map<String, String> legend = new LinkedHashMap<>();
  private final List<Change> changes = new ArrayList<>();

  private KitPaintReference(Language.Source source) {
    this.source = source;
    this.entries = KitReference.entries(source);
    this.kit = KitModel.of(source);
    kit.path("legend")
        .forEach(letter ->
            legend.put(letter.path("letter").asString(), letter.path("paint").asString()));
  }

  /// Whether the file has no finding when it is read with no registry.
  static boolean readable(Language.Reading reading) {
    return KitSyntax.findings(reading).isEmpty()
        && KitReference.findings(reading.source(), Optional.empty(), Optional.empty()).isEmpty();
  }

  /// Answers a paint of `sections` in a file, once the rest of the params have their form.
  static Answer paint(Language.Reading reading, JsonNode sections) {
    if (!formed(sections)) {
      return new Refused(INVALID_PARAMS, "Invalid params", Map.of());
    }
    if (!readable(reading)) {
      return new Refused(REQUEST_FAILED, "Unreadable kit", Map.of());
    }

    var reference = new KitPaintReference(reading.source());
    Optional<Refused> refused = reference.judge(sections);
    if (refused.isPresent()) {
      return refused.orElseThrow();
    }
    return reference.paint(sections);
  }

  /// Whether the sections have the form of the params and give no section twice.
  private static boolean formed(JsonNode sections) {
    if (!sections.isArray()) {
      return false;
    }
    var names = new LinkedHashSet<String>();
    for (JsonNode section : sections) {
      if (!section.isObject()
          || section.size() != 2
          || !name(section.path("name"))
          || !section.path("cells").isArray()
          || !names.add(section.path("name").asString())) {
        return false;
      }
      for (JsonNode row : section.path("cells")) {
        if (!row.isArray()) {
          return false;
        }
        for (JsonNode cell : row) {
          if (!cell.isNull() && !name(cell)) {
            return false;
          }
        }
      }
    }
    return true;
  }

  private static boolean name(JsonNode value) {
    return value.isString() && NAME.matcher(value.asString()).matches();
  }

  // The refusals that name a section, each looked for over the whole request before the next.
  private Optional<Refused> judge(JsonNode sections) {
    for (JsonNode asked : sections) {
      String name = asked.path("name").asString();
      if (current(name).isEmpty()) {
        return Optional.of(refusal("Unknown section", Map.of("section", name)));
      }
    }
    for (JsonNode asked : sections) {
      String name = asked.path("name").asString();
      JsonNode current = current(name).orElseThrow();
      int width = current.path("width").asInt();
      boolean fits = asked.path("cells").size() == current.path("height").asInt();
      for (JsonNode row : asked.path("cells")) {
        fits &= row.size() == width;
      }
      if (!fits) {
        return Optional.of(refusal("Invalid grid", Map.of("section", name)));
      }
    }

    var paints = new LinkedHashSet<String>();
    kit.path("roles").forEach(role -> paints.add(role.path("name").asString()));
    kit.path("braces").forEach(brace -> paints.add(brace.path("name").asString()));
    for (JsonNode asked : sections) {
      for (JsonNode row : asked.path("cells")) {
        for (JsonNode cell : row) {
          if (!cell.isNull() && !paints.contains(cell.asString())) {
            var data = new LinkedHashMap<String, String>();
            data.put("section", asked.path("name").asString());
            data.put("paint", cell.asString());
            return Optional.of(refusal("Unknown paint", data));
          }
        }
      }
    }
    return Optional.empty();
  }

  private static Refused refusal(String message, Map<String, String> data) {
    return new Refused(INVALID_PARAMS, message, data);
  }

  private Optional<JsonNode> current(String section) {
    for (JsonNode candidate : kit.path("sections")) {
      if (candidate.path("name").asString().equals(section)) {
        return Optional.of(candidate);
      }
    }
    return Optional.empty();
  }

  // Sections in the order of the file, so that new letters are given in that order.
  private Answer paint(JsonNode sections) {
    var asked = new LinkedHashMap<String, JsonNode>();
    sections.forEach(section -> asked.put(section.path("name").asString(), section.path("cells")));
    int given = legend.size();

    for (JsonNode current : kit.path("sections")) {
      JsonNode cells = asked.get(current.path("name").asString());
      if (cells == null) {
        continue;
      }
      List<Ebnf.Symbol> rows = rows(current.path("name").asString());
      for (int row = 0; row < rows.size(); row++) {
        Optional<Refused> refused =
            row(rows.get(row), (ArrayNode) current.path("cells").path(row), cells.path(row));
        if (refused.isPresent()) {
          return refused.orElseThrow();
        }
      }
    }

    List<Map.Entry<String, String>> added =
        new ArrayList<>(legend.entrySet()).subList(given, legend.size());
    if (!added.isEmpty()) {
      insert(added);
    }
    changes.sort(Comparator.comparingInt(Change::start));
    return new Painted(changes, kit);
  }

  // Redraws one row, giving a letter to each paint that a changed cell needs and has none, and puts
  // the asked cells into the kit that the painted text has to read as.
  private Optional<Refused> row(Ebnf.Symbol string, ArrayNode current, JsonNode asked) {
    var drawn = new StringBuilder(KitReference.string(source.text(), string));
    boolean changed = false;
    for (int column = 0; column < current.size(); column++) {
      JsonNode cell = asked.path(column);
      if (cell.equals(current.path(column))) {
        continue;
      }
      String letter = ".";
      if (!cell.isNull()) {
        Optional<String> chosen = letter(cell.asString());
        if (chosen.isEmpty()) {
          return Optional.of(
              new Refused(REQUEST_FAILED, "No letter left", Map.of("paint", cell.asString())));
        }
        letter = chosen.orElseThrow();
      }
      drawn.replace(column, column + 1, letter);
      current.set(column, cell);
      changed = true;
    }

    if (changed) {
      changes.add(new Change(string.start() + 1, string.end() - 1, drawn.toString()));
    }
    return Optional.empty();
  }

  private Optional<String> letter(String paint) {
    for (var entry : legend.entrySet()) {
      if (entry.getValue().equals(paint)) {
        return Optional.of(entry.getKey());
      }
    }
    String candidates = paint + ALPHABET;
    for (int i = 0; i < candidates.length(); i++) {
      String letter = candidates.substring(i, i + 1);
      if (ALPHABET.contains(letter) && !legend.containsKey(letter)) {
        legend.put(letter, paint);
        kit.withArray("legend").addObject().put("letter", letter).put("paint", paint);
        return Optional.of(letter);
      }
    }
    return Optional.empty();
  }

  private List<Ebnf.Symbol> rows(String section) {
    KitReference.Entry entry =
        entries.stream()
            .filter(e -> e.type().equals("section") && e.name().equals(section))
            .findFirst()
            .orElseThrow();
    return ShapeSyntax.items(value(entry.record(), "rows")).stream()
        .map(item -> item.first("scalar").first("String"))
        .toList();
  }

  private Ebnf.Symbol value(Ebnf.Symbol record, String key) {
    return ShapeSyntax.members(record).stream()
        .filter(member -> Language.spelling(source.text(), member.first("Name")).equals(key))
        .map(ShapeSyntax::value)
        .findFirst()
        .orElseThrow();
  }

  // Writes the new letters into the legend's record.
  private void insert(List<Map.Entry<String, String>> added) {
    int[] text = source.text();
    KitReference.Entry entry =
        entries.stream().filter(e -> e.type().equals("kit")).findFirst().orElseThrow();
    Ebnf.Symbol record = value(entry.record(), "legend");
    List<String> written =
        added.stream().map(letter -> letter.getKey() + " = " + letter.getValue()).toList();
    var following = new StringBuilder();
    written.forEach(member -> following.append(' ').append(member));

    List<Ebnf.Symbol> members = ShapeSyntax.members(record);
    if (members.isEmpty()) {
      int at = record.start() + 1;
      changes.add(new Change(at, at, following + (text[at] == '}' ? " " : "")));
      return;
    }

    Ebnf.Symbol last = members.getLast();
    int end = ShapeSyntax.value(last).end();
    int closing = record.end() - 1;
    int feed = end;
    while (feed < closing && text[feed] != '\n') {
      feed++;
    }
    if (feed == closing) {
      changes.add(new Change(end, end, following.toString()));
      return;
    }

    int start = last.first("Name").start();
    while (start > 0 && text[start - 1] != '\n') {
      start--;
    }
    var indent = new StringBuilder();
    for (int i = start; text[i] == ' ' || text[i] == '\t'; i++) {
      indent.appendCodePoint(text[i]);
    }
    String lineBreak = text[feed - 1] == '\r' ? "\r\n" : "\n";
    var lines = new StringBuilder();
    written.forEach(member -> lines.append(indent).append(member).append(lineBreak));
    changes.add(new Change(feed + 1, feed + 1, lines.toString()));
  }

  /// The text with the edits applied, which are in ascending order.
  static String apply(int[] text, List<Change> edits) {
    var painted = new StringBuilder();
    int from = 0;
    for (Change edit : edits) {
      painted.append(new String(text, from, edit.start() - from)).append(edit.newText());
      from = edit.end();
    }
    return painted.append(new String(text, from, text.length - from)).toString();
  }
}

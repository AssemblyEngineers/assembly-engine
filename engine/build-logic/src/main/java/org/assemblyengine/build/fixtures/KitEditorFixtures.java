package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Answers editor requests on a kit from its open text and the registry dump, with a scanner and
/// rules of its own, written from "A kit in an editor" of the kit fixtures' README. The scanner
/// takes a kit that no grammar matches, since completion is asked for in text that is half written.
final class KitEditorFixtures {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern TOKEN =
      Pattern.compile(
          "(#[^\n]*)|(\"(?:\\\\.|[^\"\\\\\n])*\"?)|([a-z][a-z0-9_]*)|(-?[0-9]+(?:\\.[0-9]+)?)|(\\S)");
  private static final Map<String, Map<String, String>> KEYS =
      Map.of(
          "kit",
          Map.of(
              "version", "integer",
              "roles", "record of block strings",
              "legend", "record of words"),
          "brace",
          Map.of(
              "flat", "block string",
              "gentle", "block string",
              "diagonal", "block string",
              "steep", "block string"),
          "section",
          Map.of("bay", "integer", "at", "list of two integers", "rows", "list of strings"),
          "part",
          Map.of("cells", "list of records", "else", "word, optional"),
          "cell",
          Map.of("at", "list of three integers", "role", "word"));

  /// What a token of a kit is.
  private enum Shape {
    COMMENT,
    STRING,
    WORD,
    NUMBER,
    MARK
  }

  /// A token at character offsets.
  private record Token(Shape shape, int start, int end, String text) {
    boolean is(String mark) {
      return shape == Shape.MARK && text.equals(mark);
    }
  }

  /// An entry, by its type, its name and the token that opens it.
  private record Entry(String type, String name, int open) {}

  /// An open brace or bracket and the key whose value it opens.
  private record Frame(int open, String key) {}

  /// Where a walk over the tokens stands: the entry it is in, the braces and brackets open in it,
  /// the key that waits for its value and the words that start no entry yet.
  private static final class Walk {
    private Entry entry;
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    private String pending;
    private final List<Token> loose = new ArrayList<>();

    /// The keys that lead to where the walk stands, outermost first.
    private List<String> chain() {
      var chain = new ArrayList<String>();
      frames
          .descendingIterator()
          .forEachRemaining(frame -> {
            if (!frame.key().isEmpty()) chain.add(frame.key());
          });
      if (pending != null) chain.add(pending);
      return chain;
    }
  }

  /// A word, string or number of an entry, by the keys that lead to it.
  private record Spot(Token token, Entry entry, int frame, List<String> chain, boolean isKey) {}

  private final Path site;
  private final String text;
  private final List<Token> tokens = new ArrayList<>();
  private final List<Entry> entries = new ArrayList<>();
  private final List<Spot> spots = new ArrayList<>();

  KitEditorFixtures(Path site, String text) {
    this.site = site;
    this.text = text;
    var found = TOKEN.matcher(text);
    while (found.find()) {
      int group = 1;
      while (found.group(group) == null) group++;
      tokens.add(new Token(Shape.values()[group - 1], found.start(), found.end(), found.group()));
    }
    var walk = new Walk();
    List<Token> code = code(tokens.size());
    for (int i = 0; i < code.size(); i++) {
      step(walk, code, i);
    }
  }

  /// The tokens before an index that are no comment.
  private List<Token> code(int limit) {
    return tokens.subList(0, limit).stream()
        .filter(token -> token.shape() != Shape.COMMENT)
        .toList();
  }

  /// Takes one token, recording an entry at its brace and a spot at each word, string and number.
  private void step(Walk walk, List<Token> code, int at) {
    Token token = code.get(at);
    if (walk.entry == null) {
      walk.loose.add(token);
      int size = walk.loose.size();
      if (token.is("{")
          && size > 2
          && walk.loose.get(size - 2).shape() == Shape.WORD
          && walk.loose.get(size - 3).shape() == Shape.WORD) {
        walk.entry =
            new Entry(
                walk.loose.get(size - 3).text(), walk.loose.get(size - 2).text(), token.start());
        walk.frames.push(new Frame(token.start(), ""));
        walk.loose.clear();
        if (entries.stream().noneMatch(walk.entry::equals)) entries.add(walk.entry);
      }
      return;
    }

    if (token.is("{") || token.is("[")) {
      String key = walk.pending == null ? "" : walk.pending;
      walk.frames.push(new Frame(token.start(), key));
      walk.pending = null;
    } else if (token.is("}") || token.is("]")) {
      walk.pending = null;
      walk.frames.pop();
      if (walk.frames.isEmpty()) walk.entry = null;
    } else if (token.shape() != Shape.MARK) {
      boolean isKey =
          token.shape() == Shape.WORD && at + 1 < code.size() && code.get(at + 1).is("=");
      if (isKey) walk.pending = null;
      var chain = walk.chain();
      if (isKey) chain.add(token.text());
      spots.add(new Spot(token, walk.entry, walk.frames.peek().open(), chain, isKey));
      walk.pending = isKey ? token.text() : null;
    }
  }

  /// The completions at a character offset.
  JsonNode completion(int cursor) throws IOException {
    var items = new TreeMap<String, JsonNode>(ReferenceJson::compareCodePoints);
    complete(cursor, items);
    var result = JSON.createObjectNode().put("isIncomplete", false);
    result.set("items", JSON.valueToTree(items.values()));
    return result;
  }

  private void complete(int cursor, Map<String, JsonNode> items) throws IOException {
    int before = 0;
    while (before < tokens.size() && tokens.get(before).start() < cursor) before++;
    Token under =
        before > 0 && tokens.get(before - 1).end() >= cursor ? tokens.get(before - 1) : null;
    if (under != null && under.shape() == Shape.COMMENT) return;

    boolean closed = under != null && under.text().length() > 1 && under.text().endsWith("\"");
    boolean quoted =
        under != null && under.shape() == Shape.STRING && (!closed || cursor < under.end());
    boolean typing = under != null && under.shape() == Shape.WORD;
    String prefix = typing ? text.substring(under.start(), cursor) : "";
    var walk = new Walk();
    List<Token> code = code(quoted || typing ? before - 1 : before);
    for (int i = 0; i < code.size(); i++) {
      // The token after a word says whether the word is a key, so the whole text is looked at.
      step(walk, code(tokens.size()), i);
    }

    if (walk.entry == null) {
      if (walk.loose.isEmpty() && !quoted) entryTypes(prefix, items);
      return;
    }
    // A finished number or string is still the value the cursor is in.
    if (under != null
        && !quoted
        && (under.shape() == Shape.NUMBER || under.shape() == Shape.STRING)) {
      return;
    }
    if (walk.pending != null) {
      String path = walk.entry.type() + "." + String.join(".", walk.chain());
      String written = quoted ? text.substring(under.start() + 1, cursor) : null;
      value(walk, path, written, prefix, under, items);
      return;
    }
    if (quoted) return;
    keys(walk, prefix, items);
  }

  private void entryTypes(String prefix, Map<String, JsonNode> items) {
    boolean held = entries.stream().anyMatch(entry -> entry.type().equals("kit"));
    for (String type : List.of("brace", "kit", "part", "section")) {
      if (type.startsWith(prefix) && !(held && type.equals("kit"))) {
        items.put(type, item(type, 7, "kit"));
      }
    }
  }

  /// The keys of the entry or the cell that the walk stands in and that it does not write.
  private void keys(Walk walk, String prefix, Map<String, JsonNode> items) {
    String type = null;
    if (walk.frames.size() == 1) type = walk.entry.type();
    if (walk.entry.type().equals("part")
        && walk.frames.size() == 3
        && walk.chain().equals(List.of("cells"))) {
      type = "cell";
    }
    if (type == null || !KEYS.containsKey(type)) return;

    var written = new LinkedHashSet<String>();
    for (Spot spot : spots) {
      if (spot.isKey() && spot.frame() == walk.frames.peek().open()) {
        written.add(spot.token().text());
      }
    }
    for (var key : KEYS.get(type).entrySet()) {
      if (key.getKey().startsWith(prefix) && !written.contains(key.getKey())) {
        items.put(key.getKey(), item(key.getKey(), 10, key.getValue()));
      }
    }
  }

  /// What the value of a key takes: a name of the kit, or a part of a block string.
  private void value(
      Walk walk,
      String path,
      String written,
      String prefix,
      Token under,
      Map<String, JsonNode> items)
      throws IOException {
    boolean role = path.startsWith("kit.roles.") && walk.frames.size() == 2;
    boolean band = walk.entry.type().equals("brace") && KEYS.get("brace").containsKey(walk.pending);
    if ((role || band) && written != null) {
      blocks(written, under.text().substring(1), items);
      return;
    }
    if (written != null) return;

    var names = new LinkedHashMap<String, String>();
    if (path.startsWith("kit.legend.") && walk.frames.size() == 2) {
      roles().forEach(name -> names.put(name, "role"));
      named("brace").forEach(name -> names.putIfAbsent(name, "brace"));
    } else if (path.equals("part.cells.role")) {
      roles().forEach(name -> names.put(name, "role"));
    } else if (path.equals("part.else")) {
      named("part").stream()
          .filter(name -> !name.equals(walk.entry.name()))
          .forEach(name -> names.put(name, "part"));
    }
    for (var name : names.entrySet()) {
      if (name.getKey().startsWith(prefix)) {
        items.put(name.getKey(), item(name.getKey(), 6, name.getValue()));
      }
    }
  }

  /// The keys of the first `roles` of the first `kit` entry.
  private Set<String> roles() {
    var roles = new LinkedHashSet<String>();
    Entry kit =
        entries.stream().filter(entry -> entry.type().equals("kit")).findFirst().orElse(null);
    int frame = -1;
    for (Spot spot : spots) {
      if (spot.entry().equals(kit)
          && spot.chain().size() == 2
          && spot.isKey()
          && spot.chain().getFirst().equals("roles")) {
        if (frame < 0) frame = spot.frame();
        if (frame == spot.frame()) roles.add(spot.token().text());
      }
    }
    return roles;
  }

  private Set<String> named(String type) {
    var names = new LinkedHashSet<String>();
    entries.stream()
        .filter(entry -> entry.type().equals(type))
        .forEach(entry -> names.add(entry.name()));
    return names;
  }

  /// Block ids before the bracket, and inside it the properties not given or a property's values.
  private void blocks(String written, String after, Map<String, JsonNode> items)
      throws IOException {
    Path store = site.resolve(".ae/registry");
    if (!Files.isDirectory(store)) return;
    Path dump;
    try (Stream<Path> files = Files.list(store)) {
      dump = files.findFirst().orElseThrow();
    }
    JsonNode blocks = JSON.readTree(Files.readAllBytes(dump)).path("blocks");

    int bracket = written.indexOf('[');
    if (bracket < 0) {
      for (var block : blocks.properties()) {
        if (block.getKey().startsWith(written)) {
          items.put(block.getKey(), item(block.getKey(), 12, "block"));
        }
      }
      return;
    }

    JsonNode states = blocks.path(written.substring(0, bracket)).path("states").path("properties");
    String inside = written.substring(bracket + 1);
    if (inside.contains("]")) return;
    String[] parts = inside.split(",", -1);
    String current = parts[parts.length - 1];
    if (current.contains("=")) {
      String name = current.substring(0, current.indexOf('='));
      for (JsonNode value : states.path(name)) {
        items.put(value.asString(), item(value.asString(), 20, name));
      }
      return;
    }

    String whole = after.substring(after.indexOf('[') + 1).split("[\\]\"]", -1)[0];
    var all = new ArrayList<>(Arrays.asList(whole.split(",", -1)));
    if (parts.length - 1 < all.size()) all.remove(parts.length - 1);
    var given = new LinkedHashSet<String>();
    all.forEach(property -> given.add(property.split("=", -1)[0]));
    for (var property : states.properties()) {
      if (property.getKey().startsWith(current) && !given.contains(property.getKey())) {
        var values = new ArrayList<String>();
        property.getValue().forEach(value -> values.add(value.asString()));
        items.put(property.getKey(), item(property.getKey(), 10, String.join(", ", values)));
      }
    }
  }

  private static JsonNode item(String label, int kind, String detail) {
    return JSON.createObjectNode().put("label", label).put("kind", kind).put("detail", detail);
  }
}

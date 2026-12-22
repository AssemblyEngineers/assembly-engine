package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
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

  /// An entry, by the tokens of its type and its name.
  private record Entry(Token kind, Token label) {
    String type() {
      return kind.text();
    }

    String name() {
      return label.text();
    }
  }

  /// The words a hover's title can start with, over a range of characters.
  record Said(String head, int start, int end) {}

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
      outside(walk, token);
    } else if (token.is("{") || token.is("[")) {
      String key = walk.pending == null ? "" : walk.pending;
      walk.frames.push(new Frame(token.start(), key));
      walk.pending = null;
    } else if (token.is("}") || token.is("]")) {
      walk.pending = null;
      walk.frames.pop();
      if (walk.frames.isEmpty()) walk.entry = null;
    } else if (token.shape() != Shape.MARK) {
      spot(walk, code, at);
    }
  }

  /// Takes a token before an entry, which the brace after a type and a name opens.
  private void outside(Walk walk, Token token) {
    walk.loose.add(token);
    int size = walk.loose.size();
    if (token.is("{")
        && size > 2
        && walk.loose.get(size - 2).shape() == Shape.WORD
        && walk.loose.get(size - 3).shape() == Shape.WORD) {
      walk.entry = new Entry(walk.loose.get(size - 3), walk.loose.get(size - 2));
      walk.frames.push(new Frame(token.start(), ""));
      walk.loose.clear();
      if (entries.stream().noneMatch(walk.entry::equals)) entries.add(walk.entry);
    }
  }

  /// Takes a word, string or number of an entry, a key when `=` follows the word.
  private void spot(Walk walk, List<Token> code, int at) {
    Token token = code.get(at);
    boolean isKey = token.shape() == Shape.WORD && at + 1 < code.size() && code.get(at + 1).is("=");
    if (isKey) walk.pending = null;
    var chain = walk.chain();
    if (isKey) chain.add(token.text());
    spots.add(new Spot(token, walk.entry, walk.frames.peek().open(), chain, isKey));
    walk.pending = isKey ? token.text() : null;
  }

  /// What a hover at a character offset is about: an entry type, a key of an entry, a role, a brace
  /// or a letter.
  Optional<Said> hover(int cursor) {
    for (Entry entry : entries) {
      if (!KEYS.containsKey(entry.type()) || entry.type().equals("cell")) continue;
      if (on(entry.kind(), cursor)) return said(entry.type(), entry.kind());
    }
    for (Spot spot : spots) {
      if (on(spot.token(), cursor)
          && spot.isKey()
          && spot.chain().size() == 1
          && KEYS.getOrDefault(spot.entry().type(), Map.of()).containsKey(spot.token().text())) {
        return said(spot.token().text(), spot.token());
      }
    }
    return uses().stream()
        .filter(use -> use.start() <= cursor && cursor < use.end())
        .findFirst()
        .map(use ->
            new Said(
                use.name().sort() == Sort.LETTER
                    ? use.name().name()
                    : use.name().sort().name().toLowerCase(Locale.ROOT),
                use.start(),
                use.end()))
        .filter(said -> !said.head().equals("part"));
  }

  /// A range of characters.
  record Place(int start, int end) {}

  /// The declaration of the name used at a character offset.
  List<Place> definition(int cursor) {
    List<Use> uses = uses();
    return nameAt(uses, cursor)
        .filter(use -> !use.declares())
        .map(use ->
            uses.stream()
                .filter(other -> other.declares() && other.name().equals(use.name()))
                .map(other -> new Place(other.start(), other.end()))
                .toList())
        .orElse(List.of());
  }

  /// The uses of the name at a character offset, with its declaration when asked.
  List<Place> references(int cursor, boolean declaration) {
    List<Use> uses = uses();
    return nameAt(uses, cursor)
        .map(found ->
            uses.stream()
                .filter(other -> other.name().equals(found.name()))
                .filter(other -> declaration || !other.declares())
                .map(other -> new Place(other.start(), other.end()))
                .toList())
        .orElse(List.of());
  }

  private static Optional<Use> nameAt(List<Use> uses, int cursor) {
    return uses.stream().filter(use -> use.start() <= cursor && cursor < use.end()).findFirst();
  }

  private static boolean on(Token token, int cursor) {
    return token.start() <= cursor && cursor < token.end();
  }

  private static Optional<Said> said(String head, Token token) {
    return Optional.of(new Said(head, token.start(), token.end()));
  }

  /// The kinds of name a kit declares.
  private enum Sort {
    ROLE,
    BRACE,
    PART,
    LETTER
  }

  private record Name(Sort sort, String name) {}

  /// Where a name is written, as its declaration or a use of it, at character offsets.
  private record Use(Name name, int start, int end, boolean declares) {
    static Use declared(Sort sort, Token token) {
      return new Use(new Name(sort, token.text()), token.start(), token.end(), true);
    }

    static Use used(Sort sort, Token token) {
      return new Use(new Name(sort, token.text()), token.start(), token.end(), false);
    }
  }

  /// Every declaration and use of a name, in the order of the file.
  private List<Use> uses() {
    Map<String, Token> roles = keysOfKit("roles");
    Map<String, Token> letters = keysOfKit("legend");
    letters.keySet().removeIf(letter -> letter.length() != 1);
    var declared = new Declared(roles, letters, labels("brace"), labels("part"));

    var uses = new ArrayList<Use>();
    roles.values().forEach(token -> uses.add(Use.declared(Sort.ROLE, token)));
    letters.values().forEach(token -> uses.add(Use.declared(Sort.LETTER, token)));
    declared.braces().values().forEach(token -> uses.add(Use.declared(Sort.BRACE, token)));
    declared.parts().values().forEach(token -> uses.add(Use.declared(Sort.PART, token)));
    int legend = legendFrame();
    spots.stream()
        .filter(spot -> !spot.isKey())
        .forEach(spot -> uses.addAll(usedBy(spot, legend, declared)));
    uses.sort(Comparator.comparingInt(Use::start));
    return uses;
  }

  /// The names a kit declares, each at the token that declares it first.
  private record Declared(
      Map<String, Token> roles,
      Map<String, Token> letters,
      Map<String, Token> braces,
      Map<String, Token> parts) {}

  /// The entries of a type by their names, each at the label of the first one.
  private Map<String, Token> labels(String type) {
    var labels = new LinkedHashMap<String, Token>();
    entries.stream()
        .filter(entry -> entry.type().equals(type))
        .forEach(entry -> labels.putIfAbsent(entry.name(), entry.label()));
    return labels;
  }

  /// The names a value uses, by where it stands in its entry.
  private List<Use> usedBy(Spot spot, int legend, Declared declared) {
    String word = spot.token().text();
    String path = spot.entry().type() + "." + String.join(".", spot.chain());
    boolean role = declared.roles().containsKey(word);
    if (spot.frame() == legend && spot.chain().getLast().length() == 1) {
      if (role) return List.of(Use.used(Sort.ROLE, spot.token()));
      boolean brace = declared.braces().containsKey(word);
      return brace ? List.of(Use.used(Sort.BRACE, spot.token())) : List.of();
    }
    if (path.equals("part.cells.role") && role) {
      return List.of(Use.used(Sort.ROLE, spot.token()));
    }
    if (path.equals("part.else") && declared.parts().containsKey(word)) {
      return List.of(Use.used(Sort.PART, spot.token()));
    }
    if (path.equals("section.rows") && spot.token().shape() == Shape.STRING) {
      return letters(spot.token(), declared.letters().keySet());
    }
    return List.of();
  }

  /// The letters of a row that the legend declares.
  private List<Use> letters(Token row, Set<String> declared) {
    var uses = new ArrayList<Use>();
    for (int i = row.start() + 1; i < row.end(); i++) {
      String letter = text.substring(i, i + 1);
      if (declared.contains(letter)) {
        uses.add(new Use(new Name(Sort.LETTER, letter), i, i + 1, false));
      }
    }
    return uses;
  }

  /// The frame of the first `legend` of the first `kit` entry, or -1.
  private int legendFrame() {
    Entry kit = kit();
    return spots.stream()
        .filter(spot -> spot.entry().equals(kit) && spot.chain().size() == 2)
        .filter(spot -> spot.chain().getFirst().equals("legend"))
        .mapToInt(Spot::frame)
        .findFirst()
        .orElse(-1);
  }

  private Entry kit() {
    return entries.stream().filter(entry -> entry.type().equals("kit")).findFirst().orElse(null);
  }

  /// The keys of a record of the first `kit` entry, each by the first token that writes it.
  private Map<String, Token> keysOfKit(String record) {
    var keys = new LinkedHashMap<String, Token>();
    Entry kit = kit();
    int frame = -1;
    for (Spot spot : spots) {
      if (spot.entry().equals(kit)
          && spot.isKey()
          && spot.chain().size() == 2
          && spot.chain().getFirst().equals(record)) {
        if (frame < 0) frame = spot.frame();
        if (frame == spot.frame()) keys.putIfAbsent(spot.token().text(), spot.token());
      }
    }
    return keys;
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
    At at = at(cursor);
    Token under = at.under();
    if (under != null && under.shape() == Shape.COMMENT) return;

    boolean quoted = at.written() != null;
    Walk walk = at.walk();
    if (walk.entry == null) {
      if (walk.loose.isEmpty() && !quoted) entryTypes(at.prefix(), items);
      return;
    }
    // A finished number or string is still the value the cursor is in.
    if (under != null
        && !quoted
        && (under.shape() == Shape.NUMBER || under.shape() == Shape.STRING)) {
      return;
    }
    if (walk.pending != null) {
      value(at, items);
    } else if (!quoted) {
      keys(walk, at.prefix(), items);
    }
  }

  /// What stands at a cursor: the token it touches, what is written of the string it is inside or
  /// null outside one, the word typed up to it and the walk over the tokens before.
  private record At(Token under, String written, String prefix, Walk walk) {}

  private At at(int cursor) {
    int before = 0;
    while (before < tokens.size() && tokens.get(before).start() < cursor) before++;
    Token under =
        before > 0 && tokens.get(before - 1).end() >= cursor ? tokens.get(before - 1) : null;
    String written = null;
    String prefix = "";
    if (under != null) {
      if (inString(under, cursor)) written = text.substring(under.start() + 1, cursor);
      if (under.shape() == Shape.WORD) prefix = text.substring(under.start(), cursor);
    }

    var walk = new Walk();
    List<Token> code = code(written != null || !prefix.isEmpty() ? before - 1 : before);
    for (int i = 0; i < code.size(); i++) {
      // The token after a word says whether the word is a key, so the whole text is looked at.
      step(walk, code(tokens.size()), i);
    }
    return new At(under, written, prefix, walk);
  }

  /// Whether a cursor that touches a token is inside a string, before its closing quote.
  private static boolean inString(Token under, int cursor) {
    if (under.shape() != Shape.STRING) return false;
    boolean closed = under.text().length() > 1 && under.text().endsWith("\"");
    return !closed || cursor < under.end();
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
  private void value(At at, Map<String, JsonNode> items) throws IOException {
    Walk walk = at.walk();
    String path = walk.entry.type() + "." + String.join(".", walk.chain());
    boolean role = path.startsWith("kit.roles.") && walk.frames.size() == 2;
    boolean band = walk.entry.type().equals("brace") && KEYS.get("brace").containsKey(walk.pending);
    if ((role || band) && at.written() != null) {
      blocks(at.written(), at.under().text().substring(1), items);
      return;
    }
    if (at.written() != null) return;

    var names = new LinkedHashMap<String, String>();
    if (path.startsWith("kit.legend.") && walk.frames.size() == 2) {
      keysOfKit("roles").keySet().forEach(name -> names.put(name, "role"));
      named("brace").forEach(name -> names.putIfAbsent(name, "brace"));
    } else if (path.equals("part.cells.role")) {
      keysOfKit("roles").keySet().forEach(name -> names.put(name, "role"));
    } else if (path.equals("part.else")) {
      named("part").stream()
          .filter(name -> !name.equals(walk.entry.name()))
          .forEach(name -> names.put(name, "part"));
    }
    for (var name : names.entrySet()) {
      if (name.getKey().startsWith(at.prefix())) {
        items.put(name.getKey(), item(name.getKey(), 6, name.getValue()));
      }
    }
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

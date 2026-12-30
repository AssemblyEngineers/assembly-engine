package org.assemblyengine.build.fixtures;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;

/// The findings of a kit file, worked out from the parse tree and the rules of the kit fixtures'
/// README. It shares nothing with the engine's reader, so a fixture both agree on is not one
/// reader's mistake.
final class KitReference {
  /// The keys of each entry, and whether each is required.
  private static final Map<String, Map<String, Boolean>> KEYS =
      Map.of(
          "kit", Map.of("version", true, "roles", true, "legend", true),
          "brace", Map.of("flat", true, "gentle", true, "diagonal", true, "steep", true),
          "section", Map.of("bay", true, "at", true, "rows", true),
          "part", Map.of("cells", true, "else", false));

  private static final Map<String, Boolean> CELL_KEYS = Map.of("at", true, "role", true);
  private static final List<String> SIDES = List.of("north", "south", "west", "east");

  static final Pattern BLOCK =
      Pattern.compile(
          "([a-z0-9_.-]+:[a-z0-9_./-]+)(?:\\[([a-z0-9_]+=[a-z0-9_]+(?:,[a-z0-9_]+=[a-z0-9_]+)*)])?");
  private static final int LONGEST_ID = 256;
  private static final int LONGEST_WORD = 64;

  private static final Comparator<Fault> ORDER =
      Comparator.comparingInt(Fault::line)
          .thenComparingInt(Fault::column)
          .thenComparing(Fault::code, ReferenceJson::compareCodePoints)
          .thenComparing(Fault::cause, ReferenceJson::compareCodePoints)
          .thenComparing(Fault::name, ReferenceJson::compareCodePoints);

  /// A finding of a kit file and what its message names.
  private record Fault(int line, int column, String code, String cause, String name) {}

  /// A top-level block of the file.
  record Entry(String type, String name, Ebnf.Symbol symbol, Ebnf.Symbol record) {}

  private final String path;
  private final int[] text;
  private final Optional<JsonNode> registry;
  private final Optional<JsonNode> families;
  private final List<Entry> entries;
  private final List<Fault> faults = new ArrayList<>();
  // Empty when the kit has no record to read them from, so that nothing is looked up there.
  private final Optional<Set<String>> roles;
  private final Optional<Set<String>> letters;

  private KitReference(
      Language.Source source, Optional<JsonNode> registry, Optional<JsonNode> families) {
    path = source.path();
    text = source.text();
    this.registry = registry;
    this.families = families;
    entries = entries(source);
    Optional<Entry> kit = named("kit").stream().findFirst();
    roles = kit.flatMap(entry -> names(entry, "roles"));
    letters = kit.flatMap(entry -> names(entry, "legend"));
  }

  /// The lines a kit's `findings.txt` holds, empty for a kit with no finding.
  static List<String> findings(
      Language.Source source, Optional<JsonNode> registry, Optional<JsonNode> families) {
    var reference = new KitReference(source, registry, families);
    reference.judge();
    return reference.faults.stream().sorted(ORDER).map(reference::line).toList();
  }

  /// The entries of a kit file, in order.
  static List<Entry> entries(Language.Source source) {
    return ShapeSyntax.blocks(source.tree().orElseThrow()).stream()
        .map(block -> {
          List<Ebnf.Symbol> names = block.all("Name");
          return new Entry(
              Language.spelling(source.text(), names.get(0)),
              Language.spelling(source.text(), names.get(1)),
              block,
              block.first("record"));
        })
        .toList();
  }

  /// The characters of a string value.
  static String string(int[] text, Ebnf.Symbol string) {
    String spelling = Language.spelling(text, string);
    return spelling.substring(1, spelling.length() - 1).replaceAll("\\\\(.)", "$1");
  }

  private String line(Fault fault) {
    return String.join(
        " ", fault.code(), fault.cause(), path, fault.line() + ":" + fault.column(), fault.name());
  }

  // Judging --------------------------------------------------------------------------------------

  private void judge() {
    List<Entry> kits = named("kit");
    if (!kits.isEmpty()) {
      Entry kit = kits.getFirst();
      for (Ebnf.Symbol version : values(kit.record(), "version")) {
        if (version.name().equals("Integer") && !Set.of("1", "2").contains(spelling(version))) {
          fault(version.start(), "AE2600", "unsupported_version", kit.name());
        }
      }
      if (!faults.isEmpty()) {
        return;
      }
    }

    entryNames(kits);
    kits.stream().limit(1).forEach(this::kit);
    named("brace").forEach(this::brace);
    named("section").forEach(this::section);
    named("part").forEach(this::part);
    loops();
  }

  private void entryNames(List<Entry> kits) {
    if (kits.isEmpty()) {
      fault(0, "AE2600", "no_kit", "kit");
    }
    kits.stream()
        .skip(1)
        .forEach(kit -> fault(kit.symbol().start(), "AE2600", "several", kit.name()));

    for (Entry entry : entries) {
      if (!KEYS.containsKey(entry.type())) {
        fault(entry.symbol().start(), "AE2600", "unknown_entry", entry.type());
        continue;
      }
      long same = named(entry.type()).stream().filter(e -> e.name().equals(entry.name())).count();
      boolean role = entry.type().equals("brace") && roles.orElse(Set.of()).contains(entry.name());
      if (!entry.type().equals("kit") && (same > 1 || role)) {
        int name = entry.symbol().all("Name").get(1).start();
        fault(name, "AE2600", "duplicate_name", entry.name());
      }
    }
  }

  private void kit(Entry kit) {
    var keys = new LinkedHashMap<>(KEYS.get("kit"));
    if (values(kit.record(), "version").stream()
        .findFirst()
        .map(this::spelling)
        .orElse("")
        .equals("2")) {
      keys.put("surfaces", true);
    }
    keys(kit.record(), keys, kit.symbol().start());
    values(kit.record(), "version").forEach(value -> typed(value, "Integer", "version"));

    for (Ebnf.Symbol value : values(kit.record(), "roles")) {
      if (typed(value, "record", "roles")) {
        repeated(value);
        for (Ebnf.Symbol member : ShapeSyntax.members(value)) {
          block(ShapeSyntax.value(member), name(member));
        }
      }
    }

    if (keys.containsKey("surfaces")) {
      for (Ebnf.Symbol value : values(kit.record(), "surfaces")) {
        surfaces(kit, value);
      }
    }
    for (Ebnf.Symbol value : values(kit.record(), "legend")) {
      if (typed(value, "record", "legend")) {
        repeated(value);
        ShapeSyntax.members(value).forEach(this::letter);
      }
    }
  }

  private void surfaces(Entry kit, Ebnf.Symbol record) {
    if (!typed(record, "record", "surfaces")) return;
    repeated(record);
    if (ShapeSyntax.members(record).isEmpty()) {
      fault(record.start(), "AE2605", "empty_surface", "surfaces");
    }
    for (Ebnf.Symbol member : ShapeSyntax.members(record)) {
      String role = name(member);
      if (roles.isPresent() && !roles.orElseThrow().contains(role)) {
        fault(member.start(), "AE2602", "undeclared_role", role);
      }
      Ebnf.Symbol list = ShapeSyntax.value(member);
      if (!listed(list, role, "record")) continue;
      if (ShapeSyntax.items(list).isEmpty()) {
        fault(list.start(), "AE2605", "empty_surface", role);
      }
      var states = new HashSet<State>();
      values(kit.record(), "roles").stream()
          .findFirst()
          .filter(value -> value.name().equals("record"))
          .flatMap(value -> values(value, role).stream().findFirst())
          .flatMap(this::state)
          .ifPresent(states::add);
      var heights = new HashSet<NumberSyntax.Value>();
      for (Ebnf.Symbol item : ShapeSyntax.items(list)) {
        variant(item, role, states, heights);
      }
    }
  }

  private void variant(
      Ebnf.Symbol item, String role, Set<State> states, Set<NumberSyntax.Value> heights) {
    keys(item, Map.of("block", true, "height", true), item.start());
    var blocks = values(item, "block");
    blocks.forEach(value -> block(value, "block"));
    if (!blocks.isEmpty()
        && state(blocks.getFirst()).filter(value -> !states.add(value)).isPresent()) {
      fault(blocks.getFirst().start(), "AE2605", "duplicate_state", role);
    }
    var written = values(item, "height");
    for (Ebnf.Symbol height : written) {
      if (!Set.of("Integer", "Decimal", "Fraction").contains(height.name())) {
        fault(height.start(), "AE2004", "wrong_type", "height");
      } else if (height == written.getFirst()) {
        var value = NumberSyntax.value(spelling(height)).orElseThrow();
        if (value.numerator().signum() <= 0
            || value.numerator().compareTo(value.denominator()) >= 0) {
          fault(height.start(), "AE2605", "invalid_height", role);
        } else if (!heights.add(value)) {
          fault(height.start(), "AE2605", "duplicate_height", role);
        }
      }
    }
  }

  private record State(String id, Map<String, String> properties) {}

  private Optional<State> state(Ebnf.Symbol value) {
    if (!value.name().equals("String")) return Optional.empty();
    Matcher block = BLOCK.matcher(string(text, value));
    if (!block.matches() || !sized(block)) return Optional.empty();
    var properties = new TreeMap<String, String>();
    registry.ifPresent(dump ->
        dump.path("blocks")
            .path(block.group(1))
            .path("states")
            .path("default")
            .properties()
            .forEach(entry -> properties.put(entry.getKey(), entry.getValue().asString())));
    properties.putAll(properties(block));
    return Optional.of(new State(block.group(1), properties));
  }

  private void letter(Ebnf.Symbol member) {
    if (name(member).length() != 1) {
      fault(member.start(), "AE2003", "unknown", name(member));
      return;
    }

    Ebnf.Symbol paint = ShapeSyntax.value(member);
    if (word(paint, name(member))
        && roles.isPresent()
        && !roles.get().contains(spelling(paint))
        && named("brace").stream().noneMatch(brace -> brace.name().equals(spelling(paint)))) {
      fault(paint.start(), "AE2602", "undeclared_role", spelling(paint));
    }
  }

  private void brace(Entry brace) {
    keys(brace.record(), KEYS.get("brace"), brace.symbol().start());
    for (String band : KEYS.get("brace").keySet()) {
      values(brace.record(), band).forEach(value -> block(value, band));
    }
  }

  private void block(Ebnf.Symbol value, String key) {
    if (!typed(value, "String", key)) {
      return;
    }

    String written = string(text, value);
    Matcher block = BLOCK.matcher(written);
    if (!block.matches() || !sized(block)) {
      fault(value.start(), "AE2601", "malformed_block", written);
    } else if (registry.isPresent()) {
      JsonNode family = registry.get().path("blocks").path(block.group(1));
      if (family.isMissingNode()) {
        fault(value.start(), "AE2601", "unlisted_block", written);
      } else if (!properties(block).entrySet().stream().allMatch(p -> takes(family, p))) {
        fault(value.start(), "AE2601", "invalid_state", written);
      } else if (families.isPresent() && undescribed(family, block)) {
        fault(value.start(), "AE2601", "undescribed_state", written);
      }
    }
  }

  // Whether a side or shape the block has is neither written nor described by a family. The sides
  // follow the neighbors only for a block that has all four.
  private boolean undescribed(JsonNode family, Matcher block) {
    JsonNode states = family.path("states").path("properties");
    var following = new ArrayList<String>();
    if (SIDES.stream().allMatch(states::has)) {
      following.addAll(SIDES);
    }
    if (states.has("shape")) {
      following.add("shape");
    }

    JsonNode declared = families.orElseThrow().path(block.group(1));
    Map<String, String> given = properties(block);
    return following.stream()
        .anyMatch(property -> !given.containsKey(property) && !described(declared, property));
  }

  private static boolean described(JsonNode family, String property) {
    JsonNode corner = family.path("corner").path("property");
    return family.path("connections").has(property)
        || (corner.isString() && corner.stringValue().equals(property))
        || family.path("merge").valueStream().anyMatch(m -> m.stringValue().equals(property));
  }

  private static boolean takes(JsonNode family, Map.Entry<String, String> property) {
    return family
        .path("states")
        .path("properties")
        .path(property.getKey())
        .valueStream()
        .anyMatch(value -> value.stringValue().equals(property.getValue()));
  }

  // Whether the id and every word are short enough and no property is given twice.
  private static boolean sized(Matcher block) {
    String list = Optional.ofNullable(block.group(2)).orElse("");
    int given = list.isEmpty() ? 0 : list.split(",").length;
    return block.group(1).length() <= LONGEST_ID
        && properties(block).size() == given
        && List.of(list.split("[,=]")).stream().allMatch(word -> word.length() <= LONGEST_WORD);
  }

  /// The properties a matched block string gives, in code point order of their names.
  static Map<String, String> properties(Matcher block) {
    var properties = new TreeMap<String, String>(ReferenceJson::compareCodePoints);
    String list = block.group(2);
    if (list != null) {
      for (String property : list.split(",")) {
        String[] sides = property.split("=");
        properties.put(sides[0], sides[1]);
      }
    }
    return properties;
  }

  private void section(Entry section) {
    keys(section.record(), KEYS.get("section"), section.symbol().start());
    for (Ebnf.Symbol bay : values(section.record(), "bay")) {
      if (typed(bay, "Integer", "bay") && Long.parseLong(spelling(bay)) < 1) {
        fault(bay.start(), "AE2603", "invalid_bay", section.name());
      }
    }

    // A letter the legend leaves out is raised once for the section, whichever rows hold it.
    var raised = new HashSet<String>();
    for (Ebnf.Symbol rows : values(section.record(), "rows")) {
      List<Ebnf.Symbol> words = unquoted(rows);
      if (!words.isEmpty()) {
        words.forEach(word -> fault(word.start(), "AE2004", "wrong_type", "rows"));
      } else if (listed(rows, "rows", "String")) {
        grid(section, scalars(rows), rows.start(), raised);
      }
    }

    Optional<List<Ebnf.Symbol>> grid =
        values(section.record(), "rows").stream()
            .limit(1)
            .filter(rows -> lists(rows, "String"))
            .map(this::scalars)
            .filter(rows -> !blank(rows))
            .findFirst();
    for (Ebnf.Symbol at : values(section.record(), "at")) {
      if (position(at, 2) && grid.isPresent()) {
        List<Long> place = scalars(at).stream().map(n -> Long.valueOf(spelling(n))).toList();
        boolean across = place.get(0) >= 0 && place.get(0) < width(grid.get().getFirst());
        boolean down = place.get(1) >= 0 && place.get(1) < grid.get().size();
        if (!across || !down) {
          fault(at.start(), "AE2603", "outside_grid", section.name());
        }
      }
    }
  }

  // The words of a list that holds nothing but strings and words, none for any other value.
  private List<Ebnf.Symbol> unquoted(Ebnf.Symbol rows) {
    if (!rows.name().equals("list")
        || !ShapeSyntax.items(rows).stream().allMatch(item -> !item.all("scalar").isEmpty())) {
      return List.of();
    }

    List<Ebnf.Symbol> items = scalars(rows);
    return items.stream().allMatch(item -> Set.of("String", "Word").contains(item.name()))
        ? items.stream().filter(item -> item.name().equals("Word")).toList()
        : List.of();
  }

  private boolean blank(List<Ebnf.Symbol> rows) {
    return rows.isEmpty() || width(rows.getFirst()) == 0;
  }

  private int width(Ebnf.Symbol row) {
    return string(text, row).codePointCount(0, string(text, row).length());
  }

  private void grid(Entry section, List<Ebnf.Symbol> rows, int list, Set<String> raised) {
    if (blank(rows)) {
      fault(list, "AE2603", "empty_grid", section.name());
      return;
    }

    for (Ebnf.Symbol row : rows) {
      if (width(row) != width(rows.getFirst())) {
        fault(row.start(), "AE2603", "row_length", section.name());
      }
      for (int at = row.start() + 1; at < row.end() - 1; at++) {
        int cell = at;
        if (text[at] == '\\') {
          at++;
        }
        String character = Character.toString(text[at]);
        if (!character.equals(".")
            && letters.isPresent()
            && !letters.get().contains(character)
            && raised.add(character)) {
          fault(cell, "AE2602", "undeclared_letter", character);
        }
      }
    }
  }

  private void part(Entry part) {
    keys(part.record(), KEYS.get("part"), part.symbol().start());
    // A place is taken in the part, whichever list of cells takes it.
    var places = new HashSet<List<String>>();
    for (Ebnf.Symbol cells : values(part.record(), "cells")) {
      if (listed(cells, "cells", "record")) {
        ShapeSyntax.items(cells).forEach(cell -> cell(part, cell, places));
      }
    }

    for (Ebnf.Symbol other : values(part.record(), "else")) {
      if (word(other, "else")
          && named("part").stream().noneMatch(e -> e.name().equals(spelling(other)))) {
        fault(other.start(), "AE2602", "undeclared_part", spelling(other));
      }
    }
  }

  private void cell(Entry part, Ebnf.Symbol cell, Set<List<String>> places) {
    keys(cell, CELL_KEYS, cell.start());
    boolean first = true;
    for (Ebnf.Symbol at : values(cell, "at")) {
      // A repeated position is already a finding, so only the one that stands for it takes a place.
      if (position(at, 3)
          && first
          && !places.add(scalars(at).stream().map(this::spelling).toList())) {
        fault(at.start(), "AE2604", "duplicate_cell", part.name());
      }
      first = false;
    }
    for (Ebnf.Symbol role : values(cell, "role")) {
      if (word(role, "role") && roles.isPresent() && !roles.get().contains(spelling(role))) {
        fault(role.start(), "AE2602", "undeclared_role", spelling(role));
      }
    }
  }

  // A part is on a loop when following each part's first `else` comes back to it.
  private void loops() {
    var next = new LinkedHashMap<String, Ebnf.Symbol>();
    var seen = new HashSet<String>();
    for (Entry part : named("part")) {
      if (seen.add(part.name())) {
        values(part.record(), "else").stream()
            .limit(1)
            .filter(value -> value.name().equals("Word"))
            .forEach(value -> next.put(part.name(), value));
      }
    }

    next.forEach((part, value) -> {
      var passed = new LinkedHashSet<String>();
      Optional<String> at = Optional.of(spelling(value));
      while (at.isPresent() && passed.add(at.get())) {
        at = Optional.ofNullable(next.get(at.get())).map(this::spelling);
      }
      if (passed.contains(part)) {
        fault(value.start(), "AE2604", "else_loop", part);
      }
    });
  }

  // Keys and values ------------------------------------------------------------------------------

  private void keys(Ebnf.Symbol record, Map<String, Boolean> declared, int missingAt) {
    repeated(record);
    Set<String> written = new HashSet<>();
    for (Ebnf.Symbol member : ShapeSyntax.members(record)) {
      written.add(name(member));
      if (!declared.containsKey(name(member))) {
        fault(member.start(), "AE2003", "unknown", name(member));
      }
    }
    declared.forEach((key, required) -> {
      if (required && !written.contains(key)) {
        fault(missingAt, "AE2003", "missing", key);
      }
    });
  }

  private void repeated(Ebnf.Symbol record) {
    List<Ebnf.Symbol> members = ShapeSyntax.members(record);
    for (Ebnf.Symbol member : members) {
      if (members.stream().filter(other -> name(other).equals(name(member))).count() > 1) {
        fault(member.start(), "AE2003", "duplicate", name(member));
      }
    }
  }

  private boolean typed(Ebnf.Symbol value, String type, String key) {
    if (!value.name().equals(type)) {
      fault(value.start(), "AE2004", "wrong_type", key);
      return false;
    }
    return true;
  }

  private boolean word(Ebnf.Symbol value, String key) {
    if (value.name().equals("String")) {
      fault(value.start(), "AE2004", "quoted_word", key);
      return false;
    }
    return typed(value, "Word", key);
  }

  private boolean listed(Ebnf.Symbol value, String key, String item) {
    if (!lists(value, item)) {
      fault(value.start(), "AE2004", "wrong_type", key);
      return false;
    }
    return true;
  }

  private boolean position(Ebnf.Symbol value, int numbers) {
    if (!lists(value, "Integer") || ShapeSyntax.items(value).size() != numbers) {
      fault(value.start(), "AE2004", "wrong_type", "at");
      return false;
    }
    return true;
  }

  // Whether a value is a list whose every item is of one type, as an empty list is.
  private static boolean lists(Ebnf.Symbol value, String type) {
    return value.name().equals("list")
        && ShapeSyntax.items(value).stream()
            .allMatch(item ->
                item.name().equals(type)
                    || item.all("scalar").stream().anyMatch(scalar -> !scalar.all(type).isEmpty()));
  }

  private List<Ebnf.Symbol> scalars(Ebnf.Symbol list) {
    return ShapeSyntax.items(list).stream()
        .map(item -> (Ebnf.Symbol) item.first("scalar").children().getFirst())
        .toList();
  }

  private List<Entry> named(String type) {
    return entries.stream().filter(entry -> entry.type().equals(type)).toList();
  }

  // The keys of a record that a key's first value is, empty when there is no such record.
  private Optional<Set<String>> names(Entry kit, String key) {
    return values(kit.record(), key).stream()
        .limit(1)
        .filter(value -> value.name().equals("record"))
        .findFirst()
        .map(record -> Set.copyOf(ShapeSyntax.members(record).stream().map(this::name).toList()));
  }

  private List<Ebnf.Symbol> values(Ebnf.Symbol record, String key) {
    return ShapeSyntax.members(record).stream()
        .filter(member -> name(member).equals(key))
        .map(ShapeSyntax::value)
        .toList();
  }

  private String name(Ebnf.Symbol member) {
    return spelling(member.first("Name"));
  }

  private String spelling(Ebnf.Symbol symbol) {
    return Language.spelling(text, symbol);
  }

  private void fault(int at, String code, String cause, String name) {
    int[] place = Language.place(text, at);
    faults.add(new Fault(place[0], place[1], code, cause, name));
  }
}

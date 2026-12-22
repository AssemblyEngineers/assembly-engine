package org.assemblyengine.engine.kit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.KitPaint;
import org.junit.jupiter.api.Test;

/// Paints random kits of many layouts with random grids, and holds each painted text to read as the
/// painted kit and to differ from the given one only inside rows and by an insertion in the legend.
/// The seed is fixed, so every run tries the same kits.
class KitPaintRandomTest {
  private static final long SEED = 0x6b6974L;
  private static final int KITS = 4000;
  private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz";

  private final Random random = new Random(SEED);
  private final Map<String, Integer> seen = new TreeMap<>();

  /// A section to paint of a kit, by its name, with the grid asked for it.
  private record Asked(Map<String, List<List<KitPaint.Cell>>> grids) {
    List<KitPaint.Section> sections() {
      return grids.entrySet().stream()
          .map(entry -> new KitPaint.Section(entry.getKey(), entry.getValue()))
          .toList();
    }
  }

  @Test
  void aPaintedTextReadsAsThePaintedKit() {
    for (int round = 0; round < KITS; round++) {
      String text = kitText();
      Kit kit = read(text, round + ": " + text);
      check(text, kit, asked(kit), round + ": " + text);
    }

    // The run is only worth what it reaches.
    for (String reached :
        List.of(
            "empty legend",
            "one-line legend",
            "legend of lines",
            "new letters in an empty legend",
            "new letters on the closing line",
            "new letters on lines",
            "new lines with carriage returns",
            "no letter left",
            "no edit")) {
      assertTrue(seen.getOrDefault(reached, 0) > 20, reached + " " + seen);
    }
  }

  private void count(String reached) {
    seen.merge(reached, 1, Integer::sum);
  }

  private static Kit read(String text, String context) {
    var outcome = KitReader.read("kit.aekit", text.getBytes(StandardCharsets.UTF_8), null, null);
    if (outcome instanceof Outcome.Done<Kit> done) return done.value();
    throw new AssertionError(context + "\n" + outcome);
  }

  private void check(String text, Kit kit, Asked asked, String context) {
    var letters = new LinkedHashMap<String, String>();
    kit.legend().forEach(letter -> letters.put(letter.letter(), letter.paint()));
    Optional<String> unlettered = give(kit, asked, letters);

    KitPaint result = KitGrids.paint(text, asked.sections());
    if (unlettered.isPresent()) {
      count("no letter left");
      assertEquals(new KitPaint.NoLetterLeft(unlettered.orElseThrow()), result, context);
      return;
    }

    List<KitPaint.Edit> edits =
        assertInstanceOf(KitPaint.Edited.class, result, context + result).edits();
    String painted = apply(text, edits, context);
    assertEquals(expected(kit, asked, letters), read(painted, context + painted), context);
    assertConfined(text, kit, asked, edits, context);
    edits.stream()
        .filter(edit -> edit.start() < edit.end())
        .forEach(edit -> assertLetters(text, edit, letters, context));
  }

  /// A letter of a row changes only where the paint does, and to the first letter the paint has.
  private static void assertLetters(
      String text, KitPaint.Edit edit, Map<String, String> letters, String context) {
    int[] points = text.codePoints().toArray();
    for (int column = 0; column < edit.newText().length(); column++) {
      String old = Character.toString(points[edit.start() + column]);
      String next = edit.newText().substring(column, column + 1);
      if (old.equals(next)) continue;

      String paint = letters.get(next);
      assertTrue(!Objects.equals(letters.get(old), paint), "redrawn " + context);
      if (paint == null) continue;
      String first =
          letters.entrySet().stream()
              .filter(letter -> letter.getValue().equals(paint))
              .map(Map.Entry::getKey)
              .findFirst()
              .orElseThrow();
      assertEquals(first, next, context);
    }
  }

  /// Adds to the legend the letters the rules give, and gives the first paint that gets none.
  private static Optional<String> give(Kit kit, Asked asked, Map<String, String> letters) {
    for (Kit.Section section : kit.sections()) {
      List<List<KitPaint.Cell>> grid = asked.grids().get(section.name());
      if (grid == null) continue;
      for (int row = 0; row < section.height(); row++) {
        for (int column = 0; column < section.width(); column++) {
          Optional<String> paint = grid.get(row).get(column).paint();
          if (paint.equals(section.cells().get(row).get(column).paint())
              || paint.isEmpty()
              || letters.containsValue(paint.orElseThrow())) continue;
          Optional<String> letter =
              (paint.orElseThrow() + ALPHABET)
                  .chars()
                  .filter(c -> c >= 'a' && c <= 'z')
                  .mapToObj(Character::toString)
                  .filter(candidate -> !letters.containsKey(candidate))
                  .findFirst();
          if (letter.isEmpty()) return paint;
          letters.put(letter.orElseThrow(), paint.orElseThrow());
        }
      }
    }
    return Optional.empty();
  }

  /// The kit with the asked cells and the new letters at the end of its legend.
  private static Kit expected(Kit kit, Asked asked, Map<String, String> letters) {
    var legend = new ArrayList<Kit.Letter>();
    letters.forEach((letter, paint) -> legend.add(new Kit.Letter(letter, paint)));
    var sections =
        kit.sections().stream()
            .map(section -> {
              List<List<KitPaint.Cell>> grid = asked.grids().get(section.name());
              if (grid == null) return section;
              var cells =
                  grid.stream()
                      .map(row -> row.stream().map(cell -> new Kit.Square(cell.paint())).toList())
                      .toList();
              return new Kit.Section(
                  section.name(), section.bay(), section.column(), section.row(), cells);
            })
            .toList();
    return new Kit(kit.name(), kit.roles(), legend, kit.braces(), sections, kit.parts());
  }

  private static String apply(String text, List<KitPaint.Edit> edits, String context) {
    int[] points = text.codePoints().toArray();
    var painted = new StringBuilder();
    int from = 0;
    for (KitPaint.Edit edit : edits) {
      assertTrue(edit.start() >= from && edit.end() >= edit.start(), "ascending " + context);
      painted.append(new String(points, from, edit.start() - from)).append(edit.newText());
      from = edit.end();
    }
    return painted.append(new String(points, from, points.length - from)).toString();
  }

  /// Every edit is the inside of a row with a changed cell, keeping each unchanged letter, or the
  /// one insertion of new letters.
  private void assertConfined(
      String text, Kit kit, Asked asked, List<KitPaint.Edit> edits, String context) {
    long changedRows =
        kit.sections().stream()
            .filter(section -> asked.grids().containsKey(section.name()))
            .mapToLong(section -> changedRows(section, asked.grids().get(section.name())))
            .sum();
    int[] points = text.codePoints().toArray();
    long rows = 0;
    var insertions = new ArrayList<KitPaint.Edit>();
    for (KitPaint.Edit edit : edits) {
      if (edit.start() == edit.end()) {
        insertions.add(edit);
        continue;
      }
      rows++;
      String old = new String(points, edit.start(), edit.end() - edit.start());
      assertTrue(old.matches("[a-z.]+") && old.length() == edit.newText().length(), context);
      assertEquals('"', points[edit.start() - 1], context);
      assertEquals('"', points[edit.end()], context);
    }

    assertEquals(changedRows, rows, context);
    assertTrue(insertions.size() <= 1, context);
    if (edits.isEmpty()) count("no edit");
    insertions.forEach(insertion -> countInsertion(points, insertion));
  }

  private void countInsertion(int[] points, KitPaint.Edit insertion) {
    String written = insertion.newText();
    String before = new String(points, 0, insertion.start());
    String after = new String(points, insertion.start(), points.length - insertion.start());
    if (before.endsWith("{")) {
      count("new letters in an empty legend");
    } else if (written.startsWith(" ")) {
      count("new letters on the closing line");
      assertTrue(after.stripLeading().startsWith("}"), "before the closing brace " + before);
    } else {
      count("new letters on lines");
      // The lines start where one ends, and end as that one does.
      assertTrue(before.endsWith("\n"), "lines of their own " + before);
      assertEquals(before.endsWith("\r\n"), written.endsWith("\r\n"), before);
      if (written.endsWith("\r\n")) count("new lines with carriage returns");
    }
  }

  private static long changedRows(Kit.Section section, List<List<KitPaint.Cell>> grid) {
    long changed = 0;
    for (int row = 0; row < grid.size(); row++) {
      var old =
          section.cells().get(row).stream()
              .map(square -> new KitPaint.Cell(square.paint()))
              .toList();
      if (!old.equals(grid.get(row))) changed++;
    }
    return changed;
  }

  // Random paints --------------------------------------------------------------------------------

  private Asked asked(Kit kit) {
    var paints = new ArrayList<String>();
    kit.roles().forEach(role -> paints.add(role.name()));
    kit.braces().forEach(brace -> paints.add(brace.name()));

    var sections = new ArrayList<>(kit.sections());
    Collections.shuffle(sections, random);
    var grids = new LinkedHashMap<String, List<List<KitPaint.Cell>>>();
    double changes = one(3) ? 0.05 : 0.5;
    for (Kit.Section section : sections) {
      if (one(4)) continue;
      grids.put(
          section.name(),
          section.cells().stream()
              .map(row ->
                  row.stream()
                      .map(square ->
                          new KitPaint.Cell(
                              random.nextDouble() < changes ? paint(paints) : square.paint()))
                      .toList())
              .toList());
    }
    return new Asked(grids);
  }

  private Optional<String> paint(List<String> paints) {
    return one(5) ? Optional.empty() : Optional.of(pick(paints));
  }

  // Random kits ----------------------------------------------------------------------------------

  private String kitText() {
    var names = new LinkedHashSet<String>();
    int count = 1 + random.nextInt(6);
    while (names.size() < count) names.add(name());
    var paints = new ArrayList<>(names);
    int braces = random.nextInt(Math.min(3, paints.size()));

    var letters = new ArrayList<String>();
    ALPHABET.chars().forEach(c -> letters.add(Character.toString(c)));
    Collections.shuffle(letters, random);
    List<String> legend = letters.subList(0, legendSize());

    var entries = new ArrayList<String>();
    entries.add(kitEntry(paints.subList(braces, paints.size()), paints, legend));
    paints.subList(0, braces).forEach(brace -> entries.add(braceEntry(brace)));
    int sections = 1 + random.nextInt(3);
    for (int i = 0; i < sections; i++) entries.add(section("s" + i, legend));
    Collections.shuffle(entries, random);

    var text = new StringBuilder(one(3) ? comment() + newline() : "");
    entries.forEach(entry -> text.append(entry).append(newline()));
    return text.toString();
  }

  private int legendSize() {
    if (one(5)) return 0;
    return one(5) ? 23 + random.nextInt(4) : 1 + random.nextInt(4);
  }

  private String kitEntry(List<String> roles, List<String> paints, List<String> letters) {
    var written = new StringBuilder("{");
    roles.forEach(role -> written.append(gap()).append(role).append(" = \"minecraft:stone\""));
    written.append(gap()).append('}');
    return "kit k {"
        + gap()
        + "version = 1"
        + gap()
        + "roles = "
        + written
        + gap()
        + "legend = "
        + legend(letters, paints)
        + gap()
        + "}";
  }

  private String legend(List<String> letters, List<String> paints) {
    if (letters.isEmpty()) {
      count("empty legend");
      return pick(
          List.of(
              "{}",
              "{ }",
              "{\t}",
              "{" + newline() + "  }",
              "{" + comment() + newline() + "}",
              "{ " + comment() + newline() + "  }"));
    }

    // Only some paints get letters, so that others still need one.
    List<String> lettered = paints.subList(0, 1 + random.nextInt(paints.size()));
    var members = letters.stream().map(letter -> member(letter, pick(lettered))).toList();
    if (one(3)) {
      count("one-line legend");
      return "{" + space() + String.join(" ", members) + space() + "}";
    }

    count("legend of lines");
    var written = new StringBuilder("{");
    if (one(2)) written.append(newline()).append(indent());
    for (int i = 0; i < members.size(); i++) {
      written.append(i == 0 ? "" : gap()).append(members.get(i));
    }
    if (one(3)) return written.append(space()).append('}').toString();
    if (one(2)) written.append(space()).append(comment());
    return written.append(newline()).append(indent()).append('}').toString();
  }

  private String member(String letter, String paint) {
    String split = one(8) ? newline() + indent() : " ";
    return letter + space() + "=" + split + paint;
  }

  private String braceEntry(String name) {
    return "brace "
        + name
        + " { flat = \"minecraft:stone\""
        + gap()
        + "gentle = \"minecraft:stone\" diagonal = \"minecraft:stone\""
        + " steep = \"minecraft:stone\" }";
  }

  private String section(String name, List<String> letters) {
    int width = 1 + random.nextInt(5);
    int height = 1 + random.nextInt(4);
    var rows = new StringBuilder("[");
    for (int row = 0; row < height; row++) {
      var drawn = new StringBuilder();
      for (int column = 0; column < width; column++) {
        drawn.append(letters.isEmpty() || one(3) ? "." : pick(letters));
      }
      rows.append(row == 0 ? "" : ",").append(listGap()).append('"').append(drawn).append('"');
    }
    rows.append(listGap()).append(']');
    return "section "
        + name
        + " {"
        + gap()
        + "bay = 1"
        + gap()
        + "at = [0, 0]"
        + gap()
        + "rows = "
        + rows
        + gap()
        + "}";
  }

  private String name() {
    String following = ALPHABET + "01_";
    var name = new StringBuilder().append(ALPHABET.charAt(random.nextInt(8)));
    int length = random.nextInt(4);
    for (int i = 0; i < length; i++) {
      name.append(following.charAt(random.nextInt(following.length())));
    }
    return name.toString();
  }

  private String gap() {
    if (one(2)) return one(4) ? "\t" : " ";
    String comment = one(4) ? space() + comment() : "";
    return comment + newline() + indent();
  }

  private String listGap() {
    return one(2) ? "" : gap();
  }

  private String space() {
    return pick(List.of(" ", " ", "  ", "\t", " \t "));
  }

  private String indent() {
    return pick(List.of("", "  ", "    ", "\t", "\t\t", " \t"));
  }

  private String newline() {
    return one(3) ? "\r\n" : "\n";
  }

  private String comment() {
    return pick(List.of("#", "# a note", "# } = \"ab\" {", "# \uD83C\uDF3F", "#\tx = y"));
  }

  private boolean one(int in) {
    return random.nextInt(in) == 0;
  }

  private <T> T pick(List<T> from) {
    return from.get(random.nextInt(from.size()));
  }
}

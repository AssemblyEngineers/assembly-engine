package org.assemblyengine.engine.kit;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;

/// Reads a `section` entry, whose rows draw a cross-section one character to a cell.
final class SectionReader {
  private static final List<String> KEYS = List.of("bay", "at", "rows");
  private static final String EMPTY = ".";
  private static final int AT_AXES = 2;

  private final Judge judge;
  private final Declared declared;
  private final String name;
  // Each undeclared letter is raised once for the section, where it first stands.
  private final Set<String> undeclared = new LinkedHashSet<>();

  private SectionReader(Judge judge, Declared declared, String name) {
    this.judge = judge;
    this.declared = declared;
    this.name = name;
  }

  static Optional<Kit.Section> read(Judge judge, Block block, Declared declared) {
    return new SectionReader(judge, declared, block.name().text()).section(block);
  }

  /// Judges the keys, the bay, the rows and then the position against the first rows.
  private Optional<Kit.Section> section(Block block) {
    Judge.Keys keys = judge.keys(block.body(), KEYS, List.of(), block.type().offset());
    Optional<Long> bay = Judge.first(keys.of("bay"), this::bay);
    Optional<List<List<Glyph>>> rows = Judge.first(keys.of("rows"), this::rows);
    // With no grid to hold it to, a position is judged for its type alone.
    List<List<Glyph>> grid = rows.filter(SectionReader::drawn).orElse(List.of());
    Optional<List<Long>> at = Judge.first(keys.of("at"), member -> at(member, grid));

    return bay.flatMap(blocks ->
        at.flatMap(place ->
            rows.filter(SectionReader::drawn)
                .map(drawn ->
                    new Kit.Section(
                        name, blocks, place.getFirst(), place.getLast(), cells(drawn)))));
  }

  /// How many blocks the section is repeated over, which is at least one.
  private Optional<Long> bay(Member member) {
    Optional<Long> bay = judge.integer(member);
    bay.filter(blocks -> blocks < 1)
        .ifPresent(
            _ -> judge.fault(member.value().offset(), Code.KIT_SECTION, Cause.INVALID_BAY, name));
    return bay;
  }

  /// The characters of each row of a `rows` list, which is judged here as a whole and row by row.
  private Optional<List<List<Glyph>>> rows(Member member) {
    Optional<List<StringValue>> strings = strings(member);
    if (strings.isEmpty()) return Optional.empty();

    List<List<Glyph>> rows = strings.orElseThrow().stream().map(SectionReader::glyphs).toList();
    if (!drawn(rows)) {
      judge.fault(member.value().offset(), Code.KIT_SECTION, Cause.EMPTY_GRID, name);
      return Optional.of(rows);
    }
    for (int i = 0; i < rows.size(); i++) {
      if (rows.get(i).size() != rows.getFirst().size()) {
        int quote = strings.orElseThrow().get(i).offset();
        judge.fault(quote, Code.KIT_SECTION, Cause.ROW_LENGTH, name);
      }
      rows.get(i).forEach(this::letter);
    }

    return Optional.of(rows);
  }

  /// A list of strings. A list that also holds words is refused at each word, as a list of strings
  /// in a design file is, so that an editor can offer to quote them.
  private Optional<List<StringValue>> strings(Member member) {
    if (member.value() instanceof ListValue list) {
      List<Value> items = list.items();
      if (items.stream().allMatch(StringValue.class::isInstance)) {
        return Optional.of(items.stream().map(StringValue.class::cast).toList());
      }
      if (items.stream().allMatch(v -> v instanceof StringValue || v instanceof WordValue)) {
        items.stream().filter(WordValue.class::isInstance).forEach(word -> wrongType(word, member));
        return Optional.empty();
      }
    }

    wrongType(member.value(), member);
    return Optional.empty();
  }

  private void wrongType(Value value, Member member) {
    judge.fault(value.offset(), Code.VALUE, Cause.WRONG_TYPE, member.name().text());
  }

  /// Whether the rows hold a grid: a first row, which sets the width, with a character in it.
  private static boolean drawn(List<List<Glyph>> rows) {
    return !rows.isEmpty() && !rows.getFirst().isEmpty();
  }

  /// A character of a row that is neither a dot nor a letter of the legend.
  private void letter(Glyph glyph) {
    String character = glyph.character();
    boolean missing = declared.letters().map(letters -> !letters.contains(character)).orElse(false);
    if (!character.equals(EMPTY) && missing && undeclared.add(character)) {
      judge.fault(glyph.offset(), Code.KIT_NAME, Cause.UNDECLARED_LETTER, character);
    }
  }

  /// The position on the path, which must be a cell of the grid when there is one.
  private Optional<List<Long>> at(Member member, List<List<Glyph>> grid) {
    Optional<List<Long>> at = judge.integers(member, AT_AXES);
    if (at.isEmpty() || grid.isEmpty()) return at;

    long column = at.orElseThrow().getFirst();
    long row = at.orElseThrow().getLast();
    if (column < 0 || column >= grid.getFirst().size() || row < 0 || row >= grid.size()) {
      judge.fault(member.value().offset(), Code.KIT_SECTION, Cause.OUTSIDE_GRID, name);
    }

    return at;
  }

  /// The role or brace of each cell, nothing for a dot.
  private List<List<Kit.Square>> cells(List<List<Glyph>> rows) {
    return rows.stream()
        .map(row ->
            row.stream()
                .map(glyph ->
                    new Kit.Square(Optional.ofNullable(declared.paints().get(glyph.character()))))
                .toList())
        .toList();
  }

  /// The characters a row holds, each with the offset it is written at, an escape at its backslash.
  private static List<Glyph> glyphs(StringValue row) {
    int[] written = row.inner().codePoints().toArray();
    var glyphs = new ArrayList<Glyph>();
    int i = 0;
    while (i < written.length) {
      // The first character of the row is one past the opening quote.
      int offset = row.offset() + 1 + i;
      if (written[i] == '\\') i++;
      glyphs.add(new Glyph(offset, Character.toString(written[i])));
      i++;
    }

    return glyphs;
  }

  /// A character of a row and the offset it is written at.
  private record Glyph(int offset, String character) {}
}

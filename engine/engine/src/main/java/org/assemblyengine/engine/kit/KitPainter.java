package org.assemblyengine.engine.kit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.editor.KitPaint;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;

/// Works out the edits that paint sections of a kit with no finding, which change its rows and add
/// to its legend and leave every other byte of its text.
///
/// A kit with no finding has one `kit` entry, each key once, sections of distinct names and rows of
/// dots and legend letters, so a cell of a grid is one character of a row.
final class KitPainter {
  private KitPainter() {}

  /// Gives the edits, or the first refusal that applies.
  ///
  /// @param parsed the tree of the kit's text
  /// @param text the code points of that text
  /// @param kit what the tree reads as
  /// @param painted the sections to paint, no two of one name
  static KitPaint paint(Parsed parsed, int[] text, Kit kit, List<KitPaint.Section> painted) {
    var sections = new LinkedHashMap<String, Kit.Section>();
    kit.sections().forEach(section -> sections.put(section.name(), section));
    Optional<KitPaint> refusal = refusal(kit, sections, painted);
    if (refusal.isPresent()) return refusal.orElseThrow();

    List<Repaint> repaints = repaints(parsed, sections, painted);
    return switch (LetterChoice.of(kit.legend(), needed(repaints))) {
      case LetterChoice.Exhausted exhausted -> new KitPaint.NoLetterLeft(exhausted.paint());
      case LetterChoice.Chosen chosen -> edits(parsed, text, repaints, chosen);
    };
  }

  /// Judges the request against the kit. Each kind of refusal is looked for over every section of
  /// the request before the next kind is.
  private static Optional<KitPaint> refusal(
      Kit kit, Map<String, Kit.Section> sections, List<KitPaint.Section> painted) {
    for (KitPaint.Section section : painted) {
      if (!sections.containsKey(section.name())) {
        return Optional.of(new KitPaint.UnknownSection(section.name()));
      }
    }
    for (KitPaint.Section section : painted) {
      if (!fits(Objects.requireNonNull(sections.get(section.name())), section)) {
        return Optional.of(new KitPaint.InvalidGrid(section.name()));
      }
    }

    return unknownPaint(kit, painted);
  }

  private static boolean fits(Kit.Section section, KitPaint.Section painted) {
    return painted.cells().size() == section.height()
        && painted.cells().stream().allMatch(row -> row.size() == section.width());
  }

  /// The first cell of the request that names neither a role nor a brace.
  private static Optional<KitPaint> unknownPaint(Kit kit, List<KitPaint.Section> painted) {
    Set<String> paints = new LinkedHashSet<>();
    kit.roles().forEach(role -> paints.add(role.name()));
    kit.braces().forEach(brace -> paints.add(brace.name()));

    for (KitPaint.Section section : painted) {
      for (List<KitPaint.Cell> row : section.cells()) {
        for (KitPaint.Cell cell : row) {
          String paint = cell.paint().orElse(null);
          if (paint != null && !paints.contains(paint)) {
            return Optional.of(new KitPaint.UnknownPaint(section.name(), paint));
          }
        }
      }
    }

    return Optional.empty();
  }

  /// The requested sections in the order of the file, each with its rows as they are written.
  private static List<Repaint> repaints(
      Parsed parsed, Map<String, Kit.Section> sections, List<KitPaint.Section> painted) {
    var requested = new LinkedHashMap<String, KitPaint.Section>();
    painted.forEach(section -> requested.put(section.name(), section));

    var repaints = new ArrayList<Repaint>();
    for (Block block : parsed.blocks()) {
      String name = block.name().text();
      KitPaint.Section section = requested.get(name);
      if (!block.type().text().equals("section") || section == null) continue;
      repaints.add(
          new Repaint(
              rows(block), current(Objects.requireNonNull(sections.get(name))), section.cells()));
    }

    return repaints;
  }

  private static List<StringValue> rows(Block section) {
    ListValue rows = (ListValue) value(section, "rows");
    return rows.items().stream().map(StringValue.class::cast).toList();
  }

  private static List<List<KitPaint.Cell>> current(Kit.Section section) {
    return section.cells().stream()
        .map(row -> row.stream().map(square -> new KitPaint.Cell(square.paint())).toList())
        .toList();
  }

  /// The paints of the cells that change, in the order in which their cells are met.
  private static Set<String> needed(List<Repaint> repaints) {
    var needed = new LinkedHashSet<String>();
    for (Repaint repaint : repaints) {
      for (int row = 0; row < repaint.rows().size(); row++) {
        List<KitPaint.Cell> old = repaint.old().get(row);
        List<KitPaint.Cell> next = repaint.next().get(row);
        for (int column = 0; column < next.size(); column++) {
          if (!next.get(column).equals(old.get(column))) {
            next.get(column).paint().ifPresent(needed::add);
          }
        }
      }
    }

    return needed;
  }

  /// The edits of the rows and of the legend, which can stand on either side of the sections.
  private static KitPaint edits(
      Parsed parsed, int[] text, List<Repaint> repaints, LetterChoice.Chosen chosen) {
    var edits = new ArrayList<KitPaint.Edit>();
    repaints.forEach(repaint -> edits.addAll(RowEdits.of(repaint, chosen.letters())));
    if (!chosen.added().isEmpty()) {
      edits.add(LegendInsertion.of(text, legend(parsed), chosen.added()));
    }
    edits.sort(Comparator.comparingInt(KitPaint.Edit::start));

    return new KitPaint.Edited(edits);
  }

  /// The record of the one `kit` entry that gives the letters.
  private static RecordValue legend(Parsed parsed) {
    Block kit =
        parsed.blocks().stream()
            .filter(block -> block.type().text().equals("kit"))
            .findFirst()
            .orElseThrow();
    return (RecordValue) value(kit, "legend");
  }

  /// The value of a member that a kit with no finding has in the entry.
  private static Value value(Block entry, String key) {
    return Judge.written(entry.body()).stream()
        .filter(member -> member.name().text().equals(key))
        .map(Member::value)
        .findFirst()
        .orElseThrow();
  }

  /// A section to paint.
  ///
  /// @param rows its row strings, from the top down
  /// @param old each cell as the rows draw it
  /// @param next each cell as asked for, in a grid of the same size
  record Repaint(
      List<StringValue> rows, List<List<KitPaint.Cell>> old, List<List<KitPaint.Cell>> next) {
    /// Copies the lists.
    Repaint {
      rows = List.copyOf(rows);
      old = List.copyOf(old);
      next = List.copyOf(next);
    }
  }
}

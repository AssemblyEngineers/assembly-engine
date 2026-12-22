package org.assemblyengine.engine.kit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.engine.editor.KitPaint;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;

/// Redraws the rows of a painted section.
final class RowEdits {
  private static final char EMPTY = '.';

  private RowEdits() {}

  /// One edit for each row with a changed cell, which replaces what stands between its quotes. A
  /// cell whose paint stays keeps its letter, also when the paint has an earlier one.
  ///
  /// @param letters the letter a changed cell of each paint is drawn with
  static List<KitPaint.Edit> of(KitPainter.Repaint section, Map<String, String> letters) {
    var edits = new ArrayList<KitPaint.Edit>();
    for (int row = 0; row < section.rows().size(); row++) {
      List<KitPaint.Cell> old = section.old().get(row);
      List<KitPaint.Cell> next = section.next().get(row);
      if (next.equals(old)) continue;

      StringValue string = section.rows().get(row);
      // A row of a kit with no finding holds dots and letters alone, so it has no escape.
      char[] drawn = string.inner().toCharArray();
      for (int column = 0; column < drawn.length; column++) {
        if (next.get(column).equals(old.get(column))) continue;
        drawn[column] =
            next.get(column)
                .paint()
                .map(paint -> Objects.requireNonNull(letters.get(paint)).charAt(0))
                .orElse(EMPTY);
      }

      int start = string.offset() + 1;
      edits.add(new KitPaint.Edit(start, start + drawn.length, new String(drawn)));
    }

    return edits;
  }
}

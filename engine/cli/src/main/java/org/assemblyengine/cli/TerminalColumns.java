package org.assemblyengine.cli;

/// Fixed display widths for the plain terminal renderer. The same table governs clipping and
/// alignment, independent of terminal settings and locale. Ambiguous widths count as one.
final class TerminalColumns {
  private static final int LIMIT = 120;
  private static final String ELLIPSIS = "...";
  private static final int[][] ZERO = {
    {0x0300, 0x036f}, {0x0483, 0x0489}, {0x0591, 0x05bd}, {0x05bf, 0x05bf},
    {0x05c1, 0x05c2}, {0x05c4, 0x05c5}, {0x0610, 0x061a}, {0x064b, 0x065f},
    {0x0670, 0x0670}, {0x06d6, 0x06dc}, {0x06df, 0x06e4}, {0x06e7, 0x06e8},
    {0x06ea, 0x06ed}, {0x0900, 0x0902}, {0x093a, 0x093a}, {0x093c, 0x093c},
    {0x0941, 0x0948}, {0x094d, 0x094d}, {0x1ab0, 0x1aff}, {0x1dc0, 0x1dff},
    {0x200b, 0x200d}, {0x20d0, 0x20ff}, {0xfe00, 0xfe0f}, {0xfe20, 0xfe2f},
    {0x1f3fb, 0x1f3ff}, {0xe0100, 0xe01ef}
  };
  private static final int[][] WIDE = {
    {0x1100, 0x115f}, {0x2329, 0x232a}, {0x2e80, 0x303e}, {0x3040, 0xa4cf},
    {0xac00, 0xd7a3}, {0xf900, 0xfaff}, {0xfe10, 0xfe19}, {0xfe30, 0xfe6f},
    {0xff01, 0xff60}, {0xffe0, 0xffe6}, {0x1b000, 0x1b2ff}, {0x1f200, 0x1f251},
    {0x1f300, 0x1f64f}, {0x1f680, 0x1f6ff}, {0x1f900, 0x1faff}, {0x20000, 0x3fffd}
  };

  private TerminalColumns() {}

  /// Each interval is inclusive and the table is sorted by its first code point.
  private static boolean contains(int[][] table, int point) {
    for (var range : table) {
      if (point < range[0]) return false;
      if (point <= range[1]) return true;
    }
    return false;
  }

  private static int width(int point) {
    if (point < 0x0300) return 1;
    if (contains(ZERO, point)) return 0;
    return contains(WIDE, point) ? 2 : 1;
  }

  /// The text with its controls escaped and with what lies past the given columns written as an
  /// ellipsis, for untrusted text inside a sentence.
  static String cut(String text, int columns) {
    var shown = new StringBuilder();
    int used = 0;
    for (int point : text.codePoints().toArray()) {
      String written = Lines.printable(Character.toString(point));
      used += Lines.escaped(point) ? written.length() : width(point);
      if (used > columns) return shown.append(ELLIPSIS).toString();
      shown.append(written);
    }
    return shown.toString();
  }

  /// The displayed source and the offset and width of its mark in display columns.
  record Window(String text, int offset, int width) {}

  /// Keep the mark visible without splitting an escape sequence or a supplementary character.
  static Window show(String line, int column, int endColumn) {
    int[] points = line.codePoints().toArray();
    int mark = Math.clamp(column - 1, 0, points.length);
    int end = Math.clamp(endColumn - 1, mark, points.length);
    int[] widths = new int[points.length + 1];
    for (int i = 0; i < points.length; i++) {
      int point = points[i];
      int size =
          Lines.escaped(point) ? Lines.printable(Character.toString(point)).length() : width(point);
      widths[i + 1] = widths[i] + size;
    }
    int total = widths[points.length];
    int start = 0;
    int stop = points.length;
    if (total > LIMIT) {
      int margin = ELLIPSIS.length();
      int left = Math.clamp(widths[mark] - LIMIT / 2, 0, total - LIMIT);
      int right = left + LIMIT;
      if (left > 0) left += margin;
      if (right < total) right -= margin;
      while (widths[start] < left) start++;
      while (widths[stop] > right) stop--;
    }
    String prefix = start == 0 ? "" : ELLIPSIS;
    String suffix = stop == points.length ? "" : ELLIPSIS;
    String shown = Lines.printable(new String(points, start, stop - start));
    int offset = prefix.length() + widths[mark] - widths[start];
    int span = Math.max(1, widths[Math.min(end, stop)] - widths[mark]);
    return new Window(prefix + shown + suffix, offset, span);
  }
}

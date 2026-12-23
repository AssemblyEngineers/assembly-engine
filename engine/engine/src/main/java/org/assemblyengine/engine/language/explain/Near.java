package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;

/// Finds names close to one a design misspelled, among names the engine knows exist. A suggestion
/// is only ever one of the given names, so it is checked by construction; it is offered as the fix
/// only when it is the single closest one.
final class Near {
  private Near() {}

  /// The known names within a small edit distance of the written one, closest first, then in code
  /// point order.
  static List<String> to(String written, Collection<String> known) {
    int limit = limit(written);
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    names.addAll(known);
    var scored = new ArrayList<Scored>();
    for (String name : names) {
      int distance = distance(written, name, limit);
      if (!name.equals(written) && distance <= limit) {
        scored.add(new Scored(name, distance));
      }
    }
    scored.sort((a, b) ->
        a.distance() != b.distance()
            ? Integer.compare(a.distance(), b.distance())
            : CodePointOrder.INSTANCE.compare(a.name(), b.name()));
    return scored.stream().map(Scored::name).toList();
  }

  /// The one closest known name, when no other is as close.
  static Optional<String> single(String written, Collection<String> known) {
    List<String> near = to(written, known);
    if (near.isEmpty()) return Optional.empty();
    int limit = limit(written);
    if (near.size() > 1
        && distance(written, near.get(1), limit) == distance(written, near.getFirst(), limit)) {
      return Optional.empty();
    }
    return Optional.of(near.getFirst());
  }

  /// The largest distance from a written name at which a known name is close to it.
  private static int limit(String written) {
    return Math.max(1, Math.min(3, written.codePointCount(0, written.length()) / 3));
  }

  /// A name and its distance from the written one.
  private record Scored(String name, int distance) {}

  /// The optimal string alignment distance between two strings, counting code points, or one more
  /// than the limit when it is greater than the limit.
  ///
  /// A cell of the distance table whose two indices differ by more than the limit holds more than
  /// the limit, so only the band along the diagonal is filled, in three rows that take turns. The
  /// whole table of two long names does not fit in memory.
  static int distance(String a, String b, int limit) {
    int[] x = a.codePoints().toArray();
    int[] y = b.codePoints().toArray();
    int over = limit + 1;
    if (Math.abs(x.length - y.length) > limit) return over;

    int[][] rows = new int[3][y.length + 1];
    for (int[] row : rows) Arrays.fill(row, over);
    for (int j = 0; j <= Math.min(limit, y.length); j++) rows[0][j] = j;

    for (int i = 1; i <= x.length; i++) {
      int[] row = rows[i % 3];
      int[] above = rows[(i + 2) % 3];
      int[] twoAbove = rows[(i + 1) % 3];
      int first = Math.max(0, i - limit);
      // The cell before the band still holds what an earlier row left there.
      if (first == 0) row[0] = i;
      else row[first - 1] = over;

      for (int j = Math.max(1, first); j <= Math.min(y.length, i + limit); j++) {
        int cost = x[i - 1] == y[j - 1] ? 0 : 1;
        int best = Math.min(Math.min(above[j] + 1, row[j - 1] + 1), above[j - 1] + cost);
        if (i > 1 && j > 1 && x[i - 1] == y[j - 2] && x[i - 2] == y[j - 1]) {
          best = Math.min(best, twoAbove[j - 2] + 1);
        }
        row[j] = Math.min(best, over);
      }
    }
    return rows[x.length % 3][y.length];
  }
}

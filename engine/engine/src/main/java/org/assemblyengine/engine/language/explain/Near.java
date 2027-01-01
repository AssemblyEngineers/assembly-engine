package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;

/// Finds names close to one a design misspelled, among names the engine knows exist. A suggestion
/// is only ever one of the given names, so it is checked by construction; it is offered as the fix
/// only when it is the single closest one.
public final class Near {
  private Near() {}

  /// The known names within a small edit distance of the written one, closest first, then in code
  /// point order.
  static List<String> to(String written, Collection<String> known) {
    return new Names(known).closest(written, Set.of(), Integer.MAX_VALUE);
  }

  /// The one closest known name, when no other is as close.
  public static Optional<String> single(String written, Collection<String> known) {
    return new Names(known).single(written);
  }

  /// The largest distance from a written name at which a known name is close to it.
  private static int limit(int[] written) {
    return Math.max(1, Math.min(3, written.length / 3));
  }

  /// A name and its distance from the written one.
  private record Scored(String name, int distance) {}

  /// Which code points a name has, a bit for each modulo 64. Code points that share a bit only make
  /// two names look more alike than they are.
  private static long letters(int[] name) {
    long found = 0;
    for (int point : name) found |= 1L << (point % Long.SIZE);
    return found;
  }

  /// The known names of one kind of thing, prepared once for all the written names that are
  /// compared with them.
  static final class Names {
    // How many of the closest names are kept for a written name, so that asking for it again costs
    // nothing unless too many of those are left out.
    private static final int KEPT = 32;

    // In code point order, each once, with its code points and letters at the same index.
    private final String[] names;
    private final String prefix;
    private final int[][] points;
    private final long[] letters;
    private final Map<String, List<Scored>> asked = new LinkedHashMap<>();

    /// The known names, in any order and as often as they come.
    Names(Collection<String> known) {
      this(known, "");
    }

    /// Keep identities for results and exclusions, but score only the spelling within the scope.
    Names(Collection<String> known, String prefix) {
      this.prefix = prefix;
      var sorted = new TreeSet<String>(CodePointOrder.INSTANCE);
      for (String name : known) {
        if (name.startsWith(prefix)) sorted.add(name);
      }
      names = sorted.toArray(String[]::new);
      points = new int[names.length][];
      letters = new long[names.length];
      for (int i = 0; i < names.length; i++) {
        points[i] = names[i].substring(prefix.length()).codePoints().toArray();
        letters[i] = Near.letters(points[i]);
      }
    }

    boolean contains(String name) {
      return Arrays.binarySearch(names, name, CodePointOrder.INSTANCE) >= 0;
    }

    boolean isEmpty() {
      return names.length == 0;
    }

    /// The one closest known name to the written one, when no other is as close.
    Optional<String> single(String written) {
      return single(written, Set.of());
    }

    /// The one closest to the written name of the known names that are not left out.
    Optional<String> single(String written, Set<String> without) {
      List<Scored> open = open(written, without, 2);
      if (open.isEmpty() || (open.size() > 1 && open.get(0).distance() == open.get(1).distance())) {
        return Optional.empty();
      }
      return Optional.of(open.getFirst().name());
    }

    /// The first `count` names close to the written one that are not left out, closest first and
    /// then in code point order.
    List<String> closest(String written, Set<String> without, int count) {
      return open(written, without, count).stream().map(Scored::name).toList();
    }

    /// The same names with their distances, from those kept for the written name when they suffice.
    private List<Scored> open(String written, Set<String> without, int count) {
      List<Scored> kept = asked.computeIfAbsent(written, name -> compared(name, Set.of(), KEPT));
      List<Scored> open =
          kept.stream().filter(near -> !without.contains(near.name())).limit(count).toList();
      // There may be more close names than were kept, and too many of those are left out to say.
      return open.size() < count && kept.size() == KEPT ? compared(written, without, count) : open;
    }

    /// The first `count` names within the limit of the written one, other than it and those left
    /// out, closest first and then in code point order. Once that many are held only a closer name
    /// can join them, so the limit narrows and more names are passed over.
    private List<Scored> compared(String written, Set<String> without, int count) {
      if (!written.startsWith(prefix)) return List.of();
      int[] x = written.substring(prefix.length()).codePoints().toArray();
      long has = Near.letters(x);
      int within = limit(x);
      var found = new ArrayList<Scored>();
      // Only the written name itself is at no distance from it.
      for (int i = 0; i < names.length && within > 0; i++) {
        // An edit adds at most one letter and takes away at most one, so a name with too many
        // others is passed over without its table.
        if (Long.bitCount(has & ~letters[i]) > within
            || Long.bitCount(letters[i] & ~has) > within
            || names[i].equals(written)
            || without.contains(names[i])) {
          continue;
        }
        int distance = distance(x, points[i], within);
        if (distance > within) continue;
        int at = found.size();
        while (at > 0 && found.get(at - 1).distance() > distance) at--;
        found.add(at, new Scored(names[i], distance));
        if (found.size() > count) found.removeLast();
        if (found.size() == count) within = found.getLast().distance() - 1;
      }
      return found;
    }
  }

  /// The optimal string alignment distance between two strings, counting code points, or one more
  /// than the limit when it is greater than the limit.
  ///
  /// A cell of the distance table whose two indices differ by more than the limit holds more than
  /// the limit, so only the band along the diagonal is filled, in three rows that take turns. The
  /// whole table of two long names does not fit in memory.
  static int distance(String a, String b, int limit) {
    return distance(a.codePoints().toArray(), b.codePoints().toArray(), limit);
  }

  /// The distance between two names given as their code points.
  private static int distance(int[] x, int[] y, int limit) {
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

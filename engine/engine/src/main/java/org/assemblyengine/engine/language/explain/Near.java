package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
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
    int limit = Math.max(1, Math.min(3, written.codePointCount(0, written.length()) / 3));
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    names.addAll(known);
    var scored = new ArrayList<Scored>();
    for (String name : names) {
      int distance = distance(written, name);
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
    if (near.size() > 1 && distance(written, near.get(1)) == distance(written, near.getFirst())) {
      return Optional.empty();
    }
    return Optional.of(near.getFirst());
  }

  /// A name and its distance from the written one.
  private record Scored(String name, int distance) {}

  /// The optimal string alignment distance between two strings, counting code points.
  static int distance(String a, String b) {
    int[] x = a.codePoints().toArray();
    int[] y = b.codePoints().toArray();
    int[][] d = new int[x.length + 1][y.length + 1];
    for (int i = 0; i <= x.length; i++) d[i][0] = i;
    for (int j = 0; j <= y.length; j++) d[0][j] = j;

    for (int i = 1; i <= x.length; i++) {
      for (int j = 1; j <= y.length; j++) {
        int cost = x[i - 1] == y[j - 1] ? 0 : 1;
        d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
        if (i > 1 && j > 1 && x[i - 1] == y[j - 2] && x[i - 2] == y[j - 1]) {
          d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
        }
      }
    }
    return d[x.length][y.length];
  }
}

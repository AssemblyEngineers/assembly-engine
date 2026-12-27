package org.assemblyengine.engine.solve;

import static org.assemblyengine.engine.plan.SolverInputSites.array;
import static org.assemblyengine.engine.solve.PeerPlaceSites.COMPONENT;
import static org.assemblyengine.engine.solve.PeerPlaceSites.binding;
import static org.assemblyengine.engine.solve.PeerPlaceSites.element;
import static org.assemblyengine.engine.solve.PeerPlaceSites.kind;
import static org.assemblyengine.engine.solve.PeerPlaceSites.number;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Compares every ordered pair with an independent interval calculation on the original paths.
class PeerPlaceNetworkConformanceTest {
  /// The fixture's deterministic sequence of draws.
  private static final class Draws {
    private long state;

    Draws(long seed) {
      state = seed;
    }

    long next(long limit) {
      state = state * 48271 % 2147483647;
      return state % limit;
    }
  }

  /// A bound input, before choosing any boxes or computing a place.
  private record Trace(List<Position> path, long width) {
    int segments() {
      return Math.max(1, path.size() - 1);
    }

    Position end(int segment) {
      return path.get(Math.min(segment + 1, path.size() - 1));
    }

    Map<String, JsonValue> members() {
      var points =
          path.stream()
              .<JsonValue>map(p ->
                  new JsonArray(
                      List.of(
                          new JsonInteger(p.x()), new JsonInteger(p.y()), new JsonInteger(p.z()))))
              .toList();
      return Map.of("path", new JsonArray(points), "span", new JsonInteger(width));
    }
  }

  /// Contacts of one pass, recorded as subject and peer indices in that order.
  private record Contact(int subject, int peer) implements Comparable<Contact> {
    @Override
    public int compareTo(Contact other) {
      int order = Integer.compare(subject, other.subject);
      return order == 0 ? Integer.compare(peer, other.peer) : order;
    }
  }

  /// The network's directed contacts and the number of ordered comparisons.
  private record Result(Set<Contact> contacts, int comparisons) {}

  @TestFactory
  List<DynamicTest> everyNetwork() throws IOException {
    return PeerPlaceSites.cases("networks.jsonl", PeerPlaceNetworkConformanceTest::run);
  }

  /// Each edit replaces one width, leaving the paths and every other width unchanged.
  private static void run(Map<String, JsonValue> row) {
    var traces = generate(row);
    var before = search(row, traces);
    int index = Math.toIntExact(number(row.get("change")));
    traces.set(index, new Trace(traces.get(index).path(), number(row.get("newWidth"))));
    var after = search(row, traces);
    assertEquals(number(row.get("comparisons")), before.comparisons());
    assertEquals(number(row.get("comparisons")), after.comparisons());
    assertEquals(number(row.get("before")), before.contacts().size());
    assertEquals(number(row.get("after")), after.contacts().size());
    assertEquals(0, number(row.get("misses")));
    var changed = new TreeSet<>(before.contacts());
    changed.removeAll(after.contacts());
    var added = new TreeSet<>(after.contacts());
    added.removeAll(before.contacts());
    changed.addAll(added);
    assertEquals(number(row.get("changed")), changed.size());
    assertEquals(number(row.get("stale")), stale(before, after, index).size());
  }

  /// A changed digest reaches the edited trace and every observer that saw it in either pass.
  private static Set<Integer> stale(Result before, Result after, int changed) {
    var observers = new TreeSet<Integer>();
    observers.add(changed);
    for (var result : List.of(before, after)) {
      for (var contact : result.contacts()) {
        if (contact.peer() == changed) observers.add(contact.subject());
      }
    }
    return observers;
  }

  /// Draws a width for every trace, even when the fixture replaces it with a wider one.
  private static List<Trace> generate(Map<String, JsonValue> row) {
    var draw = new Draws(number(row.get("seed")));
    long span = number(row.get("span"));
    long step = number(row.get("step"));
    var traces = new ArrayList<Trace>();
    for (int index = 0; index < number(row.get("count")); index++) {
      long x = draw.next(span);
      long z = draw.next(span);
      long y = draw.next(number(row.get("levels")));
      long endX = x + draw.next(2 * step + 1) - step;
      long endZ = z + draw.next(2 * step + 1) - step;
      long width = draw.next(number(row.get("small"))) + 1;
      if (index % number(row.get("every")) == 0) width = number(row.get("wide"));
      traces.add(
          new Trace(
              List.of(new Position(x, y, z), new Position(endX, y, z), new Position(endX, y, endZ)),
              width));
    }
    return traces;
  }

  /// Each subject asks with its own raw boxes. Count once per candidate, even for two segments.
  private static Result search(Map<String, JsonValue> row, List<Trace> traces) {
    var input = new LinkedHashMap<>(row);
    input.put("distances", new JsonArray(List.of(new JsonString("span"))));
    var kind = kind(input, "trace");
    var elements = new ArrayList<EditorResult.Element>();
    for (int index = 0; index < traces.size(); index++) {
      elements.add(element(kind, "p" + index, traces.get(index).members()));
    }
    var site = binding(input, List.of(kind), elements);
    var places = elements.stream().map(value -> PeerPlaces.place(site, kind, value)).toList();
    var reach = array(row.get("reach"));
    long vertical = number(reach.get(1)) + number(reach.get(2));
    assertEquals(0, number(reach.getFirst()));
    var actual = new TreeSet<Contact>();
    int comparisons = 0;
    for (int subject = 0; subject < traces.size(); subject++) {
      var place = places.get(subject);
      var query = place.query(place.raw().orElseThrow());
      for (int peer = 0; peer < traces.size(); peer++) {
        if (peer == subject) continue;
        comparisons++;
        boolean expected = contact(traces.get(subject), traces.get(peer), vertical);
        boolean found = query.meets(places.get(peer));
        assertEquals(expected, found, "contact differs between " + subject + " and " + peer);
        if (found) actual.add(new Contact(subject, peer));
      }
    }
    return new Result(actual, comparisons);
  }

  /// The reference compares gaps between original segments and never constructs expanded boxes.
  private static boolean contact(Trace a, Trace b, long vertical) {
    if (Math.abs(a.path().getFirst().y() - b.path().getFirst().y()) > vertical) return false;
    long width = a.width() + b.width();
    for (int i = 0; i < a.segments(); i++) {
      var first = a.path().get(i);
      var last = a.end(i);
      for (int j = 0; j < b.segments(); j++) {
        var start = b.path().get(j);
        var end = b.end(j);
        if (gap(first.x(), last.x(), start.x(), end.x()) <= width
            && gap(first.z(), last.z(), start.z(), end.z()) <= width) return true;
      }
    }
    return false;
  }

  /// Boundaries belong to both intervals. The generated coordinates are far from overflow.
  private static long gap(long a, long b, long c, long d) {
    long left = Math.max(Math.min(a, b), Math.min(c, d));
    long right = Math.min(Math.max(a, b), Math.max(c, d));
    return Math.max(0, left - right);
  }

  @Test
  void onlyTheSevenObserversOfTheWidenedTraceChange() {
    var row =
        Map.<String, JsonValue>of(
            "reach",
            new JsonArray(List.of(new JsonInteger(0), new JsonInteger(0), new JsonInteger(0))));
    var traces = new ArrayList<Trace>();
    for (int i = 0; i < 200; i++) traces.add(new Trace(List.of(new Position(4L * i, 0, 0)), 2));
    var before = search(row, traces);
    assertEquals(398, before.contacts().size());
    assertEquals(39800, before.comparisons());
    assertEquals(Set.of(99, 100, 101), stale(before, before, 100));
    traces.set(100, new Trace(traces.get(100).path(), 10));
    var after = search(row, traces);
    assertEquals(39800, after.comparisons());
    assertEquals(Set.of(97, 98, 99, 100, 101, 102, 103), stale(before, after, 100));
  }

  /// Count at the query and saved observation boundaries, rather than inferring the number of
  /// candidates from the size of the answers or from the number of segment pairs.
  @Test
  void everyRecordedQuestionCountsEveryOtherTraceOnBothPasses() {
    var original = row(2);
    var changed = row(10);
    long capture = 0;
    long replay = 0;
    long replayEdited = 0;
    var stale = new TreeSet<Integer>();
    for (int i = 0; i < 200; i++) {
      String target = "p" + i;
      var queries = new PeerQueries(original, COMPONENT, target);
      var point = new EditorResult.Box(4L * i, 0, 0, 4L * i, 0, 0);
      queries.near("trace", new PeerAreaIntersections.Query(List.of(point, point)));
      capture += queries.comparisons();
      var saved = PeerSelections.read(queries.selections(), "", Set.of());
      var before = saved.replay(original, target);
      assertEquals(true, before.matches());
      replay += before.comparisons();
      var after = saved.replay(changed, target);
      replayEdited += after.comparisons();
      if (!after.matches()) stale.add(i);
    }
    assertEquals(39800, capture);
    assertEquals(39800, replay);
    assertEquals(39800, replayEdited);
    assertEquals(Set.of(97, 98, 99, 100, 101, 102, 103), stale);
  }

  /// A distinct own digest reflects both the point and its written reach.
  private static EditorResult.SolvedBinding row(int middle) {
    var options =
        Map.<String, JsonValue>of("distances", new JsonArray(List.of(new JsonString("span"))));
    var kind = kind(options, "trace");
    var elements = new ArrayList<EditorResult.Element>();
    var digests = new LinkedHashMap<String, byte[]>();
    for (int i = 0; i < 200; i++) {
      var trace = new Trace(List.of(new Position(4L * i, 0, 0)), i == 100 ? middle : 2);
      var name = "p" + i;
      elements.add(element(kind, name, trace.members()));
      var print = Fingerprint.of(new JsonObject(trace.members()));
      digests.put(name, HexFormat.of().parseHex(print.digits()));
    }
    var base = binding(options, List.of(kind), elements);
    return new EditorResult.SolvedBinding(
        base.metadata(),
        base.uses(),
        base.constraints(),
        elements,
        base.settings(),
        name -> java.util.Objects.requireNonNull(digests.get(name)));
  }
}

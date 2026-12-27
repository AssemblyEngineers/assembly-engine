package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.sync.protocol.RegistryFixtures.family;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/// Six structure types, an arch, a truss, a suspension span, a covered bridge with rafters, a
/// flying buttress and a cable-stayed fan, written in tuned syntax as flat records of a data-only
/// kind, each on a straight segmented span and on a curved walked one, and the fan also on a longer
/// straight span. The design binds with no finding, each span's lowerer turns its type's records
/// into one sweep of sections, keys, slots and braces for its own path, and the kernel lowers it.
/// The cells each span sets and the points of its slots are those that the contract's own model
/// gives the same sweep, written by hand in `expected/<span>/sweep.txt`, whose `set`, `brace` and
/// `point` lines are in `cells.txt`. Each section is laid without a gap, and each brace instance
/// takes the part of its slope band, turned the way it climbs.
class StructureTypesTest {
  private static final String ROOT = "/structure-types/";
  private static final List<String> FILES = List.of("site.ae", "types.ae", "spans.ae");
  private static final List<String> TYPES =
      List.of(
          "arch", "truss", "suspension", "covered_bridge", "flying_buttress", "cable_stayed_fan");
  private static final List<String> BANDS = List.of("flat", "gentle", "diagonal", "steep");
  // The model writes its cells in ascending order of y, then z, then x.
  private static final Comparator<Position> MODEL_ORDER =
      Comparator.comparingLong(Position::y)
          .thenComparingLong(Position::z)
          .thenComparingLong(Position::x);

  private static Site site;
  private static Map<String, Lowered> lowered;

  @BeforeAll
  static void bindAndLower() throws IOException {
    var files = new TreeMap<String, byte[]>();
    for (String file : FILES) {
      files.put(file, resource(file));
    }
    var types = new TreeMap<String, Element>();
    List<Registration> registrations = StructureTypes.registrations(n -> types.get(n.text()));

    Outcome<Site> compiled = TestSites.compile(files, kinds(registrations));
    site = (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
    var digests = new Digests(site.extensions(), Map.of());
    for (Site.Extension each : site.extensions()) {
      if (each.kind().equals(StructureTypes.TYPE)) {
        types.put(
            each.name(),
            ElementBlock.ofRule(each, StructureTypes.TYPE_MEMBERS, List.of(), digests, Map.of()));
      }
    }

    lowered = new TreeMap<>();
    for (Lowered each :
        TestLowering.lower(site, registrations, PlanData.airChunk(), registry(spans()))) {
      lowered.put(each.element().name(), each);
    }
  }

  // What binding knows of the component's kinds, as a load of it gives them.
  private static Kinds kinds(List<Registration> registrations) {
    var loaded =
        new Loaded(
            registrations,
            List.of(StructureTypes.COMPONENT),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(StructureTypes.COMPONENT, Set.of(StructureTypes.BODY.name().text())),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of());
    return loaded.kinds();
  }

  private static byte[] resource(String path) throws IOException {
    try (InputStream in = StructureTypesTest.class.getResourceAsStream(ROOT + path)) {
      return Objects.requireNonNull(in, path).readAllBytes();
    }
  }

  private static List<String> lines(String path) {
    try {
      return new String(resource(path), StandardCharsets.UTF_8).lines().toList();
    } catch (IOException e) {
      throw new AssertionError(path, e);
    }
  }

  private static List<String> spans() {
    var spans = new ArrayList<String>();
    for (String type : TYPES) {
      spans.add(type + "_straight");
      spans.add(type + "_curved");
    }
    spans.add("cable_stayed_fan_long");
    return spans;
  }

  private static List<String> expected(String span, String kind) {
    return lines("expected/" + span + "/cells.txt").stream()
        .filter(line -> line.startsWith(kind + " "))
        .toList();
  }

  // The words of each line of a kind in a span's `sweep.txt`.
  private static List<String[]> sweep(String span, String kind) {
    return lines("expected/" + span + "/sweep.txt").stream()
        .filter(line -> line.startsWith(kind + " "))
        .map(line -> line.split(" ", -1))
        .toList();
  }

  // The four parts of each brace of a span, in the order of the bands.
  private static List<List<String>> braceParts(String span) {
    return sweep(span, "brace").stream().map(words -> List.of(words).subList(10, 14)).toList();
  }

  // Each block a part names, a brace's with a `facing` a turn can set to any side.
  private static Registry registry(List<String> spans) {
    var blocks = new TreeMap<String, Registry.Family>(PlanData.registry().blocks());
    var none = new Registry.States(Map.of(), Map.of());
    var sides =
        new Registry.States(
            Map.of(StructureTypes.FACING, List.of("north", "south", "west", "east")),
            Map.of(StructureTypes.FACING, "east"));
    blocks.put("fixture:ornament", family(none));
    for (String span : spans) {
      sweep(span, "section").forEach(words -> blocks.put("fixture:" + words[4], family(none)));
      braceParts(span).stream()
          .flatMap(List::stream)
          .forEach(part -> blocks.put("fixture:" + part, family(sides)));
    }
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  private static SortedMap<Position, Lowered.SetCell> cells(String name) {
    Lowered.Composed composed = assertInstanceOf(Lowered.Composed.class, lowered.get(name), name);
    assertFalse(composed.outside(), name + " reaches outside the bounds");
    return composed.cells();
  }

  private static String partOf(Lowered.SetCell cell) {
    return cell.block().substring("fixture:".length());
  }

  private static List<Site.Extension> ofKind(String kind) {
    return site.extensions().stream().filter(each -> each.kind().equals(kind)).toList();
  }

  @Test
  void everyTypeIsDataOnlyAndEverySpanAndOrnamentLowersWithoutFinding() {
    assertEquals(
        new TreeSet<>(TYPES),
        new TreeSet<>(ofKind(StructureTypes.TYPE).stream().map(Site.Extension::name).toList()));
    for (String type : TYPES) {
      var composed = assertInstanceOf(Lowered.Composed.class, lowered.get(type), type);
      assertTrue(composed.expectsNoCells(), type);
      assertEquals(Map.of(), composed.cells(), type);
    }

    assertEquals(
        new TreeSet<>(spans()),
        new TreeSet<>(ofKind("span").stream().map(Site.Extension::name).toList()));
    for (String span : spans()) {
      assertFalse(cells(span).isEmpty(), span);
    }
    assertEquals(4, ofKind("ornament").size());
  }

  @Test
  void eachSpanSetsTheCellsTheContractModelGivesItsSweep() {
    for (String span : spans()) {
      var byModelOrder = new TreeMap<Position, Lowered.SetCell>(MODEL_ORDER);
      byModelOrder.putAll(cells(span));

      List<String> actual =
          byModelOrder.entrySet().stream().map(e -> set(e.getKey(), e.getValue())).toList();
      assertEquals(expected(span, "set"), actual, span);
    }
  }

  // A cell as the model writes it, `set <x> <y> <z> <part> [<facing>]`.
  private static String set(Position at, Lowered.SetCell cell) {
    String facing = cell.properties().get(StructureTypes.FACING);
    String turned = facing == null ? "" : " " + facing;
    return "set " + at.x() + " " + at.y() + " " + at.z() + " " + partOf(cell) + turned;
  }

  // An ornament stamps its block at each point of the slot of the span it is on, which follows a
  // section up and down and around the curve.
  @Test
  void eachOrnamentStampsItsBlockAtEachPointOfTheSlotItIsOn() {
    for (Site.Extension ornament : ofKind("ornament")) {
      var host = (Site.MemberValue.ElementValue) ornament.members().get(Lowers.Parts.HOST);
      var slot = (Site.MemberValue.SlotValue) ornament.members().get(Lowers.Parts.SLOT);

      var points = new TreeSet<Position>();
      for (String line : expected(host.name(), "point")) {
        String[] words = line.split(" ", -1);
        if (words[1].equals(slot.name())) {
          points.add(position(words, 3));
        }
      }

      assertTrue(points.size() >= 3, ornament.name());
      assertEquals(points, new TreeSet<>(cells(ornament.name()).keySet()), ornament.name());
    }
  }

  // The cells that hold a section's part are joined face to face, through cells of that part and
  // the cells of the braces, which take a section's cell where a brace's part ranks higher.
  @Test
  void eachSectionOfEachSpanIsLaidWithoutAGap() {
    for (String span : spans()) {
      SortedMap<Position, Lowered.SetCell> cells = cells(span);
      Set<String> braceParts = new HashSet<>();
      braceParts(span).forEach(braceParts::addAll);

      for (String part : new TreeSet<>(sweep(span, "section").stream().map(w -> w[4]).toList())) {
        var own = new HashSet<Position>();
        var passable = new HashSet<Position>();
        cells.forEach((at, cell) -> {
          if (partOf(cell).equals(part)) {
            own.add(at);
            passable.add(at);
          } else if (braceParts.contains(partOf(cell))) {
            passable.add(at);
          }
        });

        assertFalse(own.isEmpty(), span + " " + part);
        assertTrue(reached(own.iterator().next(), passable).containsAll(own), span + " " + part);
      }
    }
  }

  // Every cell of each instance holds its band's part or one that ranks above it. Where a cell
  // holds the part that ranks highest among the instances crossing it, and those instances agree
  // on their facing, the cell faces that way. Each instance that ranks highest at some cell of its
  // own is checked at one cell at least.
  @Test
  void eachBraceInstanceTakesThePartOfItsSlopeBand() {
    for (String span : spans()) {
      SortedMap<Position, Lowered.SetCell> cells = cells(span);
      List<Instance> instances = instances(span);
      assertFalse(instances.isEmpty(), span);

      var crossing = new HashMap<Position, List<Instance>>();
      for (Instance instance : instances) {
        for (Position cell : instance.cells()) {
          Lowered.SetCell set = cells.get(cell);
          assertTrue(set != null, span + " sets " + cell + " of " + instance.line());
          assertTrue(
              partOf(set).compareTo(instance.part()) >= 0,
              span + " ranks " + cell + " of " + instance.line());
          crossing.computeIfAbsent(cell, _ -> new ArrayList<>()).add(instance);
        }
      }

      var ranking = new HashSet<Instance>();
      var checked = new HashSet<Instance>();
      crossing.forEach((cell, here) -> {
        String top = here.stream().map(Instance::part).max(Comparator.naturalOrder()).get();
        List<Instance> highest = here.stream().filter(i -> i.part().equals(top)).toList();
        Lowered.SetCell set = cells.get(cell);
        if (!partOf(set).equals(top)) {
          return;
        }
        ranking.addAll(highest);
        Set<String> facings = new HashSet<>(highest.stream().map(Instance::facing).toList());
        if (facings.size() == 1) {
          String facing = facings.iterator().next();
          assertEquals(facing, set.properties().get(StructureTypes.FACING), span + " " + cell);
          checked.addAll(highest);
        }
      });
      for (Instance instance : ranking) {
        assertTrue(checked.contains(instance), span + " checks " + instance.line());
      }
    }
  }

  /// One brace instance of the model: its band's part, the way it faces, and its cells.
  private record Instance(String line, String part, String facing, List<Position> cells) {}

  private static List<Instance> instances(String span) {
    List<List<String>> parts = braceParts(span);
    var instances = new ArrayList<Instance>();
    for (String line : expected(span, "brace")) {
      String[] words = line.split(" ", -1);
      Position from = position(words, 5);
      Position to = position(words, 8);
      String band = band(from, to);
      assertEquals(words[3], band, line);
      String part = parts.get(Integer.parseInt(words[1])).get(BANDS.indexOf(band));
      instances.add(new Instance(line, part, words[4], CellGeometry.segment(from, to)));
    }
    return instances;
  }

  // The fan's tower and stays are placed by fractions of the span, so on each span its tower
  // stands at the middle station, counted by hand from the path: station 8 of 17 and 12 of 25 on
  // the straight spans, and station 10 of 21 on the curved one, at (9, 1) past the turn's start.
  @Test
  void theFansTowerStandsAtTheMiddleStationOfEachSpan() {
    Map<String, Position> top =
        Map.of(
            "cable_stayed_fan_straight", new Position(8, 32, 0),
            "cable_stayed_fan_long", new Position(12, 32, 0),
            "cable_stayed_fan_curved", new Position(9, 32, 1));
    top.forEach((span, at) -> {
      var tower = new TreeSet<Position>(MODEL_ORDER);
      cells(span)
          .forEach((cell, set) -> {
            if (partOf(set).equals("tower")) {
              tower.add(cell);
            }
          });
      assertEquals(12, tower.size(), span);
      assertEquals(at, tower.last(), span);
      assertTrue(tower.stream().allMatch(c -> c.x() == at.x() && c.z() == at.z()), span);
    });
  }

  // The slope band of the line between two ends, from its rise and its run.
  private static String band(Position from, Position to) {
    long rise = Math.abs(to.y() - from.y());
    long run = Math.max(Math.abs(to.x() - from.x()), Math.abs(to.z() - from.z()));
    if (rise == 0) {
      return "flat";
    }
    if (2 * rise < run) {
      return "gentle";
    }
    return rise <= 2 * run ? "diagonal" : "steep";
  }

  private static Position position(String[] words, int from) {
    long[] xyz = Arrays.stream(words, from, from + 3).mapToLong(Long::parseLong).toArray();
    return new Position(xyz[0], xyz[1], xyz[2]);
  }

  private static Set<Position> reached(Position first, Set<Position> passable) {
    var seen = new HashSet<Position>(List.of(first));
    var queue = new ArrayDeque<Position>(List.of(first));
    while (!queue.isEmpty()) {
      Position cell = queue.removeFirst();
      for (long[] d :
          new long[][] {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}}) {
        var next = new Position(cell.x() + d[0], cell.y() + d[1], cell.z() + d[2]);
        if (passable.contains(next) && seen.add(next)) {
          queue.addLast(next);
        }
      }
    }
    return seen;
  }
}

package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.sync.protocol.RegistryFixtures.family;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.lines.LineCell;
import org.assemblyengine.extension.api.space.lines.SegmentedLine;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingSupplier;

/// Pins how the resolver lays a sweep whose profile varies: a profile keyed at 0, 1/2 and 1 on a
/// straight and a curved path, a part element bound to a slot that follows a keyed section, two
/// braces that alternate along a curve, the slope bands of a brace, the causes that refuse a sweep,
/// and six structures the varying profiles were specified for, on a straight and a curved path.
class VaryingSweepsTest {
  private static final String COMPONENT = "fixture.profiles";
  private static final Role BODY =
      new Role(new RoleName("profiles:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role VERGE =
      new Role(new RoleName("profiles:verge"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Box SMALL = new Box(new Position(0, 0, 0), new Position(15, 15, 15));
  private static final Box LARGE = new Box(new Position(-16, 0, -16), new Position(47, 47, 47));
  private static final String FACING = "facing";
  private static final long TOP = Long.MAX_VALUE;
  private static final List<String> SIDES = List.of("north", "south", "west", "east");

  private static Anchor at(long x, long y, long z) {
    return new Anchor.At(new Position(x, y, z));
  }

  // A part named by its tag, of a block named for the part. A part with a `+` holds a variant
  // after it, so two parts of one tag differ.
  private static Part part(String name) {
    String tag = name.contains("+") ? name.substring(0, name.indexOf('+')) : name;
    return Part.of(BODY, tag, new BlockState(block(name), Map.of()));
  }

  // A part of a brace, whose block has a `facing` that is east and that a turn turns.
  private static Part facing(String name) {
    return Part.of(BODY, name, new BlockState(block(name), Map.of(FACING, "east")));
  }

  private static String block(String name) {
    return "fixture:" + name.replace("+", "__");
  }

  private static String partOf(Lowered.SetCell cell) {
    return cell.block().substring(cell.block().indexOf(':') + 1).replace("__", "+");
  }

  private static Section section(long across, long up, long toUp, String part, String name) {
    return new Section(across, up, toUp, part(part), Optional.of(new Name(name)));
  }

  private static Key key(long numerator, long denominator, Section... sections) {
    return new Key(
        new org.assemblyengine.extension.api.lowering.Place.Fraction(
            new Rational(numerator, denominator)),
        List.of(sections));
  }

  private static Brace brace(
      String from, long fromUp, String to, long toUp, long step, long every, long start, String p) {
    return new Brace(
        new Brace.End(new Name(from), 0, fromUp),
        new Brace.End(new Name(to), 0, toUp),
        step,
        every,
        start,
        new Brace.Parts(facing(p + "f"), facing(p + "g"), facing(p + "d"), facing(p + "s")));
  }

  private static Form.Sweep sweep(
      List<Anchor> path,
      List<Long> radii,
      List<Section> profile,
      List<Slot> slots,
      List<Key> keys,
      List<Brace> braces) {
    boolean walked = radii.stream().anyMatch(radius -> radius > 0);
    return new Form.Sweep(
        path,
        radii,
        walked ? Path.Laying.WALKED : Path.Laying.SEGMENTED,
        profile,
        slots,
        keys,
        braces);
  }

  private static Path pathOf(Form.Sweep sweep) {
    return new Path(
        sweep.path().stream().map(anchor -> ((Anchor.At) anchor).position()).toList(),
        sweep.radii(),
        sweep.laying());
  }

  private static Site.Extension extension(
      String name, String kind, Map<String, Site.MemberValue> members) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, members, Map.of());
  }

  private static Site.Extension stud(String name, String slot) {
    return extension(
        name,
        "stud",
        Map.of(
            Lowers.Parts.HOST,
            new Site.MemberValue.ElementValue("road"),
            Lowers.Parts.SLOT,
            new Site.MemberValue.SlotValue(slot)));
  }

  // What each element lowers to, by name: `road` gives the sweep, and each stud stamps stone at
  // each point of its slot. Each block a part names is in the registry, a brace's with a `facing`,
  // whose values are north and east alone for the parts named `unturned`.
  private static Map<String, Lowered> lower(
      Form.Sweep sweep, Box bounds, Set<String> unturned, Site.Extension... studs) {
    return lower(sweep, bounds, unturned, Map.of(), studs);
  }

  // What each element lowers to, as [#lower(Form.Sweep, Box, Set, Site.Extension...)] gives, with
  // the roles each element named in `owns` owns, every role for the others.
  private static Map<String, Lowered> lower(
      Form.Sweep sweep,
      Box bounds,
      Set<String> unturned,
      Map<String, Set<String>> owns,
      Site.Extension... studs) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    roles.put(VERGE.name().text(), VERGE);
    var road =
        new Registration(
            "track",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of(sweep)),
            roles);
    var stamp =
        new Registration(
            "stud",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Parts(_ -> Map.of(new Position(0, 0, 0), part("post"))),
            roles);

    var extensions = new TreeMap<String, Site.Extension>();
    extensions.put("road", extension("road", "track", Map.of()));
    for (Site.Extension each : studs) {
      extensions.put(each.name(), each);
    }

    var site =
        new Site(
            "minecraft:overworld",
            bounds,
            List.of(),
            List.copyOf(extensions.values()),
            List.of(),
            List.of(),
            owns);

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element :
        TestLowering.lower(
            site, List.of(road, stamp), PlanData.airChunk(), registry(sweep, unturned))) {
      lowered.put(element.element().name(), element);
    }
    return lowered;
  }

  private static Registry registry(Form.Sweep sweep, Set<String> unturned) {
    var blocks = new TreeMap<String, Registry.Family>(PlanData.registry().blocks());
    var none = new Registry.States(Map.of(), Map.of());
    blocks.put(block("post"), family(none));
    sweep.profile().forEach(each -> blocks.put(each.part().content().block(), family(none)));
    sweep.keys().stream()
        .flatMap(key -> key.sections().stream())
        .forEach(each -> blocks.put(each.part().content().block(), family(none)));

    for (Brace brace : sweep.braces()) {
      Brace.Parts parts = brace.parts();
      for (Part part : List.of(parts.flat(), parts.gentle(), parts.diagonal(), parts.steep())) {
        List<String> values = unturned.contains(part.tag()) ? List.of("north", "east") : SIDES;
        blocks.put(
            part.content().block(),
            family(new Registry.States(Map.of(FACING, values), Map.of(FACING, "east"))));
      }
    }
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  private static SortedMap<Position, Lowered.SetCell> cells(Lowered lowered) {
    Lowered.Composed composed = assertInstanceOf(Lowered.Composed.class, lowered);
    assertFalse(composed.outside(), "the sweep reaches outside the bounds");
    return composed.cells();
  }

  // The cells that hold a part.
  private static Set<Position> holding(SortedMap<Position, Lowered.SetCell> cells, String part) {
    var held = new HashSet<Position>();
    cells.forEach((at, cell) -> {
      if (partOf(cell).equals(part)) {
        held.add(at);
      }
    });
    return held;
  }

  // The rib of an arch keyed at 0, 1/2 and 1 at station `i` of `n`: from -6 up to -1 at the middle
  // and back, each value rounded half up in exact integers.
  private static long rib(long i, long n) {
    long last = n - 1;
    long twice = 2 * last;
    return 2 * i <= last
        ? Math.floorDiv(2 * (10 * i - 6 * last) + last, twice)
        : Math.floorDiv(2 * (4 * last - 10 * i) + last, twice);
  }

  private static Form.Sweep arch(List<Anchor> path, List<Long> radii, List<Slot> slots) {
    List<Key> keys =
        List.of(
            key(0, 1, section(0, 0, 0, "deck", "deck"), section(0, -6, -6, "rib", "rib")),
            key(1, 2, section(0, 0, 0, "deck", "deck"), section(0, -1, -1, "rib", "rib")),
            key(1, 1, section(0, 0, 0, "deck", "deck"), section(0, -6, -6, "rib", "rib")));
    return sweep(path, radii, List.of(), slots, keys, List.of());
  }

  @Test
  void onlyAnEmptyFinalKeyCanEndSectionTraversalEarly() {
    var deck = section(0, 0, 0, "deck", "deck");
    var start = key(0, 1, deck);
    var gap = key(1, 3);
    var resume = key(1, 2, deck);
    var end = key(2, 3);
    var path = List.of(at(0, 0, 0), at(10, 0, 0));
    var radii = List.of(0L, 0L);
    var sweep =
        sweep(path, radii, List.of(), List.of(), List.of(start, gap, resume, end), List.of());
    var profile = new StationProfile(sweep, 11);

    assertEquals(7, profile.sectionLimit(11));
    assertTrue(profile.at(4).isEmpty());
    assertEquals(List.of(deck), profile.at(6));
    assertTrue(profile.at(7).isEmpty());

    var resumed = sweep(path, radii, List.of(), List.of(), List.of(start, gap, resume), List.of());
    assertEquals(11, new StationProfile(resumed, 11).sectionLimit(11));
  }

  // On a straight path the rib is at its keyed height at each station, and where it moves to the
  // next station the column under its higher end takes every height between, so the rib is the
  // places and those columns and nothing else.
  @Test
  void aProfileKeyedAtTheStartTheMiddleAndTheEndLowersToItsCellsOnAStraightPath() {
    Form.Sweep arch = arch(List.of(at(1, 8, 7), at(15, 8, 7)), List.of(0L, 0L), List.of());
    SortedMap<Position, Lowered.SetCell> road = cells(lower(arch, SMALL, Set.of()).get("road"));

    long n = 15;
    var expected = new HashSet<Position>();
    for (long i = 0; i < n; i++) {
      expected.add(new Position(1 + i, 8 + rib(i, n), 7));
      if (i + 1 < n && rib(i + 1, n) != rib(i, n)) {
        // The higher end is the next station's cell when the rib rises, and this one's when it
        // falls.
        long x = rib(i + 1, n) > rib(i, n) ? 2 + i : 1 + i;
        long low = Math.min(rib(i, n), rib(i + 1, n));
        long high = Math.max(rib(i, n), rib(i + 1, n));
        for (long h = low; h <= high; h++) {
          expected.add(new Position(x, 8 + h, 7));
        }
      }
    }

    assertEquals(expected, holding(road, "rib"));
    assertEquals(new Position(8, 7, 7), new Position(8, 8 + rib(7, n), 7), "the crown is at -1");
    assertEquals(15, holding(road, "deck").size());
  }

  // On a curved path the rib is at its keyed height at each station's cell, and its cells join
  // face to face from the first station to the last.
  @Test
  void aProfileKeyedAtTheStartTheMiddleAndTheEndLowersToItsCellsOnACurvedPath() {
    Form.Sweep arch =
        arch(List.of(at(1, 8, 1), at(13, 8, 1), at(13, 8, 13)), List.of(0L, 5L, 0L), List.of());
    SortedMap<Position, Lowered.SetCell> road = cells(lower(arch, SMALL, Set.of()).get("road"));
    List<Path.Cell> stations = pathOf(arch).cells(0);
    long n = stations.size();

    Set<Position> rib = holding(road, "rib");
    for (int i = 0; i < n; i++) {
      Position station = stations.get(i).at();
      var place = new Position(station.x(), station.y() + rib(i, n), station.z());
      assertTrue(rib.contains(place), "the rib at station " + i);
    }

    assertEquals(stations.size(), holding(road, "deck").size());
    assertTrue(joined(rib), "the rib has no gap");
    long crown = rib.stream().mapToLong(Position::y).max().orElseThrow();
    assertEquals(7, crown);
  }

  // A part element bound to a slot that follows the rib stamps its part on the rib's place moved
  // one up at every station, between the keys as at them, and one bound to a slot that follows it
  // every 7 stations stamps it at the three keys.
  @Test
  void aPartElementBindsToASlotThatFollowsAKeyedSectionAtEveryKeyAndBetween() {
    Optional<Name> rib = Optional.of(new Name("rib"));
    var posts = new Slot(new Name("posts"), 0, 1, 1, rib);
    var keys = new Slot(new Name("keys"), 0, 1, 7, rib);
    Form.Sweep arch =
        arch(List.of(at(1, 8, 7), at(15, 8, 7)), List.of(0L, 0L), List.of(posts, keys));

    Map<String, Lowered> lowered =
        lower(arch, SMALL, Set.of(), stud("post", "posts"), stud("key", "keys"));

    var every = new HashSet<Position>();
    for (long i = 0; i < 15; i++) {
      every.add(new Position(1 + i, 9 + rib(i, 15), 7));
    }
    assertEquals(every, new HashSet<>(cells(lowered.get("post")).keySet()));
    assertEquals(
        Set.of(new Position(1, 3, 7), new Position(8, 8, 7), new Position(15, 3, 7)),
        new HashSet<>(cells(lowered.get("key")).keySet()));
  }

  // Two braces alternate between a bottom and a top chord along a curve: each instance's ends are
  // its chords' places, an instance that climbs meets the one that falls back at the same end, so
  // the zigzag has no gap, and every cell of an instance takes the part of its slope band, turned
  // the way it climbs.
  @Test
  void twoAlternatingBracesHaveNoGapsOnACurveAndEachSlopeBandTakesItsPart() {
    var path = List.of(at(1, 2, 1), at(14, 2, 1), at(14, 2, 14));
    List<Section> chords =
        List.of(section(0, 0, 0, "chord+b", "bottom"), section(0, 4, 4, "chord+t", "top"));
    var up = brace("bottom", 0, "top", 0, 4, 8, 0, "u");
    var down = brace("bottom", 0, "top", 0, -4, 8, 8, "w");
    Form.Sweep truss =
        sweep(path, List.of(0L, 6L, 0L), chords, List.of(), List.of(), List.of(up, down));

    SortedMap<Position, Lowered.SetCell> road = cells(lower(truss, SMALL, Set.of()).get("road"));
    List<Path.Cell> stations = pathOf(truss).cells(0);

    // A rising instance at each multiple of 8, and a falling one from each multiple of 8 after the
    // first back to the top 4 stations before it, where the rising one ends.
    int instances = 0;
    for (int s = 0; s + 4 < stations.size(); s += 8) {
      Position top = above(stations.get(s + 4).at(), 4);
      instance(road, stations.get(s).at(), top, "u", stations.get(s).facing().name());
      instances++;
      if (s + 8 < stations.size()) {
        instance(road, stations.get(s + 8).at(), top, "w", stations.get(s + 8).facing().name());
      }
    }
    assertTrue(instances >= 3, "the curve holds several instances");
  }

  // Checks one instance from its end `from` to its end `to`: each cell of its segment holds the
  // part of its band, facing the way it climbs from its lower end to its higher one, or the way
  // its station faces when it is flat.
  private static void instance(
      SortedMap<Position, Lowered.SetCell> road,
      Position from,
      Position to,
      String brace,
      String station) {
    long climb = Long.signum(to.y() - from.y());
    long dx = (to.x() - from.x()) * climb;
    long dz = (to.z() - from.z()) * climb;
    long rise = Math.abs(to.y() - from.y());
    long run = Math.max(Math.abs(dx), Math.abs(dz));
    String band = rise == 0 ? "f" : 2 * rise < run ? "g" : rise <= 2 * run ? "d" : "s";
    String facing =
        rise == 0 || (dx == 0 && dz == 0)
            ? station.toLowerCase(Locale.ROOT)
            : Math.abs(dx) >= Math.abs(dz)
                ? (dx >= 0 ? "east" : "west")
                : (dz > 0 ? "south" : "north");

    // Another instance may meet this one at an end and take it, so only its inner cells are held to
    // its band.
    List<Position> cells = CellGeometry.segment(from, to);
    for (Position cell : cells) {
      Lowered.SetCell set = road.get(cell);
      assertTrue(set != null, "the brace sets " + cell);
      if (cell.equals(from) || cell.equals(to)) {
        continue;
      }
      assertEquals(brace + band, partOf(set), "the band's part at " + cell);
      assertEquals(facing, set.properties().get(FACING), "the facing at " + cell);
    }
  }

  // Each band takes its part: a brace that rises 0, 1, 4 and 9 cells over 4 stations is flat,
  // gentle, diagonal and steep, and one that falls along the path faces back along it.
  @Test
  void eachSlopeBandTakesItsPartAndABraceFacesTheWayItClimbs() {
    var path = List.of(at(1, 2, 7), at(14, 2, 7));
    for (long rise : new long[] {0, 1, 4, 9}) {
      List<Section> chords =
          List.of(section(0, 0, 0, "chord+b", "bottom"), section(0, rise, rise, "chord+t", "top"));
      var braces =
          List.of(
              brace("bottom", 0, "top", 0, 4, 100, 0, "u"),
              brace("top", 0, "bottom", 0, 4, 100, 6, "w"));
      Form.Sweep sweep = sweep(path, List.of(0L, 0L), chords, List.of(), List.of(), braces);
      SortedMap<Position, Lowered.SetCell> road = cells(lower(sweep, SMALL, Set.of()).get("road"));

      String band = rise == 0 ? "f" : rise == 1 ? "g" : rise == 4 ? "d" : "s";
      assertEquals("u" + band, partOf(road.get(new Position(5, 2 + rise, 7))), "rise " + rise);
      instance(road, new Position(1, 2, 7), new Position(5, 2 + rise, 7), "u", "EAST");

      // The second runs from the top at station 6 down to the bottom at station 10, so it climbs
      // west, back along the path, unless it is flat.
      instance(road, new Position(7, 2 + rise, 7), new Position(11, 2, 7), "w", "EAST");
      String falling = rise == 0 ? "east" : "west";
      assertEquals(falling, road.get(new Position(7, 2 + rise, 7)).properties().get(FACING));
    }
  }

  // On this segmented path a moving section's stretch holds more than one cell where the line
  // turns and steps, so a join that starts at the first cell of the stretch rather than the last
  // sets a cell, (3, 67, -17), that neither a stretch nor a join sets.
  @Test
  void aJoinStartsAtTheLastCellOfTheStationsStretch() {
    List<Position> corners =
        List.of(
            new Position(0, 64, 0),
            new Position(8, 64, 0),
            new Position(8, 64, -7),
            new Position(2, 64, -19));
    var keys =
        List.of(key(2, 5, section(3, 2, 5, "p", "c")), key(1, 1, section(-2, 3, 3, "p", "c")));
    List<Anchor> path = corners.stream().map(c -> at(c.x(), c.y(), c.z())).toList();
    Form.Sweep sweep = sweep(path, List.of(0L, 0L, 0L, 0L), List.of(), List.of(), keys, List.of());

    var bounds = new Box(new Position(-32, 0, -32), new Position(32, 96, 32));
    SortedMap<Position, Lowered.SetCell> road = cells(lower(sweep, bounds, Set.of()).get("road"));

    Set<Position> expected = Joins.of(sweep, corners);
    assertEquals(expected, holding(road, "p"));
    assertFalse(expected.contains(new Position(3, 67, -17)));
  }

  // On a segmented path that falls west, the section moves from across 0 at station 1 to across 3
  // at station 2, from E (-2, 61, 0) to G (-5, 59, -1). The join's cells run from y 59 to 61, and E
  // is its higher end, since both tops are the end's own y and E's is higher. A join whose inner
  // columns take E's y alone leaves (-3, 60, 0) and (-4, 59, -1) out, so nothing joins it to G.
  @Test
  void aJoinOnASlopedPathSetsItsInnerColumnsAtEveryYFromItsLowestCellToItsHighest() {
    List<Position> corners = List.of(new Position(-1, 61, -1), new Position(-6, 59, 3));
    var keys =
        List.of(
            new Key(station(0), List.of(section(-3, 0, 0, "p", "c"))),
            new Key(station(1), List.of(section(0, 0, 0, "p", "c"))),
            new Key(station(2), List.of(section(3, 0, 0, "p", "c"))));

    Set<Position> held = sloped(corners, keys);

    for (long y = 59; y <= 61; y++) {
      assertTrue(held.contains(new Position(-2, y, 0)), "E's column at y " + y);
      assertTrue(held.contains(new Position(-3, y, 0)), "the first inner column at y " + y);
      assertTrue(held.contains(new Position(-4, y, -1)), "the last inner column at y " + y);
    }
    assertFalse(held.contains(new Position(-5, 60, -1)), "G is not the join's higher end");
  }

  // On a segmented path that climbs east, a run from 0 to 1 at across 0 moves to 0 to 2 at across 2
  // between stations 0 and 1, from E (0, 60, 0) to G (1, 61, 2). The join's cells run from y 60,
  // E's lowest, to 63, G's highest, and G is its higher end. A higher end at its own heights alone,
  // y 61 to 63, leaves (1, 60, 2) out, and inner columns at E's y alone leave (0, 63, 1) out.
  @Test
  void theHigherEndOfAJoinOnASlopedPathTakesTheLowestCellOfTheOtherEnd() {
    List<Position> corners = List.of(new Position(0, 60, 0), new Position(8, 64, 0));
    var keys =
        List.of(
            new Key(station(0), List.of(section(0, 0, 1, "p", "c"))),
            new Key(station(2), List.of(section(3, 0, 2, "p", "c"))));

    Set<Position> held = sloped(corners, keys);

    for (long y = 60; y <= 63; y++) {
      assertTrue(held.contains(new Position(0, y, 1)), "the first inner column at y " + y);
      assertTrue(held.contains(new Position(1, y, 1)), "the last inner column at y " + y);
      assertTrue(held.contains(new Position(1, y, 2)), "G's column at y " + y);
    }
    assertFalse(held.contains(new Position(0, 62, 0)), "E is not the join's higher end");
  }

  private static org.assemblyengine.extension.api.lowering.Place station(long index) {
    return new org.assemblyengine.extension.api.lowering.Place.Station(index);
  }

  // The cells a keyed sweep of one section along a segmented path sets with its part, held to the
  // cells the stations alone give.
  private static Set<Position> sloped(List<Position> corners, List<Key> keys) {
    List<Anchor> path = corners.stream().map(c -> at(c.x(), c.y(), c.z())).toList();
    List<Long> radii = corners.stream().map(_ -> 0L).toList();
    Form.Sweep sweep = sweep(path, radii, List.of(), List.of(), keys, List.of());

    var bounds = new Box(new Position(-32, 0, -32), new Position(32, 96, 32));
    Set<Position> held = holding(cells(lower(sweep, bounds, Set.of()).get("road")), "p");

    assertEquals(Joins.of(sweep, corners), held);
    return held;
  }

  /// The cells of a sweep of one section along a segmented path, worked out from the stations
  /// alone: each station's cell on a line is the first nearest it from the last station's cell to
  /// the end of the station's corner, its stretch runs to the cell before the next station's, and a
  /// join runs from the stretch's last cell to the next station's cell, at every y from the lowest
  /// cell either end sets to the highest.
  private static final class Joins {
    private final List<LineCell> stations;
    private final StationProfile profile;
    private final Set<Position> cells = new HashSet<>();
    private final List<Position> corners;

    private Joins(Form.Sweep sweep, List<Position> corners) {
      this.corners = corners;
      this.stations = line(0);
      this.profile = new StationProfile(sweep, stations.size());
    }

    static Set<Position> of(Form.Sweep sweep, List<Position> corners) {
      var joins = new Joins(sweep, corners);
      for (int i = 0; i < joins.stations.size(); i++) {
        joins.station(i);
      }
      return joins.cells;
    }

    private void station(int i) {
      Section section = profile.at(i).getFirst();
      List<LineCell> line = line(section.across());
      int[] mapped = mapped(line);
      boolean last = i + 1 == stations.size();
      int end = last ? line.size() - 1 : Math.max(mapped[i], mapped[i + 1] - 1);
      for (int c = mapped[i]; c <= end; c++) {
        column(line.get(c).cell().at(), section.up(), section.toUp());
      }

      if (!last && StationProfile.moves(profile.at(i), profile.at(i + 1), 0)) {
        Section next = profile.at(i + 1).getFirst();
        List<LineCell> after = line(next.across());
        Position to = after.get(mapped(after)[i + 1]).cell().at();
        join(section, next, line.get(end).cell().at(), to);
      }
    }

    // Each column of the join, inner or its higher end, takes every y from the lowest cell either
    // end sets to the highest.
    private void join(Section here, Section next, Position from, Position to) {
      long fromTop = from.y() + here.toUp();
      long toTop = to.y() + next.toUp();
      boolean higher =
          toTop > fromTop || (toTop == fromTop && to.y() + next.up() < from.y() + here.up());
      List<Position> walk = VaryingSweep.walk(from, to);
      var columns = new ArrayList<>(walk.subList(1, Math.max(1, walk.size() - 1)));
      columns.add(higher ? walk.getLast() : walk.getFirst());

      long bottom = Math.min(from.y() + here.up(), to.y() + next.up());
      long top = Math.max(fromTop, toTop);
      columns.forEach(cell -> column(new Position(cell.x(), 0, cell.z()), bottom, top));
    }

    private void column(Position cell, long bottom, long top) {
      for (long h = bottom; h <= top; h++) {
        cells.add(new Position(cell.x(), cell.y() + h, cell.z()));
      }
    }

    private List<LineCell> line(long across) {
      var line = new ArrayList<LineCell>();
      SegmentedLine.cursor(corners, across).forEachRemaining(line::add);
      return line;
    }

    /// The index of each station's cell on a line.
    private int[] mapped(List<LineCell> line) {
      var mapped = new int[stations.size()];
      for (int i = 1; i < stations.size(); i++) {
        LineCell station = stations.get(i);
        int best = mapped[i - 1];
        for (int c = best; c < line.size() && line.get(c).corner() <= station.corner(); c++) {
          if (apart(line.get(c), station) < apart(line.get(best), station)) {
            best = c;
          }
        }
        mapped[i] = best;
      }
      return mapped;
    }

    private static long apart(LineCell cell, LineCell station) {
      long dx = cell.cell().at().x() - station.cell().at().x();
      long dz = cell.cell().at().z() - station.cell().at().z();
      return dx * dx + dz * dz;
    }
  }

  @Test
  void aSweepWithARunWhoseBottomIsAboveItsTopIsRefusedWithInvertedRun() {
    var keys =
        List.of(
            key(0, 1, section(0, 0, 2, "wall", "wall")),
            key(1, 1, section(0, 2, 1, "wall", "wall")));
    Form.Sweep sweep =
        sweep(
            List.of(at(1, 2, 7), at(9, 2, 7)),
            List.of(0L, 0L),
            List.of(),
            List.of(),
            keys,
            List.of());

    assertEquals(
        Set.of(Cause.INVERTED_RUN),
        assertInstanceOf(Lowered.Unresolved.class, lower(sweep, SMALL, Set.of()).get("road"))
            .causes());
  }

  @Test
  void aSlotOrABraceThatNamesNoSectionIsRefusedWithUnknownSection() {
    var path = List.of(at(1, 2, 7), at(9, 2, 7));
    List<Section> deck = List.of(section(0, 0, 0, "deck", "deck"));
    var slot = new Slot(new Name("posts"), 0, 1, 1, Optional.of(new Name("rail")));
    var brace = brace("deck", 0, "rail", 0, 2, 4, 0, "b");

    for (Form.Sweep sweep :
        List.of(
            sweep(path, List.of(0L, 0L), deck, List.of(slot), List.of(), List.of()),
            sweep(path, List.of(0L, 0L), deck, List.of(), List.of(), List.of(brace)))) {
      assertEquals(
          Set.of(Cause.UNKNOWN_SECTION),
          assertInstanceOf(Lowered.Unresolved.class, lower(sweep, SMALL, Set.of()).get("road"))
              .causes());
    }
  }

  // A brace instance that climbs west turns its part twice, which a block no rule turns cannot be.
  @Test
  void aBracePartThatCannotTurnTheWayItsInstanceClimbsIsRefusedWithUndeclaredDirection() {
    var path = List.of(at(1, 2, 7), at(9, 2, 7));
    List<Section> chords =
        List.of(section(0, 0, 0, "chord+b", "bottom"), section(0, 3, 3, "chord+t", "top"));
    var brace = brace("top", 0, "bottom", 0, 3, 4, 2, "c");
    Form.Sweep sweep = sweep(path, List.of(0L, 0L), chords, List.of(), List.of(), List.of(brace));

    assertEquals(
        Set.of(Cause.UNDECLARED_DIRECTION),
        assertInstanceOf(Lowered.Unresolved.class, lower(sweep, SMALL, Set.of("cd")).get("road"))
            .causes());
  }

  // A run that climbs from 0 to 40 up at station 1, 30 cells under the greatest y a `long` holds:
  // its join reaches past that y, so the sweep is outside the bounds, as a column whose top passes
  // it is. A join cut to the greatest y and laid cell by cell up to it never ends.
  @Test
  void aJoinThatReachesPastTheGreatestYIsOutsideTheBounds() {
    var bounds = new Box(new Position(-10, TOP - 60, -10), new Position(20, TOP, 10));

    Lowered road = bounded(() -> lower(climbing(TOP - 30, 0, 40), bounds, Set.of()).get("road"));

    assertOutside(road);
  }

  // The same sweep with bounds that stop one cell under the greatest y.
  @Test
  void aJoinThatReachesPastTheGreatestYIsOutsideBoundsThatStopUnderIt() {
    var bounds = new Box(new Position(-10, TOP - 60, -10), new Position(20, TOP - 1, 10));

    Lowered road = bounded(() -> lower(climbing(TOP - 30, 0, 40), bounds, Set.of()).get("road"));

    assertOutside(road);
  }

  // A run that falls from 0 to 40 down at station 1, 30 cells over the least y a `long` holds.
  @Test
  void aJoinThatReachesPastTheLeastYIsOutsideTheBounds() {
    var bounds =
        new Box(new Position(-10, Long.MIN_VALUE, -10), new Position(20, Long.MIN_VALUE + 60, 10));

    Lowered road =
        bounded(() -> lower(climbing(Long.MIN_VALUE + 30, -40, 0), bounds, Set.of()).get("road"));

    assertOutside(road);
  }

  // The same climbing run under a role the element does not own, beside a deck it owns: the run is
  // passed over before any of its cells, so its join past the greatest y puts nothing outside the
  // bounds, and the deck sets its one cell at each of the 9 stations.
  @Test
  void aJoinPastTheGreatestYOfAPartTheElementDoesNotOwnIsPassedOver() {
    var bounds = new Box(new Position(-10, TOP - 60, -10), new Position(20, TOP, 10));
    Part verge = Part.of(VERGE, "v", new BlockState(block("v"), Map.of()));
    var keys =
        List.of(
            new Key(
                station(0),
                List.of(
                    section(0, 0, 0, "deck", "deck"),
                    new Section(0, 0, 0, verge, Optional.of(new Name("v"))))),
            new Key(
                station(1),
                List.of(
                    section(0, 0, 0, "deck", "deck"),
                    new Section(1, 0, 40, verge, Optional.of(new Name("v"))))));
    Form.Sweep sweep =
        sweep(
            List.of(at(0, TOP - 30, 0), at(8, TOP - 22, 0)),
            List.of(0L, 0L),
            List.of(),
            List.of(),
            keys,
            List.of());
    Map<String, Set<String>> owns = Map.of("road", Set.of(BODY.name().text()));

    Lowered road = bounded(() -> lower(sweep, bounds, Set.of(), owns).get("road"));

    SortedMap<Position, Lowered.SetCell> set = cells(road);
    assertEquals(9, set.size());
    assertEquals(9, holding(set, "deck").size());
  }

  // A level run from 0 to 30 up whose top is the greatest y a `long` holds, inside the bounds: each
  // column and each seam column ends at that y.
  @Test
  void aColumnWhoseTopIsTheGreatestYIsLaidToIt() {
    var bounds = new Box(new Position(-10, TOP - 60, -10), new Position(20, TOP, 10));
    var keys =
        List.of(key(0, 1, section(0, 0, 30, "p", "c")), key(1, 1, section(0, 0, 30, "p", "c")));
    Form.Sweep sweep =
        sweep(
            List.of(at(0, TOP - 30, 0), at(8, TOP - 30, 0)),
            List.of(0L, 0L),
            List.of(),
            List.of(),
            keys,
            List.of());

    Lowered road = bounded(() -> lower(sweep, bounds, Set.of()).get("road"));

    Set<Position> held = holding(cells(road), "p");
    assertEquals(9 * 31, held.size());
    assertTrue(held.contains(new Position(0, TOP, 0)));
    assertTrue(held.contains(new Position(8, TOP, 0)));
    assertTrue(((Lowered.Composed) road).seams().contains(new Position(-1, TOP, 0)));
  }

  // A run on a segmented path that climbs east from y `low` to `low + 8`, one cell high at station
  // 0 and from `up` to `toUp` one line to the right at station 1.
  private static Form.Sweep climbing(long low, long up, long toUp) {
    var keys =
        List.of(
            new Key(station(0), List.of(section(0, 0, 0, "p", "c"))),
            new Key(station(1), List.of(section(1, up, toUp, "p", "c"))));
    return sweep(
        List.of(at(0, low, 0), at(8, low + 8, 0)),
        List.of(0L, 0L),
        List.of(),
        List.of(),
        keys,
        List.of());
  }

  // Lowers within a time far longer than these sweeps take, so a lowering that never ends fails.
  private static Lowered bounded(ThrowingSupplier<Lowered> lowering) {
    return assertTimeoutPreemptively(Duration.ofSeconds(30), lowering);
  }

  private static void assertOutside(Lowered road) {
    Lowered.Composed composed = assertInstanceOf(Lowered.Composed.class, road);
    assertTrue(composed.outside(), "the sweep is outside the bounds");
    assertTrue(composed.cells().isEmpty(), "a sweep outside the bounds sets no cell");
  }

  // A rib keyed below the bounds, and a slot that follows it there, set no cell and point nowhere.
  @Test
  void aKeyedSectionOrAFollowingSlotOutsideTheBoundsSetsNoCell() {
    var keys =
        List.of(
            key(0, 1, section(0, 0, 0, "deck", "deck"), section(0, -1, -1, "rib", "rib")),
            key(1, 1, section(0, 0, 0, "deck", "deck"), section(0, -4, -4, "rib", "rib")));
    var posts = new Slot(new Name("posts"), 0, 0, 1, Optional.of(new Name("rib")));
    Form.Sweep sweep =
        sweep(
            List.of(at(1, 2, 7), at(9, 2, 7)),
            List.of(0L, 0L),
            List.of(),
            List.of(posts),
            keys,
            List.of());

    Map<String, Lowered> lowered = lower(sweep, SMALL, Set.of(), stud("post", "posts"));
    Lowered.Composed road = assertInstanceOf(Lowered.Composed.class, lowered.get("road"));
    assertTrue(road.outside());
    assertTrue(road.cells().isEmpty());
    assertTrue(assertInstanceOf(Lowered.Composed.class, lowered.get("post")).outside());
  }

  // The six structures, each on a straight and a curved path: each is laid inside the bounds,
  // every brace sets cells, every section at 0 has its place set at every station where it is, and
  // a keyed section's cells, with any brace's that took one of them, join each station's to the
  // next's.
  @Test
  void sixStructuresLowerWithNoGapOnAStraightOrACurvedPath() {
    List<List<Anchor>> paths =
        List.of(
            List.of(at(0, 20, 0), at(24, 20, 0)),
            List.of(at(0, 20, 0), at(14, 20, 0), at(14, 20, 14)));
    List<List<Long>> radii = List.of(List.of(0L, 0L), List.of(0L, 6L, 0L));

    for (int p = 0; p < paths.size(); p++) {
      for (Form.Sweep structure : Structures.all(paths.get(p), radii.get(p))) {
        SortedMap<Position, Lowered.SetCell> road =
            cells(lower(structure, LARGE, Set.of()).get("road"));
        check(structure, road);
      }
    }
  }

  private static void check(Form.Sweep structure, SortedMap<Position, Lowered.SetCell> road) {
    List<Path.Cell> stations = pathOf(structure).cells(0);
    var profile = new StationProfile(structure, stations.size());
    Set<String> braceParts = new HashSet<>();
    for (Brace brace : structure.braces()) {
      Brace.Parts parts = brace.parts();
      List<String> four =
          List.of(
              parts.flat().tag(),
              parts.gentle().tag(),
              parts.diagonal().tag(),
              parts.steep().tag());
      braceParts.addAll(four);
      assertTrue(
          road.values().stream().anyMatch(cell -> four.contains(partOf(cell))),
          "a brace sets cells");
    }

    for (int i = 0; i < stations.size(); i++) {
      Position station = stations.get(i).at();
      List<Section> here = profile.at(i);
      for (int s = 0; s < here.size(); s++) {
        Section section = here.get(s);
        if (section.across() != 0) {
          continue;
        }
        assertTrue(road.containsKey(above(station, section.toUp())), "the place of " + section);

        if (i + 1 < stations.size() && StationProfile.continues(here, profile.at(i + 1), s)) {
          Section next = profile.at(i + 1).get(s);
          Position to = above(stations.get(i + 1).at(), next.toUp());
          // Where lines of one tag overlap, as a deck's do inside a turn, the later section takes
          // the cell, so any part of the section's tag carries it on.
          assertTrue(
              reaches(road, above(station, section.toUp()), to, section.part().tag(), braceParts),
              "station " + i + " of " + section + " joins the next");
        }
      }
    }
  }

  private static Position above(Position cell, long up) {
    return new Position(cell.x(), cell.y() + up, cell.z());
  }

  // Whether one cell reaches another face to face through cells that hold a part of a tag or a
  // brace's part.
  private static boolean reaches(
      SortedMap<Position, Lowered.SetCell> road,
      Position from,
      Position to,
      String tag,
      Set<String> braceParts) {
    var seen = new HashSet<Position>(List.of(from));
    var queue = new ArrayDeque<Position>(List.of(from));
    while (!queue.isEmpty()) {
      Position cell = queue.removeFirst();
      if (cell.equals(to)) {
        return true;
      }
      for (Position next : faces(cell)) {
        Lowered.SetCell set = road.get(next);
        boolean passes =
            set != null
                && (partOf(set).split("\\+", -1)[0].equals(tag)
                    || braceParts.contains(partOf(set)));
        if (passes && seen.add(next)) {
          queue.addLast(next);
        }
      }
    }
    return false;
  }

  private static boolean joined(Set<Position> cells) {
    Position first = cells.iterator().next();
    var seen = new HashSet<Position>(List.of(first));
    var queue = new ArrayDeque<Position>(List.of(first));
    while (!queue.isEmpty()) {
      for (Position next : faces(queue.removeFirst())) {
        if (cells.contains(next) && seen.add(next)) {
          queue.addLast(next);
        }
      }
    }
    return seen.size() == cells.size();
  }

  private static List<Position> faces(Position cell) {
    return List.of(
        new Position(cell.x() + 1, cell.y(), cell.z()),
        new Position(cell.x() - 1, cell.y(), cell.z()),
        new Position(cell.x(), cell.y() + 1, cell.z()),
        new Position(cell.x(), cell.y() - 1, cell.z()),
        new Position(cell.x(), cell.y(), cell.z() + 1),
        new Position(cell.x(), cell.y(), cell.z() - 1));
  }

  /// The six structures varying profiles were specified for: a truss, a covered bridge, a
  /// cable-stayed fan, an arch, a suspension bridge and a flying buttress.
  private static final class Structures {
    private Structures() {}

    static List<Form.Sweep> all(List<Anchor> path, List<Long> radii) {
      return List.of(
          truss(path, radii),
          covered(path, radii),
          fan(path, radii),
          archOf(path, radii),
          suspension(path, radii),
          buttress(path, radii));
    }

    private static Form.Sweep truss(List<Anchor> path, List<Long> radii) {
      List<Section> chords =
          List.of(section(0, 0, 0, "chord+b", "bottom"), section(0, 4, 4, "chord+t", "top"));
      var braces =
          List.of(
              brace("bottom", 0, "top", 0, 4, 8, 0, "b"),
              brace("bottom", 0, "top", 0, -4, 8, 8, "b"),
              brace("bottom", 0, "top", 0, 0, 4, 0, "b"));
      return sweep(path, radii, chords, List.of(), List.of(), braces);
    }

    private static Form.Sweep covered(List<Anchor> path, List<Long> radii) {
      var profile = new ArrayList<Section>();
      for (long a = -3; a <= 3; a++) {
        profile.add(section(a, 0, 0, "deck+" + (a + 3), "d" + (a + 3)));
      }
      profile.add(section(-3, 1, 4, "wall+l", "wall_l"));
      profile.add(section(3, 1, 4, "wall+r", "wall_r"));
      profile.add(section(0, 7, 7, "ridge", "ridge"));
      var braces =
          List.of(
              brace("wall_l", 0, "ridge", 0, 0, 2, 0, "r"),
              brace("wall_r", 0, "ridge", 0, 0, 2, 0, "r"));
      return sweep(path, radii, profile, List.of(), List.of(), braces);
    }

    private static Form.Sweep fan(List<Anchor> path, List<Long> radii) {
      var deck = new ArrayList<Section>();
      for (long a = -2; a <= 2; a++) {
        deck.add(section(a, 0, 0, "deck+" + (a + 2), "d" + (a + 2)));
      }
      var tower = new ArrayList<>(deck);
      tower.add(section(0, 1, 12, "tower", "tower"));
      List<Key> keys =
          List.of(
              new Key(new org.assemblyengine.extension.api.lowering.Place.Station(0), deck),
              new Key(new org.assemblyengine.extension.api.lowering.Place.Station(12), tower),
              new Key(new org.assemblyengine.extension.api.lowering.Place.Station(13), deck));
      var braces = new ArrayList<Brace>();
      for (long d : new long[] {-10, -8, -6, -4, -2, 2, 4, 6, 8, 10}) {
        braces.add(brace("tower", 0, "d2", 0, d, 1000, 12, "s"));
      }
      return sweep(path, radii, List.of(), List.of(), keys, braces);
    }

    private static Form.Sweep archOf(List<Anchor> path, List<Long> radii) {
      List<Key> keys =
          List.of(
              key(0, 1, section(0, 0, 0, "deck", "deck"), section(0, -9, -9, "rib", "rib")),
              key(1, 2, section(0, 0, 0, "deck", "deck"), section(0, -2, -2, "rib", "rib")),
              key(1, 1, section(0, 0, 0, "deck", "deck"), section(0, -9, -9, "rib", "rib")));
      var parapet = new Slot(new Name("parapet"), 1, 1, 8, Optional.of(new Name("deck")));
      return sweep(
          path,
          radii,
          List.of(),
          List.of(parapet),
          keys,
          List.of(brace("rib", 0, "deck", 0, 0, 3, 0, "p")));
    }

    private static Form.Sweep suspension(List<Anchor> path, List<Long> radii) {
      List<Key> keys =
          List.of(
              key(0, 1, section(0, 0, 0, "deck", "deck"), section(0, 12, 12, "cable", "cable")),
              key(1, 2, section(0, 0, 0, "deck", "deck"), section(0, 3, 3, "cable", "cable")),
              key(1, 1, section(0, 0, 0, "deck", "deck"), section(0, 12, 12, "cable", "cable")));
      return sweep(
          path,
          radii,
          List.of(),
          List.of(),
          keys,
          List.of(brace("cable", 0, "deck", 0, 0, 3, 0, "h")));
    }

    private static Form.Sweep buttress(List<Anchor> path, List<Long> radii) {
      List<Section> profile =
          List.of(section(0, 0, 10, "wall", "wall"), section(6, 0, 4, "pier", "pier"));
      var pinnacle = new Slot(new Name("pinnacle"), 0, 1, 6, Optional.of(new Name("pier")));
      return sweep(
          path,
          radii,
          profile,
          List.of(pinnacle),
          List.of(),
          List.of(brace("pier", 0, "wall", -2, 0, 6, 0, "f")));
    }
  }
}

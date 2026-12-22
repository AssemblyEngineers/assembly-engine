package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/curved-sweeps` and under
/// `engine/conformance/fixtures/walked-paths` through the extension API and the real lowerer. A
/// case gives a sweep's corners with their radii, its profile and its slots, and may first name the
/// laying of its path, `walked` or `segmented`. For a path the records hold it compares the cells
/// `Path.cells` gives for 0 and for the offset of each section, the cells the sweep sets and the
/// points of its slots with the case's lines, and then does it all again and compares the second
/// run with `again.txt`. For a path that cannot be laid it expects the finding of the element and
/// an exception from the records or from `cells`, and for corners the records refuse it expects the
/// exception from both.
///
/// The sweep is lowered by an element of a kind whose lowerer returns it, with each part of a block
/// named for its tag, and the points of each slot are read from the stamps of a part element bound
/// to it, whose one part marks the point and whose other, a cell up and one ahead, shows the way
/// the point faces. A solver's lowering of the same sweep has to answer as the plan does. The cases
/// are found by listing the directory, so a new case runs without a change here and an empty
/// directory fails.
class CurvedSweepsConformanceTest {
  private static final Path ROOT = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String COMPONENT = "fixture.curves";
  private static final String AIR = "minecraft:air";
  private static final String ROAD = "road";
  private static final String MARK = "minecraft:oak_stairs";
  private static final int MARGIN = 3;

  // The slowest correct case takes about 12 seconds.
  private static final Duration LIMIT = Duration.ofMinutes(2);
  private static final int CHUNK = 16;
  private static final Role BODY =
      new Role(new RoleName("curves:body"), SpatialClass.BODY, Scope.UNSCOPED);

  /// A corner of a case: a position and a radius.
  private record Corner(Position at, long radius) {}

  /// A section of a case's profile, its part named by a tag.
  private record Spec(long across, long up, String tag) {}

  /// A slot of a case.
  private record Notch(String name, long across, long up, long every) {}

  /// The laying a case's `sweep.txt` names, or none when it names none and the path and the sweep
  /// are made by the constructors that take no laying.
  private enum Named {
    NONE,
    WALKED,
    SEGMENTED
  }

  /// A case's sweep.
  private record Sweep(Named named, List<Corner> corners, List<Spec> profile, List<Notch> slots) {
    org.assemblyengine.extension.api.space.Path path() {
      return switch (named) {
        case NONE -> new org.assemblyengine.extension.api.space.Path(positions(), radii());
        case WALKED ->
            new org.assemblyengine.extension.api.space.Path(
                positions(), radii(), org.assemblyengine.extension.api.space.Path.Laying.WALKED);
        case SEGMENTED ->
            new org.assemblyengine.extension.api.space.Path(
                positions(), radii(), org.assemblyengine.extension.api.space.Path.Laying.SEGMENTED);
      };
    }

    Form.Sweep form() {
      return switch (named) {
        case NONE -> new Form.Sweep(anchors(), radii(), sections(), notches());
        case WALKED ->
            new Form.Sweep(
                anchors(),
                radii(),
                org.assemblyengine.extension.api.space.Path.Laying.WALKED,
                sections(),
                notches());
        case SEGMENTED ->
            new Form.Sweep(
                anchors(),
                radii(),
                org.assemblyengine.extension.api.space.Path.Laying.SEGMENTED,
                sections(),
                notches());
      };
    }

    List<Position> positions() {
      return corners.stream().map(Corner::at).toList();
    }

    List<Long> radii() {
      return corners.stream().map(Corner::radius).toList();
    }

    List<Section> sections() {
      return profile.stream()
          .map(spec -> new Section(spec.across(), spec.up(), part(spec.tag(), blockOf(spec.tag()))))
          .toList();
    }

    List<Slot> notches() {
      return slots.stream()
          .map(slot -> new Slot(new Name(slot.name()), slot.across(), slot.up(), slot.every()))
          .toList();
    }

    List<Anchor> anchors() {
      return positions().stream().<Anchor>map(Anchor.At::new).toList();
    }
  }

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    return cases("curved-sweeps");
  }

  @TestFactory
  Stream<DynamicTest> everyWalkedPathCase() throws IOException {
    return cases("walked-paths");
  }

  private Stream<DynamicTest> cases(String fixtures) throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(ROOT.resolve(fixtures))) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the " + fixtures + " fixtures hold no case");
    return cases.stream()
        .map(each -> dynamicTest(each.getFileName().toString(), () -> bounded(each)));
  }

  // A case that never ends, since a defect in the lowering can make a walk of an endless number of
  // steps, is failed with its name instead of being waited for.
  private void bounded(Path directory) {
    assertTimeoutPreemptively(
        LIMIT,
        () -> run(directory),
        "case "
            + directory.getFileName()
            + " did not end within "
            + LIMIT.toSeconds()
            + " seconds");
  }

  private void run(Path directory) throws IOException {
    Sweep sweep = sweep(lines(directory.resolve("sweep.txt")));

    if (Files.exists(directory.resolve("thrown.txt"))) {
      thrown(sweep);
    } else if (Files.exists(directory.resolve("findings.txt"))) {
      refused(sweep, lines(directory.resolve("findings.txt")));
    } else {
      List<String> cells = lines(directory.resolve("cells.txt"));
      assertEquals(unnumbered(cells), unnumbered(laid(sweep, bounds(cells))), "the cells");

      if (Files.exists(directory.resolve("again.txt"))) {
        assertEquals(
            unnumbered(lines(directory.resolve("again.txt"))),
            unnumbered(laid(sweep, bounds(cells))),
            "again");
      }
    }
  }

  // The records refuse corners and radii, whether they are given as a path or as a sweep.
  private static void thrown(Sweep sweep) {
    assertThrows(IllegalArgumentException.class, sweep::path);
    assertThrows(IllegalArgumentException.class, sweep::form);
  }

  // A path that cannot be laid gets the finding, sets no cell, and is refused by the records or by
  // `cells` at an offset.
  private void refused(Sweep sweep, List<String> findings) {
    assertEquals(List.of("AE3003 unfit_path"), findings);

    Lowered made = lower(sweep, new Box(new Position(-8, 0, -8), new Position(8, 8, 8))).get(ROAD);
    Lowered.Unresolved unresolved = assertInstanceOf(Lowered.Unresolved.class, made);
    var finding =
        new Finding.Named(
            Code.LOWERING,
            unresolved.causes().iterator().next(),
            new Place.Position("road.ae", 1, 7),
            ROAD);
    assertEquals("AE3003 unfit_path", finding.code().text() + " " + finding.cause().text());
    assertEquals(Set.of(Cause.UNFIT_PATH), unresolved.causes());

    assertTrue(refusedByRecords(sweep) || refusedAtAnOffset(sweep), "the path is refused");
  }

  private static boolean refusedByRecords(Sweep sweep) {
    try {
      sweep.path();
      return false;
    } catch (IllegalArgumentException unfit) {
      return true;
    }
  }

  private static boolean refusedAtAnOffset(Sweep sweep) {
    var path = sweep.path();
    var acrosses = new TreeSet<Long>();
    acrosses.add(0L);
    sweep.profile().forEach(spec -> acrosses.add(spec.across()));

    for (long across : acrosses) {
      try {
        path.cells(across);
      } catch (IllegalArgumentException unfit) {
        return true;
      }
    }

    return false;
  }

  // The lines of cells.txt that the engine and the API make of the sweep.
  private List<String> laid(Sweep sweep, Box bounds) {
    var path = sweep.path();
    var lines = new ArrayList<String>();
    cellLines(lines, "station ", path.cells(0));

    var acrosses = new TreeSet<Long>();
    sweep.profile().forEach(spec -> acrosses.add(spec.across()));
    acrosses.remove(0L);
    for (long across : acrosses) {
      cellLines(lines, "line " + across + " ", path.cells(across));
    }

    Map<String, Lowered> lowered = lower(sweep, bounds);
    Lowered.Composed road = assertInstanceOf(Lowered.Composed.class, lowered.get(ROAD));
    road.cells()
        .forEach((at, cell) ->
            lines.add(
                "set %d %d %d %s"
                    .formatted(
                        at.x(),
                        at.y(),
                        at.z(),
                        cell.block().substring(cell.block().indexOf(':') + 1))));

    for (Notch slot : sweep.slots()) {
      pointLines(
          lines, slot, assertInstanceOf(Lowered.Composed.class, lowered.get(studName(slot))));
    }

    return lines;
  }

  private static void cellLines(
      List<String> lines,
      String prefix,
      List<org.assemblyengine.extension.api.space.Path.Cell> cells) {
    for (int index = 0; index < cells.size(); index++) {
      var cell = cells.get(index);
      lines.add(
          "%s%d %d %d %d %s"
              .formatted(
                  prefix,
                  index,
                  cell.at().x(),
                  cell.at().y(),
                  cell.at().z(),
                  cell.facing().name().toLowerCase(Locale.ROOT)));
    }
  }

  // The points of a slot: the cells of the part element's stairs, which face the way the point
  // does, since a stamp turns the stairs with it.
  private static void pointLines(List<String> lines, Notch slot, Lowered.Composed studs) {
    studs
        .cells()
        .forEach((at, cell) ->
            lines.add(
                "point %s %d %d %d %s"
                    .formatted(
                        slot.name(), at.x(), at.y(), at.z(), cell.properties().get("facing"))));
  }

  // The lines with the index dropped from each point and the points in cell order, since the
  // part element's cells do not tell which station a point is at.
  private static List<String> unnumbered(List<String> lines) {
    var kept = new ArrayList<String>();
    var points = new TreeSet<String>();

    for (String line : lines) {
      String[] words = line.split(" ", -1);
      if (words[0].equals("point") && words.length == 7) {
        points.add(
            "point %s %s %s %s %s".formatted(words[1], words[3], words[4], words[5], words[6]));
      } else if (words[0].equals("point")) {
        points.add(line);
      } else {
        kept.add(line);
      }
    }

    kept.addAll(points);
    return kept;
  }

  // What each element lowers to, by name: the road, and a part element for each of its slots.
  private static Map<String, Lowered> lower(Sweep sweep, Box bounds) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);

    var road =
        new Registration(
            "road",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of(sweep.form())),
            roles);
    var stud =
        new Registration(
            "stud",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Parts(_ ->
                Map.of(
                    new Position(0, 0, 0),
                    Part.of(BODY, "mark", new BlockState(MARK, Map.of("facing", "east"))))),
            roles);

    var extensions = new TreeMap<String, Site.Extension>();
    extensions.put(ROAD, extension(ROAD, "road", Map.of()));
    for (Notch slot : sweep.slots()) {
      extensions.put(
          studName(slot),
          extension(
              studName(slot),
              "stud",
              Map.of(
                  Lowers.Parts.HOST,
                  new Site.MemberValue.ElementValue(ROAD),
                  Lowers.Parts.SLOT,
                  new Site.MemberValue.SlotValue(slot.name()))));
    }

    var site =
        new Site(
            OVERWORLD,
            bounds,
            List.of(),
            List.copyOf(extensions.values()),
            List.of(),
            List.of(),
            Map.of());
    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element :
        Lowering.lower(
            List.of(road, stud),
            new Lowering.Inputs(
                site, snapshot(bounds), registry(sweep), Map.of(), Map.of(), Map.of()))) {
      lowered.put(element.element().name(), element);
    }

    var studs = new TreeMap<String, Lowered>();
    sweep.slots().forEach(slot -> studs.put(slot.name(), lowered.get(studName(slot))));
    PlannedForms.assertSame(road, registry(sweep), bounds, sweep.form(), lowered.get(ROAD), studs);
    return lowered;
  }

  private static Site.Extension extension(
      String name, String kind, Map<String, Site.MemberValue> members) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, members, Map.of());
  }

  private static String studName(Notch slot) {
    return "stud_" + slot.name();
  }

  private static Part part(String tag, String block) {
    return Part.of(BODY, tag, new BlockState(block, Map.of()));
  }

  private static String blockOf(String tag) {
    return "fixture:" + tag;
  }

  // Every block a case's parts name, as a block with no properties, and the stairs that mark a
  // point, which have a `facing` a stamp turns.
  private static Registry registry(Sweep sweep) {
    var blocks = new TreeMap<String, Registry.Family>();
    var none = new Registry.States(Map.of(), Map.of());
    var names = new TreeSet<String>(List.of(AIR));
    sweep.profile().forEach(spec -> names.add(blockOf(spec.tag())));
    names.forEach(name -> blocks.put(name, RegistryFixtures.family(none)));
    blocks.put(
        MARK,
        RegistryFixtures.family(
            new Registry.States(
                Map.of("facing", List.of("north", "south", "west", "east")),
                Map.of("facing", "north"))));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // The box of the cells a case names, with a margin that holds the cells past a section's ends.
  private static Box bounds(List<String> cells) {
    long[] low = {Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE};
    long[] high = {Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE};

    for (String line : cells) {
      String[] words = line.split(" ", -1);
      int from =
          switch (words[0]) {
            case "set" -> 1;
            case "station" -> 2;
            default -> 3;
          };
      for (int axis = 0; axis < 3; axis++) {
        long value = Long.parseLong(words[from + axis]);
        low[axis] = Math.min(low[axis], value);
        high[axis] = Math.max(high[axis], value);
      }
    }

    return new Box(
        new Position(low[0] - MARGIN, low[1] - MARGIN, low[2] - MARGIN),
        new Position(high[0] + MARGIN, high[1] + MARGIN, high[2] + MARGIN));
  }

  private static StoredSnapshot snapshot(Box bounds) {
    long minY = Math.floorDiv(bounds.min().y(), CHUNK) * CHUNK;
    long height = (Math.floorDiv(bounds.max().y() - minY, CHUNK) + 1) * CHUNK;
    int cx = Math.toIntExact(Math.floorDiv(bounds.min().x(), CHUNK));
    int cz = Math.toIntExact(Math.floorDiv(bounds.min().z(), CHUNK));
    int countX = Math.toIntExact(Math.floorDiv(bounds.max().x(), CHUNK)) - cx + 1;
    int countZ = Math.toIntExact(Math.floorDiv(bounds.max().z(), CHUNK)) - cz + 1;

    var chunks = new ArrayList<SnapshotChunk>();
    for (int z = cz; z < cz + countZ; z++) {
      for (int x = cx; x < cx + countX; x++) {
        chunks.add(
            new SnapshotChunk.Ok(
                new ChunkPos(x, z),
                List.of(new Content.Plain(AIR, Map.<String, String>of())),
                List.of(new SnapshotChunk.Run(0, (long) CHUNK * CHUNK * height))));
      }
    }

    return new StoredSnapshot(
        OVERWORLD, 0, minY, height, new Snapshot.Area(cx, cz, countX, countZ), chunks);
  }

  private static List<String> lines(Path file) throws IOException {
    return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
        .filter(line -> !line.isBlank())
        .toList();
  }

  // The sweep a case's `sweep.txt` gives.
  private static Sweep sweep(List<String> lines) {
    var corners = new ArrayList<Corner>();
    var profile = new ArrayList<Spec>();
    var slots = new ArrayList<Notch>();
    Named named = Named.NONE;

    for (String line : lines) {
      String[] words = line.split(" ", -1);
      switch (words[0]) {
        case "walked" -> named = Named.WALKED;
        case "segmented" -> named = Named.SEGMENTED;
        case "corner" ->
            corners.add(
                new Corner(
                    new Position(
                        Long.parseLong(words[1]),
                        Long.parseLong(words[2]),
                        Long.parseLong(words[3])),
                    Long.parseLong(words[4])));
        case "section" ->
            profile.add(new Spec(Long.parseLong(words[1]), Long.parseLong(words[2]), words[3]));
        case "slot" ->
            slots.add(
                new Notch(
                    words[1],
                    Long.parseLong(words[2]),
                    Long.parseLong(words[3]),
                    Long.parseLong(words[4])));
        default -> throw new AssertionError("a line of sweep.txt that means nothing: " + line);
      }
    }

    return new Sweep(named, corners, profile, slots);
  }
}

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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.space.Boxes;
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

/// Runs every case under `engine/conformance/fixtures/varying-profiles` through the extension API
/// and the real lowerer. A case gives a sweep's corners, its laying, its fixed profile or its keys,
/// its slots and its braces, and the site's bounds when they matter.
///
/// For a sweep that is laid it compares the cells the sweep sets, each with its part and, for a
/// brace's cell, the way it faces, and the points of its slots with the case's lines. It compares
/// the stations with the cells `Path.cells` gives for 0, holds each place to a cell the sweep sets
/// on the line of its section's offset at its top, and each brace instance to two ends the sweep
/// sets, with the slope band and the facing those ends give. For a sweep that is refused it expects
/// the case's findings and no cell, and for a record that refuses its arguments, the exception.
///
/// The sweep is lowered by an element of a kind whose lowerer returns it, with each part a block
/// named for it, and the points of each slot are read from the stamps of a part element bound to
/// it, as in the curved sweeps conformance test. A solver's lowering of the same sweep has to
/// answer as the plan does. The cases are found by listing the directory, so a new case runs
/// without a change here and an empty directory fails.
class VaryingProfilesConformanceTest {
  private static final Path ROOT = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String COMPONENT = "fixture.profiles";
  private static final String AIR = "minecraft:air";
  private static final String ROAD = "road";
  private static final String MARK = "minecraft:oak_stairs";
  private static final String FACING = "facing";
  private static final int MARGIN = 3;
  private static final Box WIDE = new Box(new Position(-32, 32, -32), new Position(32, 96, 32));
  private static final Duration LIMIT = Duration.ofMinutes(2);
  private static final int CHUNK = 16;
  private static final Role BODY =
      new Role(new RoleName("profiles:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final List<String> BANDS = List.of("flat", "gentle", "diagonal", "steep");

  /// A case's sweep, as its lines give it, with the parts of its braces and those no rule turns.
  private record Case(
      Form.Sweep sweep,
      Optional<Box> bounds,
      List<Position> corners,
      List<Long> radii,
      List<String> braceParts,
      List<String> unturned) {
    org.assemblyengine.extension.api.space.Path path() {
      return new org.assemblyengine.extension.api.space.Path(corners, radii, sweep.laying());
    }
  }

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(ROOT.resolve("varying-profiles"))) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the varying profiles fixtures hold no case");
    return cases.stream()
        .map(each -> dynamicTest(each.getFileName().toString(), () -> bounded(each)));
  }

  // A case that never ends, since a defect in the lowering can make a walk of an endless number of
  // steps, is failed with its name instead of being waited for.
  private void bounded(Path directory) {
    assertTimeoutPreemptively(
        LIMIT,
        () -> run(directory),
        "case " + directory.getFileName() + " did not end within " + LIMIT.toSeconds() + "s");
  }

  // The sweep cases of the band and the sloped join fixtures are written as these are, and run here
  // too.
  void run(Path directory) throws IOException {
    List<String> sweep = lines(directory.resolve("sweep.txt"));
    if (Files.exists(directory.resolve("thrown.txt"))) {
      assertEquals(
          List.of("java.lang.IllegalArgumentException"), lines(directory.resolve("thrown.txt")));
      assertThrows(IllegalArgumentException.class, () -> parse(sweep));
      return;
    }

    Case given = parse(sweep);
    if (Files.exists(directory.resolve("findings.txt"))) {
      refused(given, lines(directory.resolve("findings.txt")));
      return;
    }

    List<String> cells = lines(directory.resolve("cells.txt"));
    Map<String, Lowered> lowered = lower(given, given.bounds().orElseGet(() -> bounds(cells)));
    Lowered.Composed road = assertInstanceOf(Lowered.Composed.class, lowered.get(ROAD));
    assertFalse(road.outside(), "the sweep reaches outside the bounds");

    assertEquals(kept(cells, "station"), stations(given), "the stations");
    assertEquals(kept(cells, "set"), sets(road), "the cells");
    assertEquals(points(kept(cells, "point")), points(pointLines(given, lowered)), "the points");
    kept(cells, "place").forEach(line -> place(given, road, line));
    List<String> stations = stations(given);
    kept(cells, "brace").forEach(line -> brace(road, stations, line));
    kept(cells, "brace").stream()
        .filter(line -> given.sweep().braces().get(index(line)).joints().isPresent())
        .forEach(line -> closed(road, line));
    if (Files.exists(directory.resolve("seams.txt"))) {
      assertEquals(lines(directory.resolve("seams.txt")), seams(road), "the seams");
    }
  }

  // The seam cells inside the bounds, by y, then z, then x, and `outside` when one lies outside.
  private static List<String> seams(Lowered.Composed road) {
    var lines = new ArrayList<String>();
    road.seams().stream()
        .sorted(
            Comparator.comparingLong(Position::y)
                .thenComparingLong(Position::z)
                .thenComparingLong(Position::x))
        .forEach(at -> lines.add("seam %d %d %d".formatted(at.x(), at.y(), at.z())));
    if (road.seamOutside()) {
      lines.add("outside");
    }
    return lines;
  }

  // A sweep refused with causes of `AE3003` sets no cell; one with a cell outside the bounds gets
  // `outside_bounds`, as does each part element bound to a slot whose points reach outside.
  private void refused(Case given, List<String> findings) {
    Map<String, Lowered> lowered = lower(given, given.bounds().orElse(WIDE));
    Lowered road = lowered.get(ROAD);
    if (findings.getFirst().startsWith(Code.LOWERING.text())) {
      Lowered.Unresolved unresolved = assertInstanceOf(Lowered.Unresolved.class, road);
      var expected = new ArrayList<String>();
      unresolved.causes().forEach(cause -> expected.add(Code.LOWERING.text() + " " + cause.text()));
      assertEquals(findings, expected);
      return;
    }

    var outside = new ArrayList<String>();
    Lowered.Composed composed = assertInstanceOf(Lowered.Composed.class, road);
    if (composed.outside()) {
      outside.add("AE5001 outside_bounds");
      assertTrue(composed.cells().isEmpty(), "a sweep outside the bounds sets no cell");
    }
    for (Slot slot : given.sweep().slots()) {
      Lowered stud = lowered.get(studName(slot));
      if (stud instanceof Lowered.Composed studs && studs.outside()) {
        outside.add("AE5001 outside_bounds slot " + slot.name().text());
      }
    }
    assertEquals(findings, outside);
  }

  // A place is a cell the sweep sets, on the line of its section's offset at the station, at the
  // section's top.
  private static void place(Case given, Lowered.Composed road, String line) {
    String[] words = line.split(" ", -1);
    long across = Long.parseLong(words[3]);
    long toUp = Long.parseLong(words[5]);
    var at =
        new Position(Long.parseLong(words[8]), Long.parseLong(words[9]), Long.parseLong(words[10]));
    assertTrue(road.cells().containsKey(at), "the sweep sets the place " + line);

    var base = new Position(at.x(), at.y() - toUp, at.z());
    assertTrue(
        given.path().cells(across).stream().anyMatch(cell -> cell.at().equals(base)),
        "the place is on the line of its offset: " + line);
  }

  // A brace instance's ends are cells the sweep sets, and its band and facing are those its ends
  // give.
  private static void brace(Lowered.Composed road, List<String> stations, String line) {
    String[] words = line.split(" ", -1);
    var from =
        new Position(Long.parseLong(words[5]), Long.parseLong(words[6]), Long.parseLong(words[7]));
    var to =
        new Position(Long.parseLong(words[8]), Long.parseLong(words[9]), Long.parseLong(words[10]));
    assertTrue(road.cells().containsKey(from), "the sweep sets the brace's start " + line);
    assertTrue(road.cells().containsKey(to), "the sweep sets the brace's end " + line);

    long dx = to.x() - from.x();
    long dy = to.y() - from.y();
    long dz = to.z() - from.z();
    long rise = Math.abs(dy);
    long run = Math.max(Math.abs(dx), Math.abs(dz));
    String band =
        rise == 0 ? "flat" : 2 * rise < run ? "gentle" : rise <= 2 * run ? "diagonal" : "steep";
    assertEquals(band, words[3], "the band of " + line);

    String station = stations.get(Integer.parseInt(words[2])).split(" ", -1)[5];
    long cx = dx * Long.signum(dy);
    long cz = dz * Long.signum(dy);
    String facing =
        dy == 0 || (cx == 0 && cz == 0)
            ? station
            : Math.abs(cx) >= Math.abs(cz)
                ? (cx >= 0 ? "east" : "west")
                : (cz > 0 ? "south" : "north");
    assertEquals(facing, words[4], "the facing of " + line);
  }

  private static int index(String brace) {
    return Integer.parseInt(brace.split(" ", -1)[1]);
  }

  // One end of an instance with joints is reached from the other through faces, over cells the
  // sweep sets inside the box of the two.
  private static void closed(Lowered.Composed road, String line) {
    String[] words = line.split(" ", -1);
    var from = new Position(number(words, 5), number(words, 6), number(words, 7));
    var to = new Position(number(words, 8), number(words, 9), number(words, 10));
    var box =
        new Box(
            new Position(
                Math.min(from.x(), to.x()), Math.min(from.y(), to.y()), Math.min(from.z(), to.z())),
            new Position(
                Math.max(from.x(), to.x()),
                Math.max(from.y(), to.y()),
                Math.max(from.z(), to.z())));

    var reached = new HashSet<Position>(List.of(from));
    var frontier = new ArrayDeque<Position>(List.of(from));
    while (!frontier.isEmpty()) {
      Position at = frontier.remove();
      Stream.of(
              new Position(at.x() - 1, at.y(), at.z()),
              new Position(at.x() + 1, at.y(), at.z()),
              new Position(at.x(), at.y() - 1, at.z()),
              new Position(at.x(), at.y() + 1, at.z()),
              new Position(at.x(), at.y(), at.z() - 1),
              new Position(at.x(), at.y(), at.z() + 1))
          .filter(next -> Boxes.contains(box, new Box(next, next)))
          .filter(next -> road.cells().containsKey(next))
          .filter(reached::add)
          .forEach(frontier::add);
    }
    assertTrue(reached.contains(to), "the joints close " + line);
  }

  private static List<String> stations(Case given) {
    var lines = new ArrayList<String>();
    var cells = given.path().cells(0);
    for (int index = 0; index < cells.size(); index++) {
      var cell = cells.get(index);
      lines.add(
          "station %d %d %d %d %s"
              .formatted(
                  index,
                  cell.at().x(),
                  cell.at().y(),
                  cell.at().z(),
                  cell.facing().name().toLowerCase(Locale.ROOT)));
    }
    return lines;
  }

  // The cells the sweep sets, each with its part and, for a part that faces, the way it does.
  private static List<String> sets(Lowered.Composed road) {
    var lines = new ArrayList<String>();
    road.cells()
        .forEach((at, cell) -> {
          String part = partOf(cell.block());
          String facing = cell.properties().get(FACING);
          lines.add(
              "set %d %d %d %s%s"
                  .formatted(at.x(), at.y(), at.z(), part, facing == null ? "" : " " + facing));
        });
    return lines;
  }

  // The points of each slot, from the stairs of its part element, which face the way the point
  // does.
  private static List<String> pointLines(Case given, Map<String, Lowered> lowered) {
    var lines = new ArrayList<String>();
    for (Slot slot : given.sweep().slots()) {
      Lowered.Composed studs =
          assertInstanceOf(Lowered.Composed.class, lowered.get(studName(slot)));
      studs
          .cells()
          .forEach((at, cell) ->
              lines.add(
                  "point %s %d %d %d %s"
                      .formatted(
                          slot.name().text(),
                          at.x(),
                          at.y(),
                          at.z(),
                          cell.properties().get(FACING))));
    }
    return lines;
  }

  // The points with the index dropped, in order, since the part element's cells do not tell which
  // station a point is at. Where two points of a slot share a cell, the part element's stamp of the
  // later one sets it, as of two equal parts the later stamp's does, so the later point is kept.
  private static List<String> points(List<String> lines) {
    var points = new TreeMap<String, String>();
    for (String line : lines) {
      String[] words = line.split(" ", -1);
      int from = words.length == 7 ? 3 : 2;
      String cell =
          "point %s %s %s %s".formatted(words[1], words[from], words[from + 1], words[from + 2]);
      points.put(cell, cell + " " + words[from + 3]);
    }
    return List.copyOf(points.values());
  }

  private static List<String> kept(List<String> lines, String word) {
    return lines.stream().filter(line -> line.startsWith(word + " ")).toList();
  }

  // What each element lowers to, by name: the road, and a part element for each of its slots.
  private static Map<String, Lowered> lower(Case given, Box bounds) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);

    var road =
        new Registration(
            "road",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of(given.sweep())),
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
                    Part.of(BODY, "mark", new BlockState(MARK, Map.of(FACING, "east"))))),
            roles);

    var extensions = new TreeMap<String, Site.Extension>();
    extensions.put(ROAD, extension(ROAD, "road", Map.of()));
    for (Slot slot : given.sweep().slots()) {
      extensions.put(
          studName(slot),
          extension(
              studName(slot),
              "stud",
              Map.of(
                  Lowers.Parts.HOST,
                  new Site.MemberValue.ElementValue(ROAD),
                  Lowers.Parts.SLOT,
                  new Site.MemberValue.SlotValue(slot.name().text()))));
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
                site, snapshot(bounds), registry(given), Map.of(), Map.of(), Map.of()))) {
      lowered.put(element.element().name(), element);
    }

    var studs = new TreeMap<String, Lowered>();
    given
        .sweep()
        .slots()
        .forEach(slot -> studs.put(slot.name().text(), lowered.get(studName(slot))));
    PlannedForms.assertSame(road, registry(given), bounds, given.sweep(), lowered.get(ROAD), studs);
    return lowered;
  }

  private static Site.Extension extension(
      String name, String kind, Map<String, Site.MemberValue> members) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, members, Map.of());
  }

  private static String studName(Slot slot) {
    return "stud_" + slot.name().text();
  }

  // A part of a case is a tag with a variant after `+`, or none; its block names both, apart from
  // the part `air`.
  private static Part part(String name, Map<String, String> properties) {
    String tag = name.contains("+") ? name.substring(0, name.indexOf('+')) : name;
    return Part.of(BODY, tag, new BlockState(blockOf(name), properties));
  }

  private static String blockOf(String part) {
    return part.equals("air") ? AIR : "fixture:" + part.replace("+", "__");
  }

  private static String partOf(String block) {
    return block.substring(block.indexOf(':') + 1).replace("__", "+");
  }

  // Every block a case's sections name, with no properties; each brace part's, with a `facing`
  // that a rule turns, or one of north and east alone for a part no rule turns; and the stairs
  // that mark a point.
  private static Registry registry(Case given) {
    var blocks = new TreeMap<String, Registry.Family>();
    var none = new Registry.States(Map.of(), Map.of());
    var names = new TreeSet<String>(List.of(AIR));
    given.sweep().profile().forEach(section -> names.add(section.part().content().block()));
    given.sweep().keys().stream()
        .flatMap(key -> key.sections().stream())
        .forEach(section -> names.add(section.part().content().block()));
    names.forEach(name -> blocks.put(name, RegistryFixtures.family(none)));

    for (String part : given.braceParts()) {
      List<String> values =
          given.unturned().contains(part)
              ? List.of("north", "east")
              : List.of("north", "south", "west", "east");
      blocks.put(
          blockOf(part),
          RegistryFixtures.family(
              new Registry.States(Map.of(FACING, values), Map.of(FACING, "east"))));
    }
    blocks.put(
        MARK,
        RegistryFixtures.family(
            new Registry.States(
                Map.of(FACING, List.of("north", "south", "west", "east")),
                Map.of(FACING, "north"))));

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
            case "point" -> 3;
            default -> -1;
          };
      if (from < 0) {
        continue;
      }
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

  // The case a `sweep.txt` gives, made with the records, which may refuse it.
  private static Case parse(List<String> lines) {
    Optional<org.assemblyengine.extension.api.space.Path.Laying> laying = Optional.empty();
    Optional<Box> bounds = Optional.empty();
    var corners = new ArrayList<Position>();
    var radii = new ArrayList<Long>();
    var profile = new ArrayList<Section>();

    // The sections of each key, in the order of its lines, and the keys once their places are read.
    var keys = new ArrayList<Key>();
    var keyed = new ArrayList<List<Section>>();
    var slots = new ArrayList<Slot>();
    var braces = new ArrayList<Brace>();
    var braceParts = new ArrayList<String>();
    var unturned = new ArrayList<String>();

    for (String line : lines) {
      String[] words = line.split(" ", -1);
      switch (words[0]) {
        case "walked" ->
            laying = Optional.of(org.assemblyengine.extension.api.space.Path.Laying.WALKED);
        case "segmented" ->
            laying = Optional.of(org.assemblyengine.extension.api.space.Path.Laying.SEGMENTED);
        case "bounds" ->
            bounds =
                Optional.of(
                    new Box(
                        new Position(number(words, 1), number(words, 2), number(words, 3)),
                        new Position(number(words, 4), number(words, 5), number(words, 6))));
        case "corner" -> {
          corners.add(new Position(number(words, 1), number(words, 2), number(words, 3)));
          radii.add(number(words, 4));
        }
        case "section" -> {
          Section section =
              new Section(
                  number(words, 1),
                  number(words, 2),
                  number(words, 3),
                  part(words[4], Map.of()),
                  words.length > 5 ? Optional.of(new Name(words[5])) : Optional.empty());
          (keyed.isEmpty() ? profile : keyed.getLast()).add(section);
        }
        case "key" -> keyed.add(new ArrayList<>());
        case "slot" ->
            slots.add(
                new Slot(
                    new Name(words[1]),
                    number(words, 2),
                    number(words, 3),
                    number(words, 4),
                    words.length > 5 ? Optional.of(new Name(words[5])) : Optional.empty()));
        case "brace" -> braces.add(brace(words, braceParts));
        case "joints" -> braces.add(joined(braces.removeLast(), bands(words, 1, braceParts)));
        case "unturned" -> unturned.add(words[1]);
        default -> throw new AssertionError("a line of sweep.txt that means nothing: " + line);
      }
    }

    int index = 0;
    for (String line : lines) {
      String[] words = line.split(" ", -1);
      if (words[0].equals("key")) {
        keys.add(new Key(place(words), keyed.get(index++)));
      }
    }

    var laid =
        laying.orElse(
            radii.stream().anyMatch(radius -> radius > 0)
                ? org.assemblyengine.extension.api.space.Path.Laying.WALKED
                : org.assemblyengine.extension.api.space.Path.Laying.SEGMENTED);
    List<Anchor> anchors = corners.stream().<Anchor>map(Anchor.At::new).toList();
    var sweep = new Form.Sweep(anchors, radii, laid, profile, slots, keys, braces);
    return new Case(sweep, bounds, corners, radii, braceParts, unturned);
  }

  private static org.assemblyengine.extension.api.lowering.Place place(String[] words) {
    if (words[1].equals("station")) {
      return new org.assemblyengine.extension.api.lowering.Place.Station(number(words, 2));
    }

    String[] fraction = words[2].split("/", -1);
    return new org.assemblyengine.extension.api.lowering.Place.Fraction(
        new Rational(Long.parseLong(fraction[0]), Long.parseLong(fraction[1])));
  }

  // A brace line: its ends, its step, every and start, and the parts of its bands.
  private static Brace brace(String[] words, List<String> braceParts) {
    return new Brace(
        new Brace.End(new Name(words[1]), number(words, 2), number(words, 3)),
        new Brace.End(new Name(words[4]), number(words, 5), number(words, 6)),
        number(words, 7),
        number(words, 8),
        number(words, 9),
        bands(words, 10, braceParts));
  }

  private static Brace joined(Brace brace, Brace.Parts joints) {
    return new Brace(
        brace.from(),
        brace.to(),
        brace.step(),
        brace.every(),
        brace.start(),
        brace.parts(),
        Optional.of(joints));
  }

  // The parts of the four bands, from the word of an index on, each a block whose `facing` is east.
  private static Brace.Parts bands(String[] words, int first, List<String> braceParts) {
    var parts = new ArrayList<Part>();
    for (int band = 0; band < BANDS.size(); band++) {
      String name = words[first + band];
      braceParts.add(name);
      parts.add(part(name, Map.of(FACING, "east")));
    }
    return new Brace.Parts(parts.get(0), parts.get(1), parts.get(2), parts.get(3));
  }

  private static long number(String[] words, int index) {
    return Long.parseLong(words[index]);
  }
}

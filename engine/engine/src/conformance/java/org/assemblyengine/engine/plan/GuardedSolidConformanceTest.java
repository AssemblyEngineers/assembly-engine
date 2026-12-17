package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Replays each guarded fill fixture through the extension API and the real lowerer and planner.
class GuardedSolidConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "guarded-solid");
  private static final String WORLD = "minecraft:overworld";
  private static final String COMPONENT = "fixture.guard";
  private static final String FILL = "fill";
  private static final Place.Position AT = new Place.Position("fill.ae", 1, 6);
  private static final String PEER = "peer";
  private static final String OBSERVER = "observer";
  private static final Name ON = new Name("on");
  private static final int CHUNK = 16;
  private static final int MIN_Y = -CHUNK;
  private static final int HEIGHT = 2 * CHUNK;
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (var entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }
    assertFalse(cases.isEmpty(), "the guarded solid fixtures hold no case");

    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  @Test
  void anIndependentInvalidTerminalTakesPrecedenceOverUnknownGuardContent() {
    Replay replay =
        plan(
            new Row(List.of("minecraft:stone", "minecraft:air", "?")),
            List.of("guard 1 2 body fill a minecraft:dirt minecraft:air", "terminal 0 WEST"));

    assertEquals(List.of(), replay.plan().cells());
    assertEquals(
        List.of("AE3003 terminal_outside fill"),
        replay.plan().findings().stream().map(GuardedSolidConformanceTest::finding).toList());
  }

  /// Replays the constructor vector or compares a real plan with all expected writes and findings.
  private static void run(Path directory) throws IOException {
    List<String> rows = Files.readAllLines(directory.resolve("case.txt"), StandardCharsets.UTF_8);
    if (rows.get(1).startsWith("api ")) {
      constructor(List.of(rows.get(1).split(" ")));
      return;
    }

    List<String> snapshot = List.of(rows.get(1).split(" "));
    var row = new Row(snapshot.subList(1, snapshot.size()));
    Replay replay = plan(row, rows.subList(2, rows.size()));
    CellPlanner.Planned plan = replay.plan();
    List<String> writes = rows.stream().filter(line -> line.startsWith("write ")).toList();
    assertEquals(writes, plan.cells().stream().map(cell -> write(row, cell)).toList());
    assertEquals(rows.stream().filter(line -> line.startsWith("seam ")).toList(), replay.seams());
    assertEquals(rows.stream().filter(line -> line.startsWith("facet ")).toList(), replay.facet());
    assertEquals(List.of(), plan.confirms());
    assertEquals(List.of(), plan.conflicts());

    Path findings = directory.resolve("findings.txt");
    List<String> expected =
        Files.exists(findings) ? Files.readAllLines(findings, StandardCharsets.UTF_8) : List.of();
    assertEquals(
        expected, plan.findings().stream().map(GuardedSolidConformanceTest::finding).toList());
  }

  /// Reports the stored state and the exact plan owner, including its role.
  private static String write(Row row, WriteCell cell) {
    assertEquals(List.of(), cell.coOwners());
    String owner = cell.owner().map(GuardedSolidConformanceTest::owner).orElse("- -");
    return "write "
        + (cell.at().x() - row.origin())
        + " "
        + shown(cell.from())
        + " "
        + shown(cell.to())
        + " "
        + owner;
  }

  private static String owner(PlanCell.Owner owner) {
    return owner.element() + " " + owner.role().name();
  }

  /// Checks the entire finding projection and the warning's nonblocking shape.
  private static String finding(Finding value) {
    var named = assertInstanceOf(Finding.Named.class, value);
    String line = named.code().text() + " " + named.cause().text() + " " + named.name();
    if (named.code() == Code.PLAN_FILL_SKIPPED) {
      assertEquals(FindingCells.NONE, named.cells());
      assertEquals(true, named.code().warning());
      assertFalse(named.code().downgradable());
      var place = assertInstanceOf(Place.Position.class, named.place());
      return line + " " + place.path() + ":" + place.line() + ":" + place.column() + " -";
    }
    return line;
  }

  /// Exercises constructor refusals and checks that the allowed blocks remain independent.
  private static void constructor(List<String> words) {
    Box box = box(0, 0);
    Part part =
        Part.of(role(FILL, SpatialClass.BODY), "a", new BlockState(STONE.block(), Map.of()));
    List<String> args = words.subList(2, words.size());
    if (words.get(1).equals("copy")) {
      var mutable = new ArrayList<>(args);
      var guard = new Form.GuardedSolid(box, part, mutable);
      mutable.clear();

      assertEquals(args, guard.over());
      assertThrows(UnsupportedOperationException.class, () -> guard.over().add(AIR.block()));
      return;
    }

    List<String> over = List.of(AIR.block());
    for (String arg : args) {
      switch (arg) {
        case "box" ->
            assertThrows(NullPointerException.class, () -> new Form.GuardedSolid(null, part, over));
        case "part" ->
            assertThrows(NullPointerException.class, () -> new Form.GuardedSolid(box, null, over));
        case "list" ->
            assertThrows(NullPointerException.class, () -> new Form.GuardedSolid(box, part, null));
        case "member" -> {
          List<String> withNull = Arrays.asList(AIR.block(), null);
          assertThrows(
              NullPointerException.class, () -> new Form.GuardedSolid(box, part, withNull));
        }
        default -> throw new IllegalArgumentException("unknown null argument " + arg);
      }
    }
  }

  /// The plan and the observations taken from real lowering, before plan cells are written.
  private record Replay(CellPlanner.Planned plan, List<String> seams, List<String> facet) {}

  /// Runs the case's form order and role ownership against a captured chunk and its registry.
  private static Replay plan(Row row, List<String> lines) {
    var roles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    var blocks = new TreeMap<String, Registry.Family>(CodePointOrder.INSTANCE);
    row.states().stream()
        .filter(state -> !state.equals("?"))
        .map(GuardedSolidConformanceTest::content)
        .forEach(state -> blocks.put(state.block(), family(state)));
    blocks.putIfAbsent(AIR.block(), family(AIR));
    blocks.putIfAbsent(STONE.block(), family(STONE));

    Map<String, Set<String>> owns = Map.of();
    Place.Position source = AT;
    Optional<RoleName> read = Optional.empty();
    Conditions conditions = Conditions.NONE;
    var forms = new ArrayList<Form>();
    var peers = new ArrayList<Site.Element>();
    for (String line : lines) {
      List<String> words = List.of(line.split(" "));
      switch (words.getFirst()) {
        case "owns" ->
            owns =
                Map.of(
                    FILL,
                    words.subList(1, words.size()).stream()
                        .map(GuardedSolidConformanceTest::roleName)
                        .collect(Collectors.toUnmodifiableSet()));
        case "write", "seam", "facet" -> {}
        case "check-seam" -> conditions = airSeam();
        case "terminal" -> {
          var at = new Position(row.origin() + Integer.parseInt(words.get(1)), 0, 0);
          forms.add(new Form.Terminal(at, Side.valueOf(words.get(2))));
        }
        case "source" ->
            source =
                new Place.Position(
                    words.get(1), Integer.parseInt(words.get(2)), Integer.parseInt(words.get(3)));
        case "peer" -> peers.add(peer(row, words, blocks));
        case "read-facet" -> read = Optional.of(new RoleName(roleName(words.get(1))));
        default -> forms.add(form(words, row.origin(), roles, blocks));
      }
    }

    var facet = new ArrayList<String>();
    var extensions = new ArrayList<Site.Extension>();
    extensions.add(new Site.Extension(FILL, source, COMPONENT, FILL, Map.of(), Map.of()));
    var registrations = new ArrayList<Registration>();
    registrations.add(
        new Registration(
            FILL, COMPONENT, List.of(), List.of(), List.of(), new Lowers.Forms(_ -> forms), roles));
    if (read.isPresent()) {
      var on = Map.<String, Site.MemberValue>of(ON.text(), new Site.MemberValue.ElementValue(FILL));
      var observerPlace = new Place.Position("observer.ae", 1, 10);
      extensions.add(
          new Site.Extension(OBSERVER, observerPlace, COMPONENT, OBSERVER, on, Map.of()));
      registrations.add(observer(row, read.orElseThrow(), facet));
    }

    Box bounds =
        new Box(
            new Position(row.origin(), -1, 0),
            new Position(row.origin() + row.states().size() - 1, 0, 0));
    var site = new Site(WORLD, bounds, peers, extensions, List.of(), List.of(), owns);
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    StoredSnapshot snapshot = row.snapshot();
    var inputs = new Lowering.Inputs(site, snapshot, registry, Map.of(), Map.of(), Map.of());
    List<Lowered> lowered = Lowering.lower(registrations, inputs);

    CellPlanner.Planned plan =
        CellPlanner.plan(
            new CellPlanner.SiteInput(site, lowered),
            new CellPlanner.Stored(snapshot, registry),
            FamilyDeclarations.NONE,
            new CellPlanner.Declared(conditions, Rules.NONE, Reports.NONE));
    return new Replay(plan, planSeams(row, forms, lowered, plan), facet);
  }

  /// A guarded seam probe accepts air, but still refuses a seam outside the site.
  private static Conditions airSeam() {
    var blocks = new TreeSet<>(Set.of(AIR.block()));
    var seam = new Conditions.Seam(COMPONENT, FILL, new TreeSet<>(), blocks);
    return new Conditions(List.of(seam), List.of());
  }

  /// Projects only seams available to the planner, including its outside-bounds marker.
  private static List<String> planSeams(
      Row row, List<Form> forms, List<Lowered> lowered, CellPlanner.Planned plan) {
    boolean held =
        plan.findings().stream()
            .anyMatch(value ->
                value instanceof Finding.Named named
                    && named.code() == Code.PLAN_CELLS
                    && named.name().equals(FILL));
    Optional<Lowered.Composed> fill =
        Lowered.composed(lowered).stream()
            .filter(element -> element.element().name().equals(FILL))
            .findFirst();
    if (held || fill.isEmpty()) {
      return List.of();
    }

    var offsets = new TreeSet<Long>();
    Lowered.Composed candidate = fill.orElseThrow();
    candidate.seams().forEach(cell -> offsets.add(cell.x() - row.origin()));
    if (candidate.seamOutside()) {
      offsets.add(outsideSeam(row, forms, candidate));
    }
    return offsets.stream().map(x -> "seam " + x).toList();
  }

  /// Recovers the single fixture offset represented by the planner's outside-seam marker.
  private static long outsideSeam(Row row, List<Form> forms, Lowered.Composed fill) {
    List<Long> outside =
        forms.stream()
            .filter(Form.Terminal.class::isInstance)
            .map(Form.Terminal.class::cast)
            .filter(terminal -> fill.cells().containsKey(terminal.at()))
            .map(terminal ->
                terminal.at().x() - row.origin() + (terminal.facing() == Side.EAST ? 1 : -1))
            .filter(offset -> offset < 0 || offset >= row.states().size())
            .distinct()
            .toList();

    assertEquals(1, outside.size(), "the outside-seam fixture pins one offset");
    return outside.getFirst();
  }

  /// Registers the lowerer that observes a publisher's candidate cells after the publisher lowers.
  private static Registration observer(Row row, RoleName role, List<String> observed) {
    var members = List.of(new Member(ON, Member.Type.ELEMENT));
    var reads = List.<Read>of(new Read.OfFacet(ON, role));
    var lower =
        new Lowers.Forms(element -> {
          Facet facet = element.facet(ON, role);
          for (int offset = 0; offset < row.states().size(); offset++) {
            var cell = new Position(row.origin() + offset, 0, 0);
            if (facet.sets(cell)) {
              observed.add("facet " + offset + " " + facet.content(cell).block());
            }
          }
          return List.of();
        });
    return new Registration(
        OBSERVER,
        COMPONENT,
        members,
        List.of(),
        reads,
        lower,
        new TreeMap<>(CodePointOrder.INSTANCE));
  }

  /// Builds the independent cells element whose structure can outrank the extension's earth.
  private static Site.Element peer(
      Row row, List<String> words, Map<String, Registry.Family> blocks) {
    Content state = content(words.get(3));
    blocks.putIfAbsent(state.block(), family(state));
    Box box =
        box(
            row.origin() + Integer.parseInt(words.get(1)),
            row.origin() + Integer.parseInt(words.get(2)));
    return new Site.Element(PEER, new Place.Position("peer.ae", 1, 7), box, state.block(), false);
  }

  /// Builds one API form with the part and snapshot allowlist named in the fixture.
  private static Form form(
      List<String> words,
      int origin,
      Map<String, Role> roles,
      Map<String, Registry.Family> blocks) {
    Box box = box(origin + Integer.parseInt(words.get(1)), origin + Integer.parseInt(words.get(2)));
    if (words.getFirst().equals("clear")) {
      return new Form.Clear(box);
    }

    SpatialClass type = SpatialClass.valueOf(words.get(3).toUpperCase(Locale.ROOT));
    Role role = role(words.get(4), type);
    roles.put(role.name().text(), role);
    Content state = content(words.get(6));
    blocks.putIfAbsent(state.block(), family(state));
    var block = new BlockState(state.block(), state.properties());
    Part part =
        type == SpatialClass.EARTH
            ? Part.earth(role, words.get(5), block, Firmness.FIRM)
            : Part.of(role, words.get(5), block);

    return words.getFirst().equals("guard")
        ? new Form.GuardedSolid(box, part, words.subList(7, words.size()))
        : new Form.Solid(box, part);
  }

  private static Role role(String name, SpatialClass type) {
    return new Role(new RoleName(roleName(name)), type, Scope.UNSCOPED);
  }

  private static String roleName(String name) {
    return "guard:" + name;
  }

  private static Box box(long low, long high) {
    return new Box(new Position(low, 0, 0), new Position(high, 0, 0));
  }

  private static Registry.Family family(Content state) {
    Registry.States states =
        switch (state.block()) {
          case "minecraft:grass_block" ->
              new Registry.States(
                  Map.of("snowy", List.of("false", "true")), Map.of("snowy", "false"));
          case "minecraft:water" ->
              new Registry.States(Map.of("level", List.of("0", "4")), Map.of("level", "0"));
          default -> new Registry.States(Map.of(), Map.of());
        };
    return RegistryFixtures.family(states);
  }

  private static Content content(String text) {
    int properties = text.indexOf('[');
    if (properties < 0) {
      return new Content.Plain(text, Map.of());
    }

    int separator = text.indexOf('=', properties);
    String key = text.substring(properties + 1, separator);
    String value = text.substring(separator + 1, text.length() - 1);
    return new Content.Plain(text.substring(0, properties), Map.of(key, value));
  }

  private static String shown(Content state) {
    return state.block()
        + state.properties().entrySet().stream()
            .map(property -> "[" + property.getKey() + "=" + property.getValue() + "]")
            .collect(Collectors.joining());
  }

  /// One row of the stored snapshot, placed at a chunk boundary when it ends in uncaptured cells.
  private record Row(List<String> states) {
    int origin() {
      int missing = states.indexOf("?");
      return missing < 0 ? 0 : CHUNK - missing;
    }

    /// Builds the full captured chunk with a support layer immediately beneath the fixture's row.
    StoredSnapshot snapshot() {
      var contents = new ArrayList<Content>();
      for (int y = MIN_Y; y < MIN_Y + HEIGHT; y++) {
        for (int z = 0; z < CHUNK; z++) {
          for (int x = 0; x < CHUNK; x++) {
            contents.add(at(x, y, z));
          }
        }
      }

      List<Content> palette = contents.stream().distinct().toList();
      var runs = new ArrayList<SnapshotChunk.Run>();
      for (int begin = 0; begin < contents.size(); ) {
        Content state = contents.get(begin);
        int end = begin + 1;
        while (end < contents.size() && contents.get(end).equals(state)) {
          end++;
        }
        runs.add(new SnapshotChunk.Run(palette.indexOf(state), end - begin));
        begin = end;
      }

      var chunk = new SnapshotChunk.Ok(new ChunkPos(0, 0), palette, runs);
      return new StoredSnapshot(
          WORLD, 0, MIN_Y, HEIGHT, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    }

    private Content at(int x, int y, int z) {
      int offset = x - origin();
      if (y == -1) {
        return STONE;
      }
      return y == 0 && z == 0 && offset >= 0 && offset < states.size()
          ? content(states.get(offset))
          : AIR;
    }
  }
}

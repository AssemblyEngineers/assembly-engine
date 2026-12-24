package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/carried-spans` through the real engine. A
/// case states the extension elements of a site, the elements each one's members hold, the forms
/// each element's lowerer returned, the roles an element's `owns` block lists and the site's
/// bounds, so each is mapped to the engine's inputs: a component whose one kind has a lowerer that
/// returns the case's forms or refuses, with a part of the role each solid names, over a stored
/// snapshot of air.
///
/// The lowerers run in `Lowering` and the plan is the cell planner's. The findings of `AE3003`,
/// `AE4173`, `AE4174` and `AE5001`, the cells each element sets, the places of the findings of
/// `AE4173` and `AE4174`, the cells of the former and the labels of the latter are compared with
/// `expected.txt`, `findings.txt`, `uncarried.txt` and `empty.txt`, and the findings of `AE4175`,
/// which are warnings, with `shared.txt`. The cases state nothing of the physical rules, which find
/// the elements in a world of air, so their findings are not compared. The cases are found by
/// listing the directory, apart from `components`, so a new case runs without a change here and an
/// empty directory fails.
class CarriedSpansConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "carried-spans");
  // The source of the component the plan fixtures use, which is not a case.
  private static final String COMPONENTS = "components";
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String COMPONENT = "fixture.spans";
  private static final String KIND = "piece";
  private static final String PART_BLOCK = "minecraft:dirt";
  private static final String MAIN = "main";
  private static final int CHUNK = 16;
  private static final Set<Code> STATED =
      Set.of(
          Code.LOWERING, Code.PHYSICAL_UNCARRIED_SPAN, Code.PHYSICAL_EMPTY_SPAN, Code.PLAN_CELLS);

  /// An extension element: the elements its members hold and whether its lowerer refuses it.
  private record Element(String name, List<String> names, boolean refused, Place.Position place) {}

  /// A solid or a clear of a case, which alone among its forms set cells. A clear has no role.
  private record Setting(Box box, Optional<String> role) {}

  /// One case: what a site holds and what the contract makes of it.
  private record Case(
      List<Element> elements,
      SortedMap<String, List<Form>> forms,
      SortedMap<String, List<Setting>> settings,
      List<Position> named,
      Map<String, Set<String>> owns,
      Optional<Box> bounds,
      boolean blocking,
      List<String> expected,
      List<String> findings,
      List<String> uncarried,
      List<String> empty,
      List<String> shared) {}

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> directories;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      directories =
          entries
              .filter(Files::isDirectory)
              .filter(directory -> !directory.endsWith(COMPONENTS))
              .sorted()
              .toList();
    }
    assertFalse(directories.isEmpty(), "the carried spans fixtures hold no case");

    return directories.stream()
        .map(directory ->
            dynamicTest(directory.getFileName().toString(), () -> run(read(directory))));
  }

  private static void run(Case each) {
    // A case that states no bounds gets the smallest box that holds every position it names.
    Box bounds = each.bounds().orElseGet(() -> Boxes.around(each.named()).orElseThrow());
    CellPlanner.Planned planned;
    List<Lowered> lowered;
    var site = site(each, bounds);
    Registry registry = registry();
    StoredSnapshot snapshot = snapshot(bounds);
    lowered =
        Lowering.lower(
            List.of(registration(each)),
            new Lowering.Inputs(site, snapshot, registry, Map.of(), Map.of(), Map.of()));
    planned =
        CellPlanner.plan(
            new CellPlanner.SiteInput(site, lowered),
            new CellPlanner.Stored(snapshot, registry),
            FamilyDeclarations.NONE,
            new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));

    List<Finding.Named> stated =
        planned.findings().stream()
            .map(finding -> assertInstanceOf(Finding.Named.class, finding))
            .filter(finding -> STATED.contains(finding.code()))
            .toList();

    assertEquals(each.blocking(), !stated.isEmpty(), "blocking");
    assertEquals(each.expected(), elementLines(each, lowered, stated, bounds), "expected.txt");
    spanFindings(each, stated);
    sharedStretches(each, planned.findings());
  }

  // The findings of the stretches two elements carry, against `shared.txt`.
  private static void sharedStretches(Case each, List<Finding> findings) {
    List<Finding.Named> shared =
        findings.stream()
            .filter(finding -> finding.code() == Code.PHYSICAL_SHARED_STRETCH)
            .map(finding -> assertInstanceOf(Finding.Named.class, finding))
            .toList();

    assertEquals(each.shared().size(), shared.size(), "the findings of shared.txt");
    for (int i = 0; i < shared.size(); i++) {
      String line = each.shared().get(i);
      String[] fields = line.split("\\|", -1);
      Finding.Named finding = shared.get(i);
      var place = (Place.Position) finding.place();

      assertEquals(fields[0], finding.name(), line);
      assertEquals(
          fields[1],
          place.path() + " " + place.line() + ":" + place.column(),
          "the place: " + line);
      assertEquals(Cause.SHARED_STRETCH, finding.cause(), line);
      assertEquals(Finding.Standing.WARNING, Finding.Standing.of(finding, Set.of()), line);
      assertEquals(
          fields[0]
              + " carries the same stretch as another element: "
              + fields[2]
              + " on "
              + fields[3],
          finding.message(),
          line);
      assertEquals(listed(fields[4]), finding.cells(), line);
    }
  }

  // The cells a finding lists of those the field names, as `uncarried.txt` and `shared.txt` write
  // them.
  private static FindingCells listed(String field) {
    List<FindingCells.Cell> all =
        Stream.of(field.split(";", -1))
            .map(CarriedSpansConformanceTest::position)
            .map(at -> new FindingCells.Cell(at.x(), at.y(), at.z()))
            .toList();
    int listed = Math.min(all.size(), FindingCells.CAP);

    return new FindingCells(all.subList(0, listed), all.size() - listed);
  }

  // The findings of the spans, against `findings.txt`, `uncarried.txt` and `empty.txt`.
  private static void spanFindings(Case each, List<Finding.Named> stated) {
    List<Finding.Named> uncarried =
        stated.stream().filter(finding -> finding.code() == Code.PHYSICAL_UNCARRIED_SPAN).toList();
    List<Finding.Named> empty =
        stated.stream().filter(finding -> finding.code() == Code.PHYSICAL_EMPTY_SPAN).toList();
    assertEquals(
        each.findings(),
        stated.stream()
            .filter(finding -> uncarried.contains(finding) || empty.contains(finding))
            .map(CarriedSpansConformanceTest::line)
            .toList(),
        "findings.txt");
    assertEquals(each.uncarried().size(), uncarried.size(), "the findings of uncarried.txt");
    for (int i = 0; i < uncarried.size(); i++) {
      cells(each.uncarried().get(i), uncarried.get(i));
    }
    assertEquals(each.empty().size(), empty.size(), "the findings of empty.txt");
    for (int i = 0; i < empty.size(); i++) {
      noCells(each.empty().get(i), empty.get(i));
    }
  }

  // The name and the label of a finding of a span over no cell, which lists none.
  private static void noCells(String line, Finding.Named finding) {
    String[] fields = line.split("\\|", -1);

    assertEquals(fields[0], finding.name(), line);
    assertEquals(
        "A span of " + fields[0] + " holds none of its cells: " + fields[1],
        finding.message(),
        line);
    assertEquals(FindingCells.NONE, finding.cells(), line);
  }

  private static String line(Finding.Named finding) {
    var place = (Place.Position) finding.place();
    return finding.code().text()
        + " "
        + finding.cause().text()
        + " "
        + place.path()
        + " "
        + place.line()
        + ":"
        + place.column();
  }

  // The name, the label in the message and the capped cells of a finding, against the line of
  // `uncarried.txt`, which lists every cell.
  private static void cells(String line, Finding.Named finding) {
    String[] fields = line.split("\\|", -1);

    assertEquals(fields[0], finding.name(), line);
    assertEquals(
        "No element carries this span of " + fields[0] + ": " + fields[1], finding.message(), line);
    assertEquals(listed(fields[2]), finding.cells(), line);
  }

  // A line `name|sets|findings` for each element, in the order of `elements.txt`.
  private static List<String> elementLines(
      Case each, List<Lowered> lowered, List<Finding.Named> stated, Box bounds) {
    var lines = new ArrayList<String>();
    for (Element element : each.elements()) {
      var findings = new ArrayList<String>();
      for (Finding.Named finding : stated) {
        if (finding.name().equals(element.name())) {
          findings.add(finding.code().text() + " " + finding.cause().text());
        }
      }

      lines.add(
          element.name()
              + "|"
              + sets(each, element.name(), lowered, bounds)
              + "|"
              + (findings.isEmpty() ? "-" : String.join(";", findings)));
    }

    return lines;
  }

  // The cells the element sets, counting those outside the bounds, which the engine leaves out of
  // what it composes.
  private static long sets(Case each, String name, List<Lowered> lowered, Box bounds) {
    Lowered made =
        lowered.stream().filter(one -> one.element().name().equals(name)).findFirst().orElseThrow();
    if (!(made instanceof Lowered.Composed composed)) {
      return 0;
    }

    Set<String> owned = each.owns().get(name);
    var outside = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    for (Setting setting : each.settings().getOrDefault(name, List.of())) {
      if (owned == null || setting.role().map(owned::contains).orElse(true)) {
        each(
            setting.box(),
            at -> {
              if (!Boxes.contains(bounds, new Box(at, at))) {
                outside.add(at);
              }
            });
      }
    }

    return (long) composed.cells().size() + outside.size();
  }

  private static void each(Box box, java.util.function.Consumer<Position> action) {
    for (long y = box.min().y(); y <= box.max().y(); y++) {
      for (long z = box.min().z(); z <= box.max().z(); z++) {
        for (long x = box.min().x(); x <= box.max().x(); x++) {
          action.accept(new Position(x, y, z));
        }
      }
    }
  }

  private static Registration registration(Case each) {
    var roles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    names.add(MAIN);
    each.settings()
        .values()
        .forEach(settings -> settings.forEach(setting -> setting.role().ifPresent(names::add)));
    each.owns().values().forEach(names::addAll);
    names.forEach(name -> roles.put(role(name).name().text(), role(name)));

    Lowerer lowerer =
        element -> {
          String name = element.name().text();
          if (each.elements().stream().anyMatch(one -> one.name().equals(name) && one.refused())) {
            throw new LoweringRefusal();
          }
          return each.forms().getOrDefault(name, List.of());
        };

    return new Registration(
        KIND, COMPONENT, List.of(), List.of(), List.of(), new Lowers.Forms(lowerer), roles);
  }

  private static Role role(String name) {
    return new Role(new RoleName("spans:" + name), SpatialClass.BODY, Scope.UNSCOPED);
  }

  private static Site site(Case each, Box bounds) {
    List<Site.Extension> extensions =
        each.elements().stream()
            .map(element -> {
              Map<String, Site.MemberValue> members =
                  element.names().isEmpty()
                      ? Map.of()
                      : Map.of("names", new Site.MemberValue.ElementsValue(element.names()));
              return new Site.Extension(
                  element.name(), element.place(), COMPONENT, KIND, members, Map.of());
            })
            .toList();
    var owns = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    each.owns()
        .forEach((element, listed) -> {
          var full = new TreeSet<String>();
          listed.forEach(name -> full.add(role(name).name().text()));
          owns.put(element, full);
        });

    return new Site(OVERWORLD, bounds, List.of(), extensions, List.of(), List.of(), owns);
  }

  private static Registry registry() {
    var none = new Registry.States(Map.of(), Map.of());
    var blocks = new TreeMap<String, Registry.Family>();
    blocks.put("minecraft:air", RegistryFixtures.family(none));
    blocks.put(PART_BLOCK, RegistryFixtures.family(none));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // A stored snapshot of whole chunks of air that cover the bounds.
  private static StoredSnapshot snapshot(Box bounds) {
    long minY = Math.floorDiv(bounds.min().y(), CHUNK) * CHUNK;
    long height = (Math.floorDiv(bounds.max().y() - minY, CHUNK) + 1) * CHUNK;
    int cx = Math.toIntExact(Math.floorDiv(bounds.min().x(), CHUNK));
    int cz = Math.toIntExact(Math.floorDiv(bounds.min().z(), CHUNK));
    int countX = Math.toIntExact(Math.floorDiv(bounds.max().x(), CHUNK)) - cx + 1;
    int countZ = Math.toIntExact(Math.floorDiv(bounds.max().z(), CHUNK)) - cz + 1;

    var air = List.<Content>of(new Content.Plain("minecraft:air", Map.of()));
    var chunks = new ArrayList<SnapshotChunk>();
    for (int z = cz; z < cz + countZ; z++) {
      for (int x = cx; x < cx + countX; x++) {
        chunks.add(
            new SnapshotChunk.Ok(
                new ChunkPos(x, z),
                air,
                List.of(new SnapshotChunk.Run(0, CHUNK * CHUNK * height))));
      }
    }

    return new StoredSnapshot(
        OVERWORLD, 0, minY, height, new Snapshot.Area(cx, cz, countX, countZ), chunks);
  }

  private static Case read(Path directory) throws IOException {
    var elements = new ArrayList<Element>();
    for (String line : lines(directory.resolve("elements.txt"))) {
      String[] f = line.split("\\|", -1);
      String[] place = f[3].split(":", -1);
      elements.add(
          new Element(
              f[0],
              f[1].equals("-") ? List.of() : List.of(f[1].split(",", -1)),
              f[2].equals("refused"),
              new Place.Position(
                  place[0], Integer.parseInt(place[1]), Integer.parseInt(place[2]))));
    }

    var forms = new TreeMap<String, List<Form>>(CodePointOrder.INSTANCE);
    var settings = new TreeMap<String, List<Setting>>(CodePointOrder.INSTANCE);
    var named = new ArrayList<Position>();
    for (String line : lines(directory.resolve("forms.txt"))) {
      String[] f = line.split("\\|", -1);
      // A carrier names the element it carries before its box.
      int corner = f[1].equals("carrier") ? 3 : 2;
      Box box = box(f[corner], f[corner + 1]);
      named.add(box.min());
      named.add(box.max());
      Form form =
          switch (f[1]) {
            case "solid" -> {
              String role = f.length > 4 ? f[4] : MAIN;
              settings
                  .computeIfAbsent(f[0], _ -> new ArrayList<>())
                  .add(new Setting(box, Optional.of(role)));
              yield new Form.Solid(
                  box, Part.of(role(role), "a", new BlockState(PART_BLOCK, Map.of())));
            }
            case "clear" -> {
              settings
                  .computeIfAbsent(f[0], _ -> new ArrayList<>())
                  .add(new Setting(box, Optional.empty()));
              yield new Form.Clear(box);
            }
            case "span" -> new Form.Span(box, f[4]);
            case "carrier" -> new Form.Carrier(new Name(f[2]), box);
            default -> throw new IllegalArgumentException("a form is not " + f[1]);
          };
      forms.computeIfAbsent(f[0], _ -> new ArrayList<>()).add(form);
    }

    var owns = new LinkedHashMap<String, Set<String>>();
    for (String line : lines(directory.resolve("owns.txt"))) {
      String[] f = line.split("\\|", -1);
      owns.put(f[0], new TreeSet<>(List.of(f[1].split(",", -1))));
    }

    Optional<Box> bounds =
        lines(directory.resolve("bounds.txt")).stream()
            .findFirst()
            .map(line -> line.split("\\|", -1))
            .map(f -> box(f[0], f[1]));
    List<String> expected = lines(directory.resolve("expected.txt"));

    return new Case(
        elements,
        forms,
        settings,
        named,
        owns,
        bounds,
        expected.getFirst().equals("blocking: true"),
        expected.subList(1, expected.size()),
        lines(directory.resolve("findings.txt")),
        lines(directory.resolve("uncarried.txt")),
        lines(directory.resolve("empty.txt")),
        lines(directory.resolve("shared.txt")));
  }

  private static Box box(String min, String max) {
    return new Box(position(min), position(max));
  }

  private static Position position(String text) {
    String[] f = text.split(",", -1);
    return new Position(Long.parseLong(f[0]), Long.parseLong(f[1]), Long.parseLong(f[2]));
  }

  private static List<String> lines(Path file) throws IOException {
    return Files.exists(file) ? Files.readAllLines(file, StandardCharsets.UTF_8) : List.of();
  }
}

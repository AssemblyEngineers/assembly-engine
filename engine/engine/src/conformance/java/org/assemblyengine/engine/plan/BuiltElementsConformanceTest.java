package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.Applier;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every plan case under `engine/conformance/fixtures/built-elements` through the real engine.
/// The cases state the model of a plan, so each is mapped to the engine's inputs: a stored snapshot
/// of one chunk that holds the content the case gives each cell, a registry dump and the masks of
/// the block pack families, and the elements. An element with one planned content is a `cells`
/// element, which writes each property of its content so that no block's sides are left to guess,
/// or an extension element of the kind the case gives. An element the case plans several contents
/// for is one extension element with a set cell for each cell, or, when a content has a payload,
/// one `cells` element for each content, since a `cells` element has one block and one default
/// payload; the engine then plans each of them, and the case's element has the finding when each of
/// them has it. A case whose contents need two default payloads for one block is planned in as many
/// runs as it needs. An element the case holds out of the plan gets its finding from the engine
/// too: a protection over its cells, an element that cannot be lowered, or a partner that sets the
/// same cells to other content.
///
/// The plan is the engine's `CellPlanner` run with a rule and a report contributor that note their
/// calls. Its findings, written cells, rules and contributors are compared with the case, and its
/// plan is published and handed to the real `Applier`, whose answer is compared with `apply`: its
/// refusal of a plan that blocks or has nothing to do, and for a plan it accepts, whether the
/// published plan has a unit (a transaction) or has none and only releases (an index-only receipt).
/// The releases are not the planner's: they are worked out from the fixture as the names the index
/// holds and the site lacks. A case with a stored snapshot of another dimension is not reached by
/// `CellPlanner`, since the planner stops before it, so its plan is the one the planner gives for
/// that stop. The cases are found by listing the directory, so a new case runs without a change
/// here and an empty directory fails. The drift cases are run by `BuiltDriftConformanceTest`.
class BuiltElementsConformanceTest {
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String COMPONENT = "fixture.built";
  private static final String CHECK = "check";
  private static final Box BOUNDS = new Box(new Position(-64, -64, -64), new Position(63, 319, 63));
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final String AIR = "minecraft:air";
  private static final int ROW = 3;

  @TestFactory
  Stream<DynamicTest> everyPlanCase() throws IOException {
    List<BuiltCases.Case> all = BuiltCases.all();
    assertFalse(all.isEmpty(), "the built elements fixtures hold no case");
    for (BuiltCases.Case each : all) {
      assertTrue(
          each.elements().isEmpty() != each.records().isEmpty(),
          each.name() + " is neither a plan case nor a drift case");
    }

    return all.stream()
        .filter(each -> !each.elements().isEmpty())
        .map(each -> dynamicTest(each.name(), () -> run(each)));
  }

  /// One cell of an element, with the cell it is at.
  private record Cell(Position at, Content planned, Content found, String owner) {}

  /// One element the engine plans, which is a case's element or a part of one.
  ///
  /// @param name the name the engine has for it
  /// @param element the case's element
  /// @param cells the cells it sets
  /// @param extension whether it is an extension element
  /// @param loses whether it loses a cell to another element
  private record Unit(
      String name, BuiltCases.Element element, List<Cell> cells, boolean extension, boolean loses) {
    Place.Position place() {
      return new Place.Position(element.path(), element.line(), element.column());
    }

    String kind() {
      return "k" + (element.rules() ? "r" : "") + (element.contributors() ? "c" : "");
    }

    Content planned() {
      return cells.getFirst().planned();
    }

    Box box() {
      return new Box(cells.getFirst().at(), cells.getLast().at());
    }
  }

  /// What the engine gave for the units of one run.
  private record Result(CellPlanner.Planned planned, Set<String> ruled, Set<String> reported) {}

  private static void run(BuiltCases.Case each) throws IOException {
    List<Unit> units = units(each);
    var published = new SiteParts();
    var runs = new ArrayList<List<Unit>>();
    for (Unit unit : units) {
      place(unit, runs);
    }

    Registry registry = registry(each, units);
    var results = new ArrayList<Result>();
    var roles = new TreeMap<String, Set<String>>();

    if (!each.otherDimension()) {
      for (List<Unit> run : runs) {
        results.add(plan(each, run, registry, published, roles));
      }
    }

    CellPlanner.Planned planned = combined(each, results);
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    each.elements().forEach(element -> names.add(element.name()));

    assertEquals(each.findings(), built(each, units, results), "the findings of " + each.name());
    assertEquals(
        each.expected().get("blocking"),
        String.valueOf(planned.findings().stream().anyMatch(f -> !f.code().warning())),
        "blocking");
    assertEquals(each.expected().get("written"), String.valueOf(planned.cells().size()), "written");

    List<String> released = new ArrayList<>(each.index());
    released.removeAll(names);
    Collections.sort(released);
    assertEquals(each.expected().get("releases"), joined(released), "releases");
    assertEquals(each.expected().get("rules"), joined(called(units, results, true)), "rules");
    assertEquals(
        each.expected().get("contributors"), joined(called(units, results, false)), "contributors");

    applied(each, planned, registry, released, published.site(roles));
  }

  // The units the engine plans for the case's elements, with their cells laid out in a row each.
  private static List<Unit> units(BuiltCases.Case each) {
    var own = new LinkedHashMap<String, List<Cell>>();
    var taken = new LinkedHashMap<String, Integer>();
    for (int row = 0; row < each.elements().size(); row++) {
      BuiltCases.Element element = each.elements().get(row);
      var cells = new ArrayList<Cell>();
      int x = 0;
      for (BuiltCases.Group group : ordered(each, element)) {
        if (group.owner().equals("-")) {
          for (int i = 0; i < group.count(); i++) {
            cells.add(
                new Cell(
                    new Position(x++, 0, ROW * (long) row), group.planned(), group.found(), "-"));
          }
        }
      }
      own.put(element.name(), cells);
    }

    var all = new LinkedHashMap<String, List<Cell>>();
    for (BuiltCases.Element element : each.elements()) {
      var cells = new ArrayList<>(own.get(element.name()));
      for (BuiltCases.Group group : ordered(each, element)) {
        if (!group.owner().equals("-")) {
          List<Cell> owned = own.get(group.owner());
          int from = taken.merge(group.owner(), group.count(), Integer::sum) - group.count();
          for (int i = 0; i < group.count(); i++) {
            Cell at = owned.get(from + i);
            assertEquals(at.found(), group.found(), "a lost cell holds what its winner's does");
            cells.add(new Cell(at.at(), group.planned(), group.found(), group.owner()));
          }
        }
      }
      all.put(element.name(), cells);
    }

    var units = new ArrayList<Unit>();
    for (BuiltCases.Element element : each.elements()) {
      units.addAll(unitsOf(element, all.get(element.name())));
    }

    return units;
  }

  // The groups of an element, those with the same planned content next to each other.
  private static List<BuiltCases.Group> ordered(BuiltCases.Case each, BuiltCases.Element element) {
    var groups = new ArrayList<BuiltCases.Group>();
    var contents = new ArrayList<Content>();
    for (BuiltCases.Group group : each.groups()) {
      if (group.element().equals(element.name())) {
        groups.add(group);
        if (!contents.contains(group.planned())) {
          contents.add(group.planned());
        }
      }
    }

    groups.sort(Comparator.comparingInt(group -> contents.indexOf(group.planned())));
    return groups;
  }

  private static List<Unit> unitsOf(BuiltCases.Element element, List<Cell> cells) {
    boolean extension = element.kind().equals("extension");
    var contents = new LinkedHashSet<Content>();
    cells.forEach(cell -> contents.add(cell.planned()));
    boolean payload = contents.stream().anyMatch(content -> content.optionalPayload().isPresent());
    boolean loses = cells.stream().anyMatch(cell -> !cell.owner().equals("-"));

    if (element.kind().equals("cells_without_base")) {
      return List.of(new Unit(element.name(), element, List.of(), false, false));
    }
    if (extension || (contents.size() > 1 && !payload)) {
      return List.of(new Unit(element.name(), element, cells, true, loses));
    }
    if (contents.size() <= 1) {
      return List.of(new Unit(element.name(), element, cells, false, loses));
    }

    var parts = new ArrayList<Unit>();
    for (Content content : contents) {
      List<Cell> part = cells.stream().filter(cell -> cell.planned().equals(content)).toList();
      parts.add(new Unit(element.name() + "_u" + parts.size(), element, part, false, loses));
    }

    return parts;
  }

  // Puts the unit in the first run whose default payloads it agrees with.
  private static void place(Unit unit, List<List<Unit>> runs) {
    for (List<Unit> run : runs) {
      if (agrees(unit, run)) {
        run.add(unit);
        return;
      }
    }

    var run = new ArrayList<Unit>();
    run.add(unit);
    runs.add(run);
  }

  private static boolean agrees(Unit unit, List<Unit> run) {
    if (unit.cells().isEmpty() || unit.extension() || payload(unit).isEmpty()) {
      return true;
    }

    for (Unit other : run) {
      if (!other.cells().isEmpty()
          && !other.extension()
          && other.planned().block().equals(unit.planned().block())
          && !other.planned().equals(unit.planned())) {
        return false;
      }
    }

    return true;
  }

  private static Optional<String> payload(Unit unit) {
    return unit.planned().optionalPayload();
  }

  // The registry dump of every block the case's contents name, with the default state and the
  // block entity of the first `cells` element that plans it.
  private static Registry registry(BuiltCases.Case each, List<Unit> units) {
    var values = new TreeMap<String, Map<String, Set<String>>>();
    var defaults = new TreeMap<String, Map<String, String>>();
    var entities = new TreeSet<String>();
    var contents = new ArrayList<Content>();
    for (Unit unit : units) {
      for (Cell cell : unit.cells()) {
        contents.add(cell.planned());
        contents.add(cell.found());
        if (!unit.extension()) {
          // A `cells` element sets its block in its default state, so one block has one.
          assertEquals(
              defaults.computeIfAbsent(cell.planned().block(), _ -> cell.planned().properties()),
              cell.planned().properties(),
              "two default states of " + cell.planned().block());
          if (payload(unit).isPresent()) {
            entities.add(cell.planned().block());
          }
        }
      }
    }

    for (BuiltCases.Group group : each.groups()) {
      contents.add(group.planned());
      contents.add(group.found());
    }
    contents.add(new Content.Plain("minecraft:dirt", Map.of()));
    contents.add(new Content.Plain(AIR, Map.of()));

    for (Content content : contents) {
      var properties = values.computeIfAbsent(content.block(), _ -> new TreeMap<>());
      content
          .properties()
          .forEach(
              (name, value) -> properties.computeIfAbsent(name, _ -> new TreeSet<>()).add(value));
      defaults.putIfAbsent(content.block(), content.properties());
    }

    var blocks = new TreeMap<String, Registry.Family>();
    values.forEach((block, properties) -> {
      var listed = new TreeMap<String, List<String>>();
      // A registry dump lists at least two values of a property, so one the case uses with a
      // single value gets another that no content holds.
      properties.forEach((name, set) -> {
        var held = new TreeSet<>(set);
        if (held.size() < 2) {
          held.add("unused");
        }
        listed.put(name, List.copyOf(held));
      });
      var states = new Registry.States(listed, new TreeMap<>(defaults.get(block)));
      blocks.put(
          block,
          RegistryFixtures.family(
              states,
              entities.contains(block)
                  ? RegistryFixtures.blockEntity()
                  : RegistryFixtures.plain()));
    });

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // The snapshot of one chunk that holds the content the units' cells hold.
  private static StoredSnapshot snapshot(List<Unit> units) {
    var found = new LinkedHashMap<Position, Content>();
    units.forEach(unit -> unit.cells().forEach(cell -> found.put(cell.at(), cell.found())));

    var indexes = new ArrayList<Content>();
    var runs = new ArrayList<SnapshotChunk.Run>();
    var palette = new ArrayList<Content>();
    var air = new Content.Plain(AIR, Map.of());
    int previous = -1;
    long count = 0;
    for (int z = 0; z < 16; z++) {
      for (int x = 0; x < 16; x++) {
        Content content = found.getOrDefault(new Position(x, 0, z), air);
        indexes.add(content);
      }
    }

    for (int i = 0; i < 4096; i++) {
      Content content = i < indexes.size() ? indexes.get(i) : air;
      if (!palette.contains(content)) {
        palette.add(content);
      }

      int index = palette.indexOf(content);
      if (index == previous) {
        count++;
      } else {
        if (count > 0) {
          runs.add(new SnapshotChunk.Run(previous, count));
        }
        previous = index;
        count = 1;
      }
    }
    runs.add(new SnapshotChunk.Run(previous, count));

    return new StoredSnapshot(
        OVERWORLD,
        0,
        0,
        16,
        new Snapshot.Area(0, 0, 1, 1),
        List.of(new SnapshotChunk.Ok(new ChunkPos(0, 0), palette, runs)));
  }

  /// Collects the generated site geometry both per planner run and across the published plan.
  private static final class SiteParts {
    private final List<Site.Element> elements = new ArrayList<>();
    private final List<Site.Extension> extensions = new ArrayList<>();
    private final List<Box> protections = new ArrayList<>();

    private Site site(Map<String, Set<String>> roles) {
      return new Site(
          OVERWORLD,
          BOUNDS,
          sortedElements(elements),
          sortedExtensions(extensions),
          protections,
          List.of(),
          roles);
    }

    private void include(SiteParts run) {
      elements.addAll(run.elements);
      extensions.addAll(run.extensions);
      protections.addAll(run.protections);
    }
  }

  private static Result plan(
      BuiltCases.Case each,
      List<Unit> run,
      Registry registry,
      SiteParts published,
      Map<String, Set<String>> roles) {
    var inputs = new PlannerInputs();
    for (Unit unit : run) {
      inputs.add(unit, roles);
    }
    var masks = new TreeMap<String, Mask>(each.masks().getOrDefault("site", Map.of()));
    var calls = new PlannerCalls();
    CellPlanner.Planned planned =
        CellPlanner.plan(
            new CellPlanner.SiteInput(inputs.parts.site(roles), inputs.lowered),
            new CellPlanner.Stored(snapshot(run), registry),
            inputs.families(masks),
            calls.declared());
    published.include(inputs.parts);
    return new Result(planned, calls.ruled, calls.reported);
  }

  /// Assembles the geometry and block defaults for one run's compatible payloads.
  private static final class PlannerInputs {
    private final SiteParts parts = new SiteParts();
    private final List<Lowered> lowered = new ArrayList<>();
    private final Map<String, String> payloads = new TreeMap<>();

    private void add(Unit unit, Map<String, Set<String>> roles) {
      if (unit.element().kind().equals("cells_without_base")) {
        var origin = new Position(0, 0, 0);
        parts.elements.add(
            new Site.Element(
                unit.name(), unit.place(), new Box(origin, origin), "minecraft:stone", false));
        roles.put(unit.name(), Set.of("shapes:surface"));
      } else if (unit.extension()) {
        extend(unit, lowered, parts.extensions, parts.protections);
      } else {
        parts.elements.add(
            new Site.Element(
                unit.name(),
                unit.place(),
                unit.box(),
                unit.planned().block(),
                unit.element().adopts(),
                new TreeMap<>(unit.planned().properties())));
        payload(unit).ifPresent(payload -> payloads.put(unit.planned().block(), payload));
        if (unit.element().finding().equals("AE5001")) parts.protections.add(unit.box());
      }
    }

    private FamilyDeclarations families(Map<String, Mask> masks) {
      return new FamilyDeclarations(
          payloads, Map.of(), Map.of(), Map.of(), Set.of(), Map.of(), masks);
    }
  }

  /// Records which elements reach planner callbacks without adding findings or changing cells.
  private static final class PlannerCalls {
    private final Set<String> ruled = new TreeSet<>(CodePointOrder.INSTANCE);
    private final Set<String> reported = new TreeSet<>(CodePointOrder.INSTANCE);

    private CellPlanner.Declared declared() {
      return new CellPlanner.Declared(
          Conditions.NONE,
          new Rules(List.of(rule("kr"), rule("krc")), Map.of()),
          new Reports(List.of(contributor("kc"), contributor("krc")), Map.of()));
    }

    private Rules.Registered rule(String kind) {
      return new Rules.Registered(
          COMPONENT,
          kind,
          CHECK,
          1,
          (element, view) -> {
            ruled.add(element.name().text());
            return List.of();
          },
          List.of(),
          List.of(),
          List.of());
    }

    private Reports.Registered contributor(String kind) {
      return new Reports.Registered(
          COMPONENT,
          kind,
          CHECK,
          (element, planned) -> {
            reported.add(element.name().text());
            return Report.Bool.TRUE;
          },
          List.of(),
          List.of(),
          List.of());
    }
  }

  // The lowered form of an extension unit, and the twin or the protection that holds it out.
  private static void extend(
      Unit unit, List<Lowered> lowered, List<Site.Extension> extensions, List<Box> protections) {
    var extension =
        new Site.Extension(unit.name(), unit.place(), COMPONENT, unit.kind(), Map.of(), Map.of());
    extensions.add(extension);

    if (unit.element().finding().equals("AE3003")) {
      lowered.add(new Lowered.Unresolved(extension, Cause.REFUSED));
      return;
    }

    String role = unit.loses() ? "envelope" : "body";
    var standing = unit.loses() ? Lowered.Standing.ENVELOPE : Lowered.Standing.STRUCTURE;
    var owner =
        new PlanCell.Owner(unit.name(), new PlanCell.Role(COMPONENT + ":" + role, role, false));
    var set = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    for (Cell cell : unit.cells()) {
      set.put(
          cell.at(),
          new Lowered.SetCell(
              cell.planned().block(),
              cell.planned().properties(),
              Optional.of(owner),
              standing,
              Optional.empty()));
    }

    lowered.add(
        new Lowered.Composed(
            extension,
            set,
            false,
            new TreeSet<>(Coordinates.BOTTOM_UP),
            false,
            Lowered.GuardedFill.NONE,
            false,
            false,
            Lowered.Carrying.NONE));

    if (unit.element().finding().equals("AE5001") && !unit.cells().isEmpty()) {
      protections.add(unit.box());
    }
    if (unit.element().finding().equals("AE3004")) {
      var twin =
          new Site.Extension(
              unit.name() + "_twin", unit.place(), COMPONENT, "k", Map.of(), Map.of());
      var other =
          new PlanCell.Owner(twin.name(), new PlanCell.Role(COMPONENT + ":body", "body", false));
      var rival = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
      for (Cell cell : unit.cells()) {
        rival.put(
            cell.at(),
            new Lowered.SetCell(
                "minecraft:dirt",
                Map.of(),
                Optional.of(other),
                Lowered.Standing.STRUCTURE,
                Optional.empty()));
      }
      extensions.add(twin);
      lowered.add(
          new Lowered.Composed(
              twin,
              rival,
              false,
              new TreeSet<>(Coordinates.BOTTOM_UP),
              false,
              Lowered.GuardedFill.NONE,
              false,
              false,
              Lowered.Carrying.NONE));
    }
  }

  private static List<Site.Element> sortedElements(List<Site.Element> elements) {
    return elements.stream().sorted(Comparator.comparing(Site.Element::name)).toList();
  }

  private static List<Site.Extension> sortedExtensions(List<Site.Extension> extensions) {
    return extensions.stream().sorted(Comparator.comparing(Site.Extension::name)).toList();
  }

  // What the runs planned to together; a snapshot of another dimension is the planner's stop.
  private static CellPlanner.Planned combined(BuiltCases.Case each, List<Result> results) {
    var cells = new ArrayList<WriteCell>();
    var confirms = new ArrayList<ConfirmCell>();
    var conflicts = new ArrayList<ConflictCell>();
    var findings = new ArrayList<Finding>();
    var reports = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);

    if (each.otherDimension()) {
      findings.add(
          new Finding.Named(
              Code.STORED_FILE,
              Cause.OTHER_DIMENSION,
              new Place.WholeFile(".ae/snapshots/other.json"),
              "other"));
    }

    for (Result result : results) {
      cells.addAll(result.planned().cells());
      confirms.addAll(result.planned().confirms());
      conflicts.addAll(result.planned().conflicts());
      findings.addAll(result.planned().findings());
      reports.putAll(result.planned().reports());
    }

    cells.sort(PlanCell.BOTTOM_UP);
    // The cases check built cells, and no floating rule reads what these plans showed.
    return new CellPlanner.Planned(cells, confirms, conflicts, findings, reports, List.of());
  }

  // The `AE5007` lines of the case's elements, each an element whose every unit got the finding.
  private static List<String> built(BuiltCases.Case each, List<Unit> units, List<Result> results) {
    var causes = new LinkedHashMap<String, Cause>();
    results.forEach(result ->
        result.planned().findings().stream()
            .map(finding -> assertInstanceOf(Finding.Named.class, finding))
            .filter(named -> named.code() == Code.PLAN_UNCHANGED)
            .forEach(named -> causes.put(named.name(), named.cause())));

    var lines = new ArrayList<BuiltCases.Element>();
    var cause = new LinkedHashMap<String, Cause>();
    for (BuiltCases.Element element : each.elements()) {
      List<Unit> parts =
          units.stream().filter(u -> u.element().name().equals(element.name())).toList();
      boolean every =
          !parts.isEmpty() && parts.stream().allMatch(unit -> causes.containsKey(unit.name()));
      if (every) {
        lines.add(element);
        cause.put(
            element.name(),
            parts.stream().anyMatch(unit -> causes.get(unit.name()) == Cause.SETS_NO_CELLS)
                ? Cause.SETS_NO_CELLS
                : Cause.NOTHING_WRITTEN);
      }
    }

    lines.sort(
        Comparator.comparing(BuiltCases.Element::path, CodePointOrder.INSTANCE)
            .thenComparingInt(BuiltCases.Element::line)
            .thenComparingInt(BuiltCases.Element::column));
    return lines.stream()
        .map(element ->
            "AE5007 "
                + cause.get(element.name()).text()
                + " "
                + element.path()
                + " "
                + element.line()
                + ":"
                + element.column())
        .toList();
  }

  // The case's elements a rule or a contributor was called for.
  private static List<String> called(List<Unit> units, List<Result> results, boolean rules) {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (Result result : results) {
      for (String unit : rules ? result.ruled() : result.reported()) {
        units.stream()
            .filter(u -> u.name().equals(unit))
            .forEach(u -> names.add(u.element().name()));
      }
    }

    return List.copyOf(names);
  }

  private static String joined(List<String> names) {
    return names.isEmpty() ? "-" : String.join(",", names);
  }

  // Publishes the plan and hands it to `Applier`, which refuses a plan that blocks or has nothing
  // to do and goes on to read the lock and the server for any other.
  private static void applied(
      BuiltCases.Case each,
      CellPlanner.Planned planned,
      Registry registry,
      List<String> released,
      Site site)
      throws IOException {
    Path directory = Files.createTempDirectory("built-elements");
    try {
      var source =
          new PlanFiles.Source(site, List.of(), "sha256:" + "0".repeat(64), registry.toBytes());
      var capture = new WriteOrder.Capture(Long.MAX_VALUE, ignored -> Optional.of(WriteCell.AIR));
      var order =
          (WriteOrder.Result.Ordered) WriteOrder.of(planned.cells(), registry, Set.of(), capture);
      var planning =
          new PlanFiles.Planning(
              order.units(),
              Optional.empty(),
              planned,
              new Releases(released, released.isEmpty() ? 0 : 1),
              OptionalInt.empty());
      PlanFiles.Built built = CompiledPlan.of(source, planning, BUILD).files();
      new PlanPublisher(directory).publish(built, ProtectionsFile.of(site));

      assertEquals(each.expected().get("apply"), applyAnswer(directory, built.planId()), "apply");
    } finally {
      delete(directory);
    }
  }

  // What `Applier` answers for the published plan, as `expected.txt` words it: the refusal of a
  // plan that blocks or has nothing to do, as a code and a cause, and otherwise what the plan
  // makes of a plan that step 1 accepts, which is a transaction when it has a unit and an
  // index-only receipt when it has none.
  private static String applyAnswer(Path directory, String planId) throws IOException {
    try {
      ApplyOutcome outcome =
          new Applier(directory)
              .apply(
                  new DigestPrefix(planId.substring("p-".length())),
                  "servers.json",
                  "sandbox",
                  ApplyMode.APPLY,
                  _ -> {});
      var refused = assertInstanceOf(ApplyOutcome.Refused.class, outcome, outcome.toString());
      var first = assertInstanceOf(Finding.Named.class, refused.findings().getFirst());
      if (first.code() == Code.PLAN_APPLY
          && (first.cause() == Cause.BLOCKING || first.cause() == Cause.EMPTY)) {
        return first.code().text() + " " + first.cause().text();
      }

      // The plan is read and passes step 1, so a later step is what refuses it here.
      assertNotEquals(Code.PLAN_APPLY, first.code(), first.message());
      assertNotEquals(Code.PLAN_UNREADABLE, first.code(), first.message());
    } catch (EngineIoException e) {
      // The directory holds no lock and no servers file, so a plan step 1 passed fails reading
      // one of them.
    }

    return switch (PlanReader.read(directory, planId)) {
      case Reading.Accepted(var plan) ->
          plan.cells().units().isEmpty() ? "index-only" : "transaction";
      case Reading.Refused(var refusal) -> throw new AssertionError(refusal);
    };
  }

  private static void delete(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }
}

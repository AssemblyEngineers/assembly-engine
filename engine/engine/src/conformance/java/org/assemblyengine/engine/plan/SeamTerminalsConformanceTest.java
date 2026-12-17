package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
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
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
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

/// Runs every case under `engine/conformance/fixtures/seam-terminals` through the real engine. A
/// case states the extension elements of a site with the seam conditions of each element's kind,
/// the forms each element's lowerer returned, the roles an element's `owns` block lists, the site's
/// bounds and the contents that cells hold, so each is mapped to the engine's inputs: a component
/// whose kinds have a lowerer that returns the case's forms, with a part of a block no case lists
/// for each form, a site with the bounds of the case, or with the smallest box that holds every
/// cell a case names, a stored snapshot that holds the case's contents and air, and the seam
/// conditions as the plan's conditions.
///
/// The lowerers run in `Lowering` and the plan is the cell planner's. The findings of `AE3003`,
/// `AE4170`, `AE4172` and `AE5001`, the cells each element sets, and the seam cells it has are
/// compared with `expected.txt` and `findings.txt`. A case holds an element out by `AE5001` without
/// saying how: an element with a cell outside the bounds is held by the engine itself, and any
/// other gets a protection over each of its cells. The cases state nothing of the physical rules,
/// which find the elements in a snapshot that is all air, so their findings are not compared. The
/// cases are found by listing the directory, so a new case runs without a change here and an empty
/// directory fails.
class SeamTerminalsConformanceTest {
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String COMPONENT = "fixture.seams";
  private static final String AIR = "minecraft:air";
  // The block of every part: no case lists it, so a part never meets a condition by its block.
  private static final String PART_BLOCK = "minecraft:dirt";
  private static final String NONE = "-";
  private static final int MARGIN = 4;
  private static final int CHUNK = 16;

  // The findings a case states. The physical rules also find the elements in an all-air world,
  // which the cases do not model.
  private static final Set<Code> STATED =
      Set.of(Code.LOWERING, Code.PHYSICAL_SEAM, Code.PHYSICAL_MISSING_SEAM, Code.PLAN_CELLS);

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<SeamCases.Case> all = SeamCases.all();
    assertFalse(all.isEmpty(), "the seam terminals fixtures hold no case");

    return all.stream().map(each -> dynamicTest(each.name(), () -> run(each)));
  }

  /// The inputs of the engine for one case, apart from its bounds.
  ///
  /// @param roles the role of each name a case uses
  /// @param registered the same roles by full name, as the component registers them
  /// @param extensions the extension elements, in ascending order of name
  /// @param owns the full names of the roles an element's `owns` block lists
  private record Setup(
      Map<String, Role> roles,
      SortedMap<String, Role> registered,
      List<Site.Extension> extensions,
      Map<String, Set<String>> owns) {}

  private void run(SeamCases.Case each) {
    Setup setup = setup(each);
    Box bounds = each.bounds().orElseGet(() -> hull(each, setup));
    Registry registry = registry(each);
    StoredSnapshot snapshot = snapshot(each, bounds);

    List<Lowered> lowered = lower(each, setup, bounds, snapshot, registry, true);
    var protections = new ArrayList<Box>();
    for (SeamCases.Element element : each.elements()) {
      if (element.held() && lowered(lowered, element) instanceof Lowered.Composed composed) {
        // An element with a cell outside the bounds is held by the engine, and any other by a
        // protection over each cell it sets.
        if (!composed.outside()) {
          composed.cells().keySet().forEach(at -> protections.add(new Box(at, at)));
        }
      }
    }

    var site = site(setup, bounds, setup.owns(), protections);
    CellPlanner.Planned planned =
        CellPlanner.plan(
            new CellPlanner.SiteInput(site, lowered),
            new CellPlanner.Stored(snapshot, registry),
            FamilyDeclarations.NONE,
            new CellPlanner.Declared(conditions(each), Rules.NONE, Reports.NONE));

    List<Finding.Named> stated =
        planned.findings().stream()
            .map(finding -> assertInstanceOf(Finding.Named.class, finding))
            .filter(finding -> STATED.contains(finding.code()))
            .toList();

    assertEquals(each.blocking(), !stated.isEmpty(), "blocking");
    assertEquals(each.findings(), conditionLines(stated), "the lines of findings.txt");
    for (int i = 0; i < each.elements().size(); i++) {
      element(each, each.elements().get(i), each.expected().get(i), lowered, stated, bounds);
      kept(planned, each.elements().get(i), each.expected().get(i));
    }
  }

  // An element with `AE4172` keeps every cell it sets in the plan, and the finding blocks it.
  private static void kept(
      CellPlanner.Planned planned, SeamCases.Element element, SeamCases.Expected expected) {
    if (!expected.finding().equals("AE4172 no_seam")) {
      return;
    }

    long written =
        planned.cells().stream()
            .filter(
                cell -> cell.owner().filter(o -> o.element().equals(element.name())).isPresent())
            .count();
    assertEquals(expected.sets(), written, element.name() + ": the cells it keeps");
    assertFalse(Code.PHYSICAL_MISSING_SEAM.warning(), "the finding blocks the plan");
  }

  // What the contract makes of one element, compared with what the engine made of it.
  private void element(
      SeamCases.Case each,
      SeamCases.Element element,
      SeamCases.Expected expected,
      List<Lowered> lowered,
      List<Finding.Named> stated,
      Box bounds) {
    assertEquals(element.name(), expected.name());
    String name = element.name();
    Lowered made = lowered(lowered, element);

    var findings = new ArrayList<String>();
    boolean held = false;
    for (Finding.Named finding : stated) {
      if (finding.name().equals(name)) {
        if (finding.code() == Code.PLAN_CELLS) {
          held = true;
        } else {
          findings.add(finding.code().text() + " " + finding.cause().text());
        }
      }
    }

    assertEquals(
        expected.finding().equals(NONE) ? List.of() : List.of(expected.finding()),
        findings,
        name + ": the finding");
    assertEquals(element.held(), held, name + ": held out of the plan");

    switch (made) {
      case Lowered.Unresolved _ -> assertEquals(0, expected.sets(), name + ": the cells it sets");
      case Lowered.Composed composed -> {
        // A cell the case counts outside the bounds is one the engine does not set.
        assertEquals(
            expected.sets(),
            composed.cells().size() + outside(each, name, bounds),
            name + ": the cells it sets");
        seams(element, expected, composed, bounds);
      }
    }
  }

  // The seam cells the plan tests for an element that is in the plan, whose kind has a condition
  // and
  // that has no finding of `AE3003`: the case's cells inside the bounds, and whether one is
  // outside.
  private void seams(
      SeamCases.Element element,
      SeamCases.Expected expected,
      Lowered.Composed composed,
      Box bounds) {
    if (element.held() || element.conditions().isEmpty()) {
      return;
    }

    var inside = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    boolean outside = false;
    for (Position at : expected.tested()) {
      if (Boxes.contains(bounds, new Box(at, at))) {
        inside.add(at);
      } else {
        outside = true;
      }
    }

    assertEquals(inside, composed.seams(), element.name() + ": the seam cells inside the bounds");
    assertEquals(outside, composed.seamOutside(), element.name() + ": a seam cell outside them");
  }

  // The cells of the element's solids and cells forms outside the bounds, which the case counts
  // among the cells the element sets and the engine leaves out of them.
  private long outside(SeamCases.Case each, String name, Box bounds) {
    Set<String> owned = each.owns().get(name);
    var cells = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    for (SeamCases.Form form : each.forms().getOrDefault(name, List.of())) {
      switch (form) {
        case SeamCases.Solid solid -> {
          if (owned(owned, solid.role())) {
            box(cells, solid);
          }
        }
        case SeamCases.Cells list -> {
          if (owned(owned, list.role())) {
            cells.addAll(list.cells());
          }
        }
        case SeamCases.Sweep _, SeamCases.Terminal _ -> {}
      }
    }

    return cells.stream().filter(at -> !Boxes.contains(bounds, new Box(at, at))).count();
  }

  private static boolean owned(Set<String> roles, String role) {
    return roles == null || roles.contains(role);
  }

  private static void box(Set<Position> cells, SeamCases.Solid solid) {
    for (long y = solid.min().y(); y <= solid.max().y(); y++) {
      for (long z = solid.min().z(); z <= solid.max().z(); z++) {
        for (long x = solid.min().x(); x <= solid.max().x(); x++) {
          cells.add(new Position(x, y, z));
        }
      }
    }
  }

  // The lines of `findings.txt`: the findings of the seam conditions, in order of path, line and
  // column.
  private static List<String> conditionLines(List<Finding.Named> stated) {
    return stated.stream()
        .filter(finding ->
            finding.code() == Code.PHYSICAL_SEAM || finding.code() == Code.PHYSICAL_MISSING_SEAM)
        .sorted(
            Comparator.comparing(
                    (Finding.Named finding) -> ((Place.Position) finding.place()).path(),
                    CodePointOrder.INSTANCE)
                .thenComparingInt(finding -> ((Place.Position) finding.place()).line())
                .thenComparingInt(finding -> ((Place.Position) finding.place()).column()))
        .map(finding -> {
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
        })
        .toList();
  }

  private static Lowered lowered(List<Lowered> lowered, SeamCases.Element element) {
    return lowered.stream()
        .filter(each -> each.element().name().equals(element.name()))
        .findFirst()
        .orElseThrow();
  }

  // The role of every part: one registered role for each name a case uses, all of the body class.
  private static Setup setup(SeamCases.Case each) {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    names.add("main");
    each.owns().values().forEach(names::addAll);
    each.forms()
        .values()
        .forEach(forms ->
            forms.forEach(form -> {
              switch (form) {
                case SeamCases.Solid solid -> names.add(solid.role());
                case SeamCases.Cells cells -> names.add(cells.role());
                case SeamCases.Sweep sweep ->
                    sweep.profile().forEach(section -> names.add(section.role()));
                case SeamCases.Terminal _ -> {}
              }
            }));

    var roles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    var registered = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    for (String name : names) {
      var role = new Role(new RoleName("seams:" + name), SpatialClass.BODY, Scope.UNSCOPED);
      roles.put(name, role);
      registered.put(role.name().text(), role);
    }

    var extensions = new ArrayList<Site.Extension>();
    for (SeamCases.Element element : each.elements()) {
      extensions.add(
          new Site.Extension(
              element.name(),
              new Place.Position(element.path(), element.line(), element.column()),
              COMPONENT,
              element.kind(),
              Map.of(),
              Map.of()));
    }

    var owns = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    each.owns()
        .forEach((element, listed) -> {
          var full = new TreeSet<String>();
          listed.forEach(role -> full.add(roles.get(role).name().text()));
          owns.put(element, full);
        });

    return new Setup(roles, registered, extensions, owns);
  }

  private static Site site(
      Setup setup, Box bounds, Map<String, Set<String>> owns, List<Box> protections) {
    return new Site(OVERWORLD, bounds, List.of(), setup.extensions(), protections, List.of(), owns);
  }

  // What each element lowers to, by the lowerers that return the case's forms. With no terminals
  // the lowerers return the other forms alone.
  private static List<Lowered> lower(
      SeamCases.Case each,
      Setup setup,
      Box bounds,
      StoredSnapshot snapshot,
      Registry registry,
      boolean terminals) {
    var kinds = new LinkedHashMap<String, Registration>();
    Lowerer lowerer = element -> forms(each, setup, element.name().text(), terminals);
    for (SeamCases.Element element : each.elements()) {
      kinds.putIfAbsent(
          element.kind(),
          new Registration(
              element.kind(),
              COMPONENT,
              List.of(),
              List.of(),
              List.of(),
              new Lowers.Forms(lowerer),
              setup.registered()));
    }

    Map<String, Set<String>> owns = terminals ? setup.owns() : Map.of();
    var site = site(setup, bounds, owns, List.of());
    return Lowering.lower(
        List.copyOf(kinds.values()),
        new Lowering.Inputs(site, snapshot, registry, Map.of(), Map.of(), Map.of()));
  }

  // The API forms of the case's forms for an element, each part of the role its form names.
  private static List<Form> forms(
      SeamCases.Case each, Setup setup, String element, boolean terminals) {
    var forms = new ArrayList<Form>();
    for (SeamCases.Form form : each.forms().getOrDefault(element, List.of())) {
      switch (form) {
        case SeamCases.Solid solid -> {
          var cells = new TreeSet<Position>(Coordinates.BOTTOM_UP);
          box(cells, solid);
          if (cells.stream().anyMatch(each.contents()::containsKey)) {
            // A solid has one part, so a cell the world holds a listed block in is a cell of its
            // own.
            forms.add(cells(each, setup, new ArrayList<>(cells), solid.role()));
          } else {
            forms.add(
                new Form.Solid(
                    new Box(solid.min(), solid.max()), part(setup, solid.role(), PART_BLOCK)));
          }
        }
        case SeamCases.Cells list -> forms.add(cells(each, setup, list.cells(), list.role()));
        case SeamCases.Sweep sweep -> {
          var path = new ArrayList<Anchor>();
          sweep.path().forEach(at -> path.add(new Anchor.At(at)));
          var profile = new ArrayList<Section>();
          sweep
              .profile()
              .forEach(section ->
                  profile.add(
                      new Section(
                          section.across(),
                          section.up(),
                          part(setup, section.role(), PART_BLOCK))));
          forms.add(new Form.Sweep(path, profile));
        }
        case SeamCases.Terminal terminal -> {
          if (terminals) {
            forms.add(new Form.Terminal(terminal.at(), terminal.facing()));
          }
        }
      }
    }

    return forms;
  }

  // A cells form whose part at a cell holds the block the case lists there, or else the part block.
  // The world after the plan holds an element's cell as the element sets it, so a cell the case
  // lists a block in is set to that block.
  private static Form cells(SeamCases.Case each, Setup setup, List<Position> cells, String role) {
    var parts = new LinkedHashMap<Position, Part>();
    for (Position at : cells) {
      parts.put(at, part(setup, role, each.contents().getOrDefault(at, PART_BLOCK)));
    }

    return new Form.Cells(parts);
  }

  private static Part part(Setup setup, String role, String block) {
    return Part.of(setup.roles().get(role), "a", new BlockState(block, Map.of()));
  }

  // The smallest box that holds every cell the forms set before any drop of roles, the position of
  // each terminal and the positions of the contents. The cells of a sweep are the engine's, from a
  // lowering of the case in a box wider than any it names, with no terminal to make an element
  // invalid.
  private Box hull(SeamCases.Case each, Setup setup) {
    var named = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    named.addAll(each.contents().keySet());
    each.forms()
        .values()
        .forEach(forms ->
            forms.forEach(form -> {
              switch (form) {
                case SeamCases.Solid solid -> {
                  named.add(solid.min());
                  named.add(solid.max());
                }
                case SeamCases.Cells cells -> named.addAll(cells.cells());
                case SeamCases.Sweep sweep -> named.addAll(sweep.path());
                case SeamCases.Terminal terminal -> named.add(terminal.at());
              }
            }));

    // A case that names no cell has bounds that hold none, which a site cannot, so it gets one.
    Box around = Boxes.around(named).orElse(new Box(new Position(0, 0, 0), new Position(0, 0, 0)));
    var wide =
        new Box(
            new Position(
                around.min().x() - MARGIN, around.min().y() - MARGIN, around.min().z() - MARGIN),
            new Position(
                around.max().x() + MARGIN, around.max().y() + MARGIN, around.max().z() + MARGIN));
    Registry registry = registry(each);
    StoredSnapshot snapshot = snapshot(each, wide);

    for (Lowered lowered : lower(each, setup, wide, snapshot, registry, false)) {
      named.addAll(assertInstanceOf(Lowered.Composed.class, lowered).cells().keySet());
    }

    return Boxes.around(named).orElse(around);
  }

  // The seam conditions of each kind of the case, taken from its first element.
  private static Conditions conditions(SeamCases.Case each) {
    var seams = new ArrayList<Conditions.Seam>();
    var seen = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (SeamCases.Element element : each.elements()) {
      if (seen.add(element.kind())) {
        for (SeamCases.Condition condition : element.conditions()) {
          seams.add(
              new Conditions.Seam(
                  COMPONENT,
                  element.kind(),
                  new TreeSet<>(condition.kinds()),
                  new TreeSet<>(condition.blocks())));
        }
      }
    }

    return new Conditions(seams, List.of());
  }

  // The registry dump of every block the case uses.
  private static Registry registry(SeamCases.Case each) {
    var blocks = new TreeMap<String, Registry.Family>();
    var names = new TreeSet<String>();
    names.add(AIR);
    names.add(PART_BLOCK);
    names.addAll(each.contents().values());
    for (SeamCases.Element element : each.elements()) {
      element.conditions().forEach(condition -> names.addAll(condition.blocks()));
    }

    var none = new Registry.States(Map.of(), Map.of());
    names.forEach(name -> blocks.put(name, RegistryFixtures.family(none)));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // A stored snapshot of whole chunks that cover the bounds, holding the case's contents and air.
  private static StoredSnapshot snapshot(SeamCases.Case each, Box bounds) {
    long minY = Math.floorDiv(bounds.min().y(), CHUNK) * CHUNK;
    long height = (Math.floorDiv(bounds.max().y() - minY, CHUNK) + 1) * CHUNK;
    int cx = Math.toIntExact(Math.floorDiv(bounds.min().x(), CHUNK));
    int cz = Math.toIntExact(Math.floorDiv(bounds.min().z(), CHUNK));
    int countX = Math.toIntExact(Math.floorDiv(bounds.max().x(), CHUNK)) - cx + 1;
    int countZ = Math.toIntExact(Math.floorDiv(bounds.max().z(), CHUNK)) - cz + 1;

    var chunks = new ArrayList<SnapshotChunk>();
    for (int z = cz; z < cz + countZ; z++) {
      for (int x = cx; x < cx + countX; x++) {
        chunks.add(chunk(each, x, z, minY, height));
      }
    }

    return new StoredSnapshot(
        OVERWORLD, 0, minY, height, new Snapshot.Area(cx, cz, countX, countZ), chunks);
  }

  private static SnapshotChunk chunk(SeamCases.Case each, int cx, int cz, long minY, long height) {
    var palette = new ArrayList<Content>();
    var runs = new ArrayList<SnapshotChunk.Run>();
    int previous = -1;
    long count = 0;

    for (long y = minY; y < minY + height; y++) {
      for (int z = 0; z < CHUNK; z++) {
        for (int x = 0; x < CHUNK; x++) {
          var at = new Position((long) cx * CHUNK + x, y, (long) cz * CHUNK + z);
          Content content =
              new Content.Plain(each.contents().getOrDefault(at, AIR), Map.<String, String>of());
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
      }
    }

    runs.add(new SnapshotChunk.Run(previous, count));

    return new SnapshotChunk.Ok(new ChunkPos(cx, cz), palette, runs);
  }
}

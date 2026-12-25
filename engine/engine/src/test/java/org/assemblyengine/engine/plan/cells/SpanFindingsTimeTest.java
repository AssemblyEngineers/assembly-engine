package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// Judges an element of 400,000 cells with 30,000 boxes of spans and 30,000 of carriers in time
/// that a test of every cell against every box would exceed several times over, and one with 40,000
/// bridges in time that comparing what each claims with what every other claims would exceed. The
/// sizes are four and ten times those of a long road, since at its size such a product takes only
/// seconds and no time limit tells the two apart on a loaded machine. A third element of 45,000
/// cells has 100 elements that all claim every one, so that work for each pair and cell would show.
class SpanFindingsTimeTest {
  private static final String COMPONENT = "fixture.spans";
  private static final Role BODY =
      new Role(new RoleName("spans:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Part STONE = Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()));

  private static final int ROWS = 400;
  private static final int COLUMNS = 1000;
  private static final int BOXES = 30_000;
  // The boxes of a column are laid end to end, each this many rows long.
  private static final int LENGTH = 13;
  // A column holds this many stretches end to end, so the bridges cover the whole element.
  private static final int STRETCH = 10;
  private static final int BRIDGES = COLUMNS * ROWS / STRETCH;
  private static final int POSTS = 100;

  // Seconds, where the lowering and the judging take a few and the product over a minute.
  private static final Duration LIMIT = Duration.ofSeconds(30);
  // Seconds, where the judging by groups takes one or two and pair by pair and cell by cell some
  // 30.
  private static final Duration GROUPED_LIMIT = Duration.ofSeconds(10);

  private static Box box(long x0, long y0, long z0, long x1, long y1, long z1) {
    return new Box(new Position(x0, y0, z0), new Position(x1, y1, z1));
  }

  private static Site.Extension element(String name) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, name, Map.of(), Map.of());
  }

  private static Registration kind(String name, List<Form> forms) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);

    return new Registration(
        name, COMPONENT, List.of(), List.of(), List.of(), new Lowers.Forms(_ -> forms), roles);
  }

  @Test
  void aLongElementWithManySpansAndCarriersIsNotJudgedCellByBox() {
    var deck = new ArrayList<Form>();
    deck.add(new Form.Solid(box(0, 1, 0, COLUMNS - 1, 1, ROWS - 1), STONE));
    var pier = new ArrayList<Form>();
    pier.add(new Form.Solid(box(0, 3, 0, 0, 3, 0), STONE));
    for (int i = 0; i < BOXES; i++) {
      long x = i % COLUMNS;
      long z = (long) (i / COLUMNS) * LENGTH;
      deck.add(new Form.Span(box(x, 1, z, x, 1, z + LENGTH - 1), "stretch " + i));
      // Each carrier holds the first cell of one span and nothing else.
      pier.add(new Form.Carrier(new Name("deck"), box(x, 1, z, x, 1, z)));
    }

    List<Finding> findings = judgeInTime(deck, pier);

    assertEquals(BOXES, findings.size());
    assertEquals(
        List.of(LENGTH - 1),
        findings.stream().map(finding -> finding.cells().listed().size()).distinct().toList());
  }

  @Test
  void aLongElementWithManyBridgesThatDoNotOverlapIsNotJudgedPairByPair() {
    var deck = new ArrayList<Form>();
    deck.add(new Form.Solid(box(0, 1, 0, COLUMNS - 1, 1, ROWS - 1), STONE));
    deck.add(new Form.Span(box(0, 1, 0, COLUMNS - 1, 1, ROWS - 1), "all of it"));

    // Each bridge carries its own stretch of a column, but one that is the first one's copy.
    var bridges = new ArrayList<Lowered>();
    for (int i = 0; i < BRIDGES; i++) {
      bridges.add(bridge("bridge_" + i, i, 3));
    }
    bridges.add(bridge("copy", 0, 2));

    List<Finding> findings = judgeBesideInTime(LIMIT, deck, bridges);

    assertEquals(
        List.of("bridge_0", "copy"),
        findings.stream().map(finding -> ((Finding.Named) finding).name()).toList());
  }

  @Test
  void manyElementsThatEachCarryTheWholeDeckAreNotComparedCellByCellForEveryPair() {
    // At a tenth of this many cells, work for each pair and cell takes only a few seconds.
    Box whole = box(0, 1, 0, 149, 1, 299);
    var deck = new ArrayList<Form>();
    deck.add(new Form.Solid(whole, STONE));
    deck.add(new Form.Span(whole, "all of it"));
    var posts = new ArrayList<Lowered>();
    for (int i = 0; i < POSTS; i++) {
      posts.add(carrying("post_" + i, new Position(i, 3, 0), whole));
    }

    List<Finding> findings = judgeBesideInTime(GROUPED_LIMIT, deck, posts);

    assertEquals(POSTS * (POSTS - 1), findings.size());
    assertEquals(
        List.of(45_000L),
        findings.stream()
            .map(finding -> finding.cells().listed().size() + finding.cells().omitted())
            .distinct()
            .toList());
  }

  private static List<Finding> judgeBesideInTime(
      Duration limit, List<Form> deck, List<Lowered> bridges) {
    return assertTimeoutPreemptively(
        limit,
        () -> {
          var lowered = new ArrayList<>(lower(List.of(kind("deck", deck))));
          lowered.addAll(bridges);
          return judge(lowered);
        });
  }

  // What a bridge lowers to: one stone cell at the height given, which it owns, and a carrier of
  // the stretch of the deck that the index gives.
  private static Lowered bridge(String name, int index, int height) {
    long x = index % COLUMNS;
    long z = (long) (index / COLUMNS) * STRETCH;

    return carrying(
        name, new Position(x, height, index / COLUMNS), box(x, 1, z, x, 1, z + STRETCH - 1));
  }

  // What an element lowers to that sets one stone cell, which it owns, and carries the box of the
  // deck.
  private static Lowered carrying(String name, Position stone, Box stretch) {
    var owner = new PlanCell.Owner(name, new PlanCell.Role("spans:body", "body", false));
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    cells.put(
        stone,
        new Lowered.SetCell(
            "minecraft:stone",
            Map.of(),
            Optional.of(owner),
            Lowered.Standing.STRUCTURE,
            Optional.empty()));
    Form carrier = new Form.Carrier(new Name("deck"), stretch);

    return new Lowered.Composed(
        element(name),
        cells,
        false,
        Collections.emptySortedSet(),
        false,
        Lowered.GuardedFill.NONE,
        false,
        false,
        Lowered.Carrying.of(List.of(carrier), _ -> true, Collections.emptySortedSet()));
  }

  private static List<Finding> judgeInTime(List<Form> deck, List<Form> pier) {
    return assertTimeoutPreemptively(
        LIMIT, () -> judge(lower(List.of(kind("deck", deck), kind("pier", pier)))));
  }

  // Lowers an element of each kind, named as its kind is.
  private static List<Lowered> lower(List<Registration> kinds) {
    Box bounds = box(0, 0, 0, COLUMNS - 1, 3, ROWS - 1);
    List<Site.Extension> elements = kinds.stream().map(kind -> element(kind.name())).toList();
    var site =
        new Site(
            "minecraft:overworld", bounds, List.of(), elements, List.of(), List.of(), Map.of());
    var inputs =
        new Lowering.Inputs(
            site, PlanData.airChunk(), PlanData.registry(), Map.of(), Map.of(), Map.of());

    return Lowering.lower(kinds, inputs);
  }

  // Judges the spans of what the elements lowered to as the cell planner does.
  private static List<Finding> judge(List<Lowered> lowered) {
    var composition =
        Composition.of(
            PlanData.registry(),
            Map.of(),
            Map.of(),
            List.of(),
            Lowered.composed(lowered),
            new PartPayloads(PlanData.registry(), Map.of(), Map.of()));
    var setting = new SettingElements(composition);
    Lowered.composed(lowered).forEach(setting::add);
    var places = new TreeMap<String, Place.Position>();
    lowered.forEach(one -> places.put(one.element().name(), one.element().place()));

    return new SpanFindings(setting).findings(lowered, Set.of(), Set.of(), places);
  }
}

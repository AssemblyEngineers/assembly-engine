package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PartPayloads;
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
import org.junit.jupiter.api.Test;

/// Judges an element of 400,000 cells with 30,000 boxes of spans and 30,000 of carriers in time
/// that a test of every cell against every box would exceed several times over. The sizes are four
/// and ten times those of a long road, since at its size such a product takes only seconds and no
/// time limit tells the two apart on a loaded machine.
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

  // Seconds, where the lowering and the judging take a few and the product over a minute.
  private static final Duration LIMIT = Duration.ofSeconds(30);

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

  private static List<Finding> judgeInTime(List<Form> deck, List<Form> pier) {
    return assertTimeoutPreemptively(LIMIT, () -> judge(deck, pier));
  }

  // Lowers the two elements and judges their spans as the cell planner does.
  private static List<Finding> judge(List<Form> deck, List<Form> pier) {
    Box bounds = box(0, 0, 0, COLUMNS - 1, 3, ROWS - 1);
    List<Site.Extension> elements = List.of(element("deck"), element("pier"));
    var site =
        new Site(
            "minecraft:overworld", bounds, List.of(), elements, List.of(), List.of(), Map.of());
    var inputs =
        new Lowering.Inputs(
            site, PlanData.airChunk(), PlanData.registry(), Map.of(), Map.of(), Map.of());
    List<Lowered> lowered = Lowering.lower(List.of(kind("deck", deck), kind("pier", pier)), inputs);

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
    elements.forEach(element -> places.put(element.name(), element.place()));

    return new SpanFindings(setting).uncarried(lowered, Set.of(), Set.of(), places);
  }
}

package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// An element of a data-only kind lowers to no cell and is marked data-only, without any component
/// code being called, while an element whose lowerer gives no forms sets no cell and is not.
class DataOnlyLoweringTest {
  private static final String COMPONENT = "fixture.data";
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(7, 7, 7));

  private static Registration registration(String kind, Lowers lowers) {
    return new Registration(
        kind, COMPONENT, List.of(), List.of(), List.of(), lowers, new TreeMap<String, Role>());
  }

  private static Lowered lowered(String kind, Lowers lowers) {
    var element =
        new Site.Extension(
            "element", new Place.Position("element.ae", 1, 1), COMPONENT, kind, Map.of(), Map.of());
    var site =
        new Site("minecraft:overworld", BOUNDS, List.of(), List.of(element), List.of(), List.of());

    return TestLowering.lower(
            site, List.of(registration(kind, lowers)), PlanData.airChunk(), PlanData.registry())
        .getFirst();
  }

  @Test
  void anElementOfADataOnlyKindSetsNoCellAndIsMarkedDataOnly() {
    var composed =
        assertInstanceOf(Lowered.Composed.class, lowered("landform", new Lowers.DataOnly()));

    assertEquals(Map.of(), composed.cells());
    assertTrue(composed.dataOnly());
  }

  @Test
  void anElementWhoseLowererGivesNoFormsSetsNoCellAndIsNotMarkedDataOnly() {
    Lowerer none = _ -> List.of();
    var composed =
        assertInstanceOf(Lowered.Composed.class, lowered("slab", new Lowers.Forms(none)));

    assertEquals(Map.of(), composed.cells());
    assertFalse(composed.dataOnly());
  }

  @Test
  void aDataOnlyKindGivesNoFormsWithoutReadingTheElement() throws Exception {
    var registration = registration("landform", new Lowers.DataOnly());

    // A lowerer would be handed this element, and a null one is refused by any that reads it.
    assertEquals(List.of(), registration.lower(null));
    assertTrue(registration.isDataOnly());
    assertFalse(registration.isPartKind());
  }

  @Test
  void aKindWithALowererIsNotDataOnly() {
    Lowerer none = _ -> List.of();

    assertFalse(registration("slab", new Lowers.Forms(none)).isDataOnly());
  }
}

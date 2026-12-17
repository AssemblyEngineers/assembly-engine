package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Lowers the elements of a design with the component of the `shapes-elements` fixture, whose
/// lowerers read through a list of element names and through an optional element member the design
/// leaves out, by the class files of a loaded jar. The lowerers check what they read themselves, so
/// an element that is lowered read as the contract has it, and the cases that go about the failure
/// of an absent member in every way a lowerer can are each refused with `dependency` alone.
class ElementListsComponentTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "components", "shapes-elements");
  private static final StoredSnapshot SNAPSHOT =
      new StoredSnapshot(
          "minecraft:overworld",
          0,
          0,
          16,
          new Snapshot.Area(0, 0, 1, 1),
          List.of(
              new SnapshotChunk.Ok(
                  new ChunkPos(0, 0),
                  List.of(PlanData.STONE, PlanData.AIR),
                  List.of(new SnapshotChunk.Run(0, 512), new SnapshotChunk.Run(1, 256 * 14)))));
  private static final String DESIGN =
      """
      road north_road {}
      road east_road {}
      road south_road {}
      junction hub { arms = [north_road, east_road] spur = south_road }
      junction lone { arms = [] }
      junction twin { arms = [north_road, north_road] }
      junction bad { arms = [north_road, ghost] }
      plain p1 {}
      catching p2 {}
      refusing p3 {}
      nulling p4 {}
      checked p5 {}
      erroring p6 {}
      foreign p7 {}
      checking p8 {}
      follower f1 { from = p1 }
      follower f2 { from = p7 }
      follower f3 { from = p8 }
      """;

  private static Map<String, Lowered> lowered() throws Exception {
    var load = ComponentRegistry.load(FIXTURE);
    var loaded = (Loaded) assertInstanceOf(Outcome.Done.class, load, load.toString()).value();

    String site =
        "site test { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\"fixture.elements\"] }";
    Kinds kinds = loaded.kinds();
    var compiled =
        TestSites.compile(
            Map.of(
                "site.ae", site.getBytes(StandardCharsets.UTF_8),
                "design.ae", DESIGN.getBytes(StandardCharsets.UTF_8)),
            kinds);
    var bound = (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();

    var results = new TreeMap<String, Lowered>();
    for (Lowered each :
        TestLowering.lower(bound, loaded.registrations(), SNAPSHOT, PlanData.registry())) {
      results.put(each.element().name(), each);
    }
    return results;
  }

  private static String outcome(Lowered each) {
    if (each instanceof Lowered.Unresolved unresolved) {
      return "AE3003 " + unresolved.causes().getFirst().text();
    }
    return "lowered";
  }

  @Test
  void aListOfElementNamesIsReadByIndexThroughTheProxyAndEachRoadIsLoweredBeforeTheJunction()
      throws Exception {
    Map<String, Lowered> lowered = lowered();

    // The lowerer of each junction checks the count, the names, a facet and a feature of every road
    // of its list, a repeated name, the optional spur, and the argument errors; a wrong read would
    // end the plan with its own failure.
    for (String name : List.of("north_road", "east_road", "south_road", "hub", "lone", "twin")) {
      assertEquals("lowered", outcome(lowered.get(name)), name);
    }
  }

  @Test
  void oneBadNameInAListStopsTheLowererWithUnknownRead() throws Exception {
    assertEquals(
        Set.of(Cause.UNKNOWN_READ),
        assertInstanceOf(Lowered.Unresolved.class, lowered().get("bad")).causes());
  }

  @Test
  void aLowererThatReadsThroughAnAbsentElementIsRefusedWithDependencyHoweverItGoesAboutTheFailure()
      throws Exception {
    Map<String, Lowered> lowered = lowered();

    // Plain lets the failure propagate, catching returns forms, refusing throws a refusal, nulling
    // returns null, checked throws a checked exception, erroring throws an error and foreign
    // returns a part of a role its component did not register.
    for (String name : List.of("p1", "p2", "p3", "p4", "p5", "p6", "p7")) {
      assertEquals("AE3003 dependency", outcome(lowered.get(name)), name);
    }
  }

  @Test
  void aLowererThatTestsHasBeforeItReadsIsLoweredAndTheElementsThatReadItFollowIt()
      throws Exception {
    Map<String, Lowered> lowered = lowered();

    assertEquals("lowered", outcome(lowered.get("p8")));
    assertEquals("lowered", outcome(lowered.get("f3")));
  }

  @Test
  void anElementThatReadsARefusedElementGetsDependencyWithoutItsLowererBeingCalled()
      throws Exception {
    Map<String, Lowered> lowered = lowered();

    assertEquals("AE3003 dependency", outcome(lowered.get("f1")));
    assertEquals("AE3003 dependency", outcome(lowered.get("f2")));
  }
}

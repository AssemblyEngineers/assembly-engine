package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins what the engine does with a member the kind declares as optional and the design left out:
/// an element member has no publisher, so a read through it adds no dependency and the lowerer is
/// called with the others that are ready, in the phase its declared reads give, and a typed read of
/// any other absent member is an error of the lowerer that ends the plan.
class OptionalMembersLoweringTest {
  private static final String COMPONENT = "fixture.optional";
  private static final Role BODY =
      new Role(new RoleName("optional:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Part STONE_PART =
      Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()));
  private static final Name ON_NAME = new Name("on");
  private static final Name LEVEL_NAME = new Name("level");
  private static final Name SPEED_NAME = new Name("speed");
  private static final Member OPTIONAL_ON = Member.optional(ON_NAME, Member.Type.ELEMENT);
  private static final Read LEVEL_OF_ON = new Read.OfFeature(ON_NAME, LEVEL_NAME);
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(31, 15, 15));
  private static final StoredSnapshot SNAPSHOT =
      new StoredSnapshot(
          "minecraft:overworld",
          0,
          0,
          16,
          new Snapshot.Area(0, 0, 2, 1),
          List.of(
              new SnapshotChunk.Ok(
                  new ChunkPos(0, 0),
                  List.of(PlanData.STONE, PlanData.AIR),
                  List.of(new SnapshotChunk.Run(0, 512), new SnapshotChunk.Run(1, 256 * 14))),
              PlanData.unsafe(1, 0)));

  /// The names of the elements whose lowerer the engine called, in the order it called them.
  private final List<String> called = new ArrayList<>();

  private Registration kind(
      String name, List<Member> members, List<Member> features, List<Read> reads, Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);

    Lowerer noting =
        element -> {
          called.add(element.name().text());
          return lowerer.lower(element);
        };
    return new Registration(
        name, COMPONENT, members, features, reads, new Lowers.Forms(noting), roles);
  }

  private static Site.Extension element(
      String name, String kind, Map<String, Site.MemberValue> members) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, members, Map.of());
  }

  private static Map<String, Lowered> lower(List<Site.Extension> elements, Registration... kinds) {
    var site = new Site("minecraft:overworld", BOUNDS, List.of(), elements, List.of(), List.of());

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element :
        TestLowering.lower(site, List.of(kinds), SNAPSHOT, PlanData.registry())) {
      lowered.put(element.element().name(), element);
    }
    return lowered;
  }

  private Registration plinth() {
    return kind(
        "plinth",
        List.of(),
        List.of(new Member(LEVEL_NAME, Member.Type.INTEGER)),
        List.of(),
        _ ->
            List.of(
                new Form.Solid(new Box(new Position(0, 0, 0), new Position(0, 0, 0)), STONE_PART),
                new Form.Feature(LEVEL_NAME, new Value.OfInteger(4))));
  }

  /// A kind whose optional `on` is read for a feature when the design gave it.
  private Registration statue() {
    return kind(
        "statue",
        List.of(OPTIONAL_ON),
        List.of(),
        List.of(LEVEL_OF_ON),
        element -> {
          long y =
              element.has(ON_NAME)
                  ? ((Value.OfInteger) element.feature(ON_NAME, LEVEL_NAME)).integer()
                  : 9;
          return List.of(
              new Form.Solid(new Box(new Position(1, y, 0), new Position(1, y, 0)), STONE_PART));
        });
  }

  @Test
  void anOptionalElementMemberTheDesignLeftOutAddsNoDependency() {
    Map<String, Lowered> lowered =
        lower(
            List.of(element("a", "statue", Map.of()), element("m", "plinth", Map.of())),
            plinth(),
            statue());

    // `a` waits for nothing, so it is the first ready element and `m` follows in name order.
    assertEquals(List.of("a", "m"), called);
    var cells = assertInstanceOf(Lowered.Composed.class, lowered.get("a")).cells();
    assertEquals(List.of(new Position(1, 9, 0)), List.copyOf(cells.keySet()));
  }

  @Test
  void theSameMemberTheDesignGaveIsAPublisherTheElementWaitsFor() {
    Map<String, Lowered> lowered =
        lower(
            List.of(
                element("a", "statue", Map.of("on", new Site.MemberValue.ElementValue("m"))),
                element("m", "plinth", Map.of())),
            plinth(),
            statue());

    assertEquals(List.of("m", "a"), called);
    var cells = assertInstanceOf(Lowered.Composed.class, lowered.get("a")).cells();
    assertEquals(List.of(new Position(1, 4, 0)), List.copyOf(cells.keySet()));
  }

  @Test
  void aKindThatDeclaresAComposedReadThroughAnOptionalMemberIsInPhaseTwoWhenTheBlockLeavesItOut() {
    var shell =
        kind(
            "shell",
            List.of(Member.optional(ON_NAME, Member.Type.ELEMENT)),
            List.of(),
            List.of(new Read.OfComposedFacet(ON_NAME, BODY.name())),
            _ -> List.of());

    lower(
        List.of(element("a", "shell", Map.of()), element("z", "plinth", Map.of())),
        plinth(),
        shell);

    // `a` sorts first, but its kind reads a composed facet, so it is lowered after phase one.
    assertEquals(List.of("z", "a"), called);
  }

  @Test
  void aTypedReadOfAnAbsentOptionalMemberEndsThePlanWithTheLowerersError() {
    var drive =
        kind(
            "drive",
            List.of(Member.optional(SPEED_NAME, Member.Type.INTEGER)),
            List.of(),
            List.of(),
            element -> {
              element.integer(SPEED_NAME);
              return List.of();
            });

    var thrown =
        assertThrows(
            IllegalStateException.class,
            () -> lower(List.of(element("a", "drive", Map.of())), drive));

    assertEquals("drive has no value for the optional member speed", thrown.getMessage());
    assertEquals(List.of("a"), called);
  }

  @Test
  void aLowererThatTestsHasBeforeItReadsIsLoweredWhetherOrNotTheDesignGaveTheMember() {
    var drive =
        kind(
            "drive",
            List.of(Member.optional(SPEED_NAME, Member.Type.INTEGER)),
            List.of(),
            List.of(),
            element -> {
              long x = element.has(SPEED_NAME) ? element.integer(SPEED_NAME) : 0;
              return List.of(
                  new Form.Solid(
                      new Box(new Position(x, 0, 0), new Position(x, 0, 0)), STONE_PART));
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(
                element("a", "drive", Map.of()),
                element("b", "drive", Map.of("speed", new Site.MemberValue.IntegerValue(8)))),
            drive);

    assertEquals(
        List.of(new Position(0, 0, 0)),
        List.copyOf(assertInstanceOf(Lowered.Composed.class, lowered.get("a")).cells().keySet()));
    assertEquals(
        List.of(new Position(8, 0, 0)),
        List.copyOf(assertInstanceOf(Lowered.Composed.class, lowered.get("b")).cells().keySet()));
  }
}

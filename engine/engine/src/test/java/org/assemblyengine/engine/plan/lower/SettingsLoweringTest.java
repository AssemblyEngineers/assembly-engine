package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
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

/// Pins what lowering does when a lowerer reads a required setting the site wrote no block for: the
/// element is refused with the setting and its group, whatever the lowerer does after the read, the
/// elements that read what it publishes are refused for it, and the plan goes on. A lowerer that
/// fails some other way still ends the plan.
class SettingsLoweringTest {
  private static final String COMPONENT = "fixture.settings";
  private static final Role BODY =
      new Role(new RoleName("settings:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Part STONE = Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()));
  private static final Name RADIUS = new Name("min_radius");
  private static final Name SPARE = new Name("spare");
  private static final Name LEVEL = new Name("level");
  private static final Name ON = new Name("on");
  private static final Name BESIDE = new Name("beside");
  private static final String NAMED = "min_radius in settings transport";
  private static final SettingsDeclaration GROUP =
      new SettingsDeclaration(
          new Name("transport"),
          List.of(
              Member.required(RADIUS, Member.Type.INTEGER),
              Member.optional(SPARE, Member.Type.INTEGER)));
  private static final GroupSettings NO_BLOCK =
      new GroupSettings(Map.of(COMPONENT, GROUP), Map.of());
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

  private static Form cell(long x) {
    return new Form.Solid(new Box(new Position(x, 1, 0), new Position(x, 1, 0)), STONE);
  }

  private static Registration kind(
      String name, List<Member> features, List<Read> reads, Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    return new Registration(
        name, COMPONENT, List.of(), features, reads, new Lowers.Forms(lowerer), roles);
  }

  private static Site.Extension element(
      String name, String kind, Map<String, Site.MemberValue> members) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, members, Map.of());
  }

  private static Map<String, Lowered> lower(
      GroupSettings settings, List<Site.Extension> elements, Registration... kinds) {
    var site = new Site("minecraft:overworld", BOUNDS, List.of(), elements, List.of(), List.of());
    var inputs =
        new Lowering.Inputs(
            site, SNAPSHOT, PlanData.registry(), Map.of(), Map.of(), Map.of(), settings);

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered each : Lowering.lower(List.of(kinds), inputs)) {
      lowered.put(each.element().name(), each);
    }
    return lowered;
  }

  private static void refusedForRadius(Lowered lowered) {
    var unresolved = assertInstanceOf(Lowered.Unresolved.class, lowered);
    assertEquals(Set.of(Cause.MISSING_SETTING), unresolved.causes());
    assertEquals(NAMED, unresolved.reason());
  }

  /// A kind with an optional element member, which the elements of these tests leave out.
  private static Registration beside(Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    return new Registration(
        "beside",
        COMPONENT,
        List.of(Member.optional(BESIDE, Member.Type.ELEMENT)),
        List.of(),
        List.of(),
        new Lowers.Forms(lowerer),
        roles);
  }

  /// Makes a read that refuses the element and carries on after the exception it throws.
  private static void swallowed(Runnable read) {
    try {
      read.run();
    } catch (IllegalStateException absent) {
      // The read has refused the element already, and what comes next is up to the component.
    }
  }

  private static Lowerer readThen(Lowerer after) {
    return element -> {
      try {
        element.setting(RADIUS).integer();
      } catch (IllegalStateException absent) {
        // The read has refused the element already, and what comes next is up to the component.
      }
      return after.lower(element);
    };
  }

  @Test
  void aLowererThatLetsTheExceptionOfARequiredReadLeaveItRefusesTheElement() {
    Registration reads =
        kind(
            "reads",
            List.of(),
            List.of(),
            element -> {
              element.setting(RADIUS).integer();
              return List.of(cell(0));
            });

    Map<String, Lowered> lowered = lower(NO_BLOCK, List.of(element("a", "reads", Map.of())), reads);

    refusedForRadius(lowered.get("a"));
  }

  @Test
  void aLowererThatCatchesTheExceptionAndGivesFormsIsRefusedAllTheSame() {
    Registration catching = kind("catching", List.of(), List.of(), readThen(_ -> List.of(cell(0))));

    Map<String, Lowered> lowered =
        lower(NO_BLOCK, List.of(element("a", "catching", Map.of())), catching);

    refusedForRadius(lowered.get("a"));
  }

  @Test
  void whatTheLowererDoesAfterTheReadChangesNothingOfTheRefusal() {
    Registration unchecked =
        kind(
            "unchecked",
            List.of(),
            List.of(),
            readThen(_ -> {
              throw new IllegalArgumentException("another");
            }));
    Registration refusing =
        kind(
            "refusing",
            List.of(),
            List.of(),
            readThen(_ -> {
              throw new LoweringRefusal("a message of the component's own");
            }));
    Registration failing =
        kind(
            "failing",
            List.of(),
            List.of(),
            readThen(_ -> {
              throw new AssertionError("an error");
            }));
    Registration nothing = kind("nothing", List.of(), List.of(), readThen(_ -> null));

    Map<String, Lowered> lowered =
        lower(
            NO_BLOCK,
            List.of(
                element("a", "unchecked", Map.of()),
                element("b", "refusing", Map.of()),
                element("c", "failing", Map.of()),
                element("d", "nothing", Map.of())),
            unchecked,
            refusing,
            failing,
            nothing);

    // A refusal of the lowerer's own is not the element's cause: the setting is.
    refusedForRadius(lowered.get("a"));
    refusedForRadius(lowered.get("b"));
    refusedForRadius(lowered.get("c"));
    refusedForRadius(lowered.get("d"));
  }

  // A read of an element member the design left out and a read of a required setting the site wrote
  // no block for both refuse the element, and the first of them stands whichever the lowerer does
  // after it.
  @Test
  void anElementRefusedFirstByAnAbsentElementMemberKeepsTheDependencyWhenAMissingSettingFollows() {
    Registration memberFirst =
        beside(element -> {
          swallowed(() -> element.element(BESIDE));
          swallowed(() -> element.setting(RADIUS).integer());
          return List.of(cell(0));
        });

    Map<String, Lowered> lowered =
        lower(NO_BLOCK, List.of(element("a", "beside", Map.of())), memberFirst);

    var unresolved = assertInstanceOf(Lowered.Unresolved.class, lowered.get("a"));
    assertEquals(Set.of(Cause.DEPENDENCY), unresolved.causes());
  }

  @Test
  void anElementRefusedFirstByAMissingSettingKeepsItWhenAnAbsentElementMemberFollows() {
    Registration settingFirst =
        beside(element -> {
          swallowed(() -> element.setting(RADIUS).integer());
          swallowed(() -> element.element(BESIDE));
          return List.of(cell(0));
        });

    Map<String, Lowered> lowered =
        lower(NO_BLOCK, List.of(element("a", "beside", Map.of())), settingFirst);

    refusedForRadius(lowered.get("a"));
  }

  @Test
  void anElementThatReadsWhatARefusedElementPublishesIsRefusedForTheDependency() {
    Registration route =
        kind(
            "route",
            List.of(Member.required(LEVEL, Member.Type.INTEGER)),
            List.of(),
            element -> {
              long radius = element.setting(RADIUS).integer();
              return List.of(cell(0), new Form.Feature(LEVEL, new Value.OfInteger(radius)));
            });
    Registration follower =
        kind(
            "follower",
            List.of(),
            List.of(new Read.OfFeature(ON, LEVEL)),
            element -> List.of(cell(2)));

    Map<String, Lowered> lowered =
        lower(
            NO_BLOCK,
            List.of(
                element("r", "route", Map.of()),
                element("f", "follower", Map.of("on", new Site.MemberValue.ElementValue("r")))),
            route,
            follower);

    refusedForRadius(lowered.get("r"));
    var dependent = assertInstanceOf(Lowered.Unresolved.class, lowered.get("f"));
    assertEquals(Set.of(Cause.DEPENDENCY), dependent.causes());
  }

  @Test
  void withTheBlockWrittenTheSameLowerersAreNotRefused() {
    Registration route =
        kind(
            "route",
            List.of(),
            List.of(),
            element -> {
              element.setting(RADIUS).integer();
              return List.of(cell(0));
            });
    var written =
        new GroupSettings(
            Map.of(COMPONENT, GROUP),
            Map.of(
                "transport",
                new Site.Settings(
                    "transport",
                    COMPONENT,
                    Map.of("min_radius", new Site.MemberValue.IntegerValue(3)))));

    Map<String, Lowered> lowered = lower(written, List.of(element("r", "route", Map.of())), route);

    assertInstanceOf(Lowered.Composed.class, lowered.get("r"));
  }

  @Test
  void aLowererThatFailsWithoutReadingARequiredSettingStillEndsThePlan() {
    Registration failing =
        kind(
            "failing",
            List.of(),
            List.of(),
            element -> {
              throw new IllegalArgumentException("a fault of the component");
            });

    var thrown =
        assertThrows(
            IllegalArgumentException.class,
            () -> lower(NO_BLOCK, List.of(element("a", "failing", Map.of())), failing));

    assertEquals("a fault of the component", thrown.getMessage());
  }

  @Test
  void theExceptionOfAnOptionalSettingTheSiteLeftOutIsNoRefusalAndEndsThePlan() {
    Registration reads =
        kind(
            "reads",
            List.of(),
            List.of(),
            element -> {
              element.setting(SPARE).integer();
              return List.of(cell(0));
            });

    assertThrows(
        IllegalStateException.class,
        () -> lower(NO_BLOCK, List.of(element("a", "reads", Map.of())), reads));
  }

  @Test
  void effectiveSettingsAndInheritedFieldsUseExplicitValuesBeforeDefaults() {
    var height = Member.optional(LEVEL, Member.Type.INTEGER);
    var grade = Member.optional(Member.number(new Name("grade")));
    var mode = Member.optional(Member.choice(new Name("mode"), "low", "high"));
    var settings = effectiveGroup(height, grade, mode);
    var kind = inheritingKind(height, grade, mode);
    var omitted =
        element(
            "a", "inherit", Map.of("rows", new Site.MemberValue.RecordsValue(List.of(Map.of()))));

    var empty = new GroupSettings(Map.of(COMPONENT, settings), Map.of());
    assertReadAt(empty, omitted, kind, 5);

    var block =
        new Site.Settings(
            "transport",
            COMPONENT,
            Map.of(
                "level", new Site.MemberValue.IntegerValue(6),
                "mode", new Site.MemberValue.ChoiceValue("low")));
    var written = new GroupSettings(Map.of(COMPONENT, settings), Map.of("transport", block));
    assertReadAt(written, omitted, kind, 8);

    var override =
        element(
            "b",
            "inherit",
            Map.of(
                "level",
                new Site.MemberValue.IntegerValue(9),
                "rows",
                new Site.MemberValue.RecordsValue(
                    List.of(Map.of("edge", new Site.MemberValue.ChoiceValue("high"))))));
    assertReadAt(written, override, kind, 10);
  }

  /// Declares each scalar fallback once.
  private static SettingsDeclaration effectiveGroup(Member height, Member grade, Member mode) {
    var presentation =
        new MemberPresentation.Kind(
            List.of(
                height.withPresentation(MemberPresentation.builder().defaultValue(4L).build()),
                grade.withPresentation(
                    MemberPresentation.builder().defaultValue(new Rational(3, 2)).build()),
                mode.withPresentation(MemberPresentation.builder().defaultValue("high").build())),
            List.of());
    return new SettingsDeclaration(new Name("transport"), List.of(height, grade, mode))
        .withPresentation(presentation);
  }

  /// Reads a height, an exact setting default, and an inherited choice with opposite word order.
  private static Registration inheritingKind(Member height, Member grade, Member mode) {
    var edge = Member.optional(Member.choice(new Name("edge"), "high", "low"));
    var rows = Member.records(new Name("rows"), edge);
    var presentedRows =
        rows.withPresentation(MemberPresentation.builder().build())
            .withFields(
                edge.withPresentation(MemberPresentation.builder().inherits(mode.name()).build()));
    var presentation =
        new MemberPresentation.Kind(
            List.of(
                presentedRows,
                height.withPresentation(
                    MemberPresentation.builder().inherits(height.name()).build())),
            List.of());
    Lowerer reader =
        element -> {
          var setting = element.setting(grade.name());
          assertEquals(false, setting.has());
          assertEquals(new Rational(3, 2), setting.numberOrDefault());
          assertThrows(IllegalArgumentException.class, setting::integerOrDefault);

          var row = element.record(rows.name(), 0);
          return List.of(
              cell(
                  element.integerOrSetting(height)
                      + setting.numberOrDefault().floor()
                      + row.choiceOrSetting(edge)));
        };
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    return new Registration(
        "inherit",
        COMPONENT,
        List.of(height, rows),
        List.of(),
        List.of(),
        new Lowers.Forms(reader),
        roles,
        presentation);
  }

  /// Verifies the read through the actual lowered cell rather than directly calling the lowerer.
  private static void assertReadAt(
      GroupSettings settings, Site.Extension element, Registration kind, long x) {
    var result = lower(settings, List.of(element), kind);
    var lowered = assertInstanceOf(Lowered.Composed.class, result.get(element.name()));
    assertEquals(Set.of(new Position(x, 1, 0)), lowered.cells().keySet());
  }
}

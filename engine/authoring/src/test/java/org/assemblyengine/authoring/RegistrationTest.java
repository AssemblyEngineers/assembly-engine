package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Pick;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.SurveyDeclaration;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.engine.solve.PartClasses;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// A part registers once, and its declarations are held in component and name order.
class RegistrationTest {
  static final List<String> CALLS = new ArrayList<>();
  static AuthoringRegistry kept;
  private static final Tool TOOL =
      new Tool() {
        @Override
        public Session begin(Element element) {
          throw new UnsupportedOperationException();
        }

        @Override
        public Session scratch(Name kind, Name element) {
          throw new UnsupportedOperationException();
        }
      };

  @BeforeEach
  void forget() {
    CALLS.clear();
    kept = null;
  }

  /// Declares entries in an order different from their sorted order.
  public static final class Roads implements Authoring {
    public Roads() {
      CALLS.add("construct roads");
    }

    @Override
    public void register(AuthoringRegistry registry) {
      CALLS.add("register roads");
      registry.tool(tool("z"));
      registry.tool(tool("a"));
      registry.tool(tool("m"));
      registry.solver(solver("z"));
      registry.solver(solver("a"));
      registry.solver(solver("m"));
      kept = registry;
    }
  }

  /// Declares entries under names another part also uses.
  public static final class Canals implements Authoring {
    public Canals() {
      CALLS.add("construct canals");
    }

    @Override
    public void register(AuthoringRegistry registry) {
      CALLS.add("register canals");
      registry.tool(tool("m"));
      registry.solver(solver("m"));
    }
  }

  /// Repeats a tool name.
  public static final class Twice implements Authoring {
    @Override
    public void register(AuthoringRegistry registry) {
      registry.tool(tool("a"));
      registry.tool(tool("a"));
    }
  }

  /// Refuses construction before registration.
  public static final class Throwing implements Authoring {
    public Throwing() {
      CALLS.add("construct throwing");
      throw new IllegalStateException("construction failed");
    }

    @Override
    public void register(AuthoringRegistry registry) {
      CALLS.add("register throwing");
    }
  }

  @Test
  void entriesRegisterInComponentOrderAndDeclarationsInNameOrder() {
    var loaded =
        assertInstanceOf(
            PartsLoad.Loaded.class,
            register(part("fixture.roads", Roads.class), part("fixture.canals", Canals.class)));

    assertEquals(
        List.of("construct canals", "register canals", "construct roads", "register roads"), CALLS);
    assertEquals(
        List.of("fixture.canals m", "fixture.roads a", "fixture.roads m", "fixture.roads z"),
        loaded.catalog().tools().stream()
            .map(tool -> tool.component() + " " + tool.declaration().name().text())
            .toList());
    assertEquals(
        List.of("fixture.canals m", "fixture.roads a", "fixture.roads m", "fixture.roads z"),
        loaded.catalog().solvers().stream()
            .map(solver -> solver.component() + " " + solver.declaration().name().text())
            .toList());
    assertThrows(IllegalStateException.class, () -> kept.tool(tool("late")));
    assertThrows(IllegalStateException.class, () -> kept.solver(solver("late")));
    Catalog catalog = loaded.catalog();
    assertEquals(List.of("fixture.canals", "fixture.roads"), catalog.parts());
    assertEquals(
        "fixture.roads", catalog.tool("fixture.roads", new Name("a")).orElseThrow().component());
    assertEquals(
        "fixture.canals",
        catalog.solver("fixture.canals", new Name("m")).orElseThrow().component());
    assertTrue(catalog.tool("fixture.canals", new Name("a")).isEmpty());
    assertTrue(catalog.solver("fixture.canals", new Name("a")).isEmpty());
    assertThrows(IllegalArgumentException.class, () -> catalog.loader("fixture.missing"));
    assertSame(catalog.loader("fixture.roads"), catalog.loader("fixture.roads"));
  }

  @Test
  void aRepeatedToolEndsTheLoad() {
    var failed =
        assertInstanceOf(PartsLoad.Threw.class, register(part("fixture.twice", Twice.class)));
    assertInstanceOf(IllegalArgumentException.class, failed.thrown());
  }

  @Test
  void aThrowingConstructorStopsRegistrationOfLaterParts() {
    var failed =
        assertInstanceOf(
            PartsLoad.Threw.class,
            register(
                part("fixture.a_throwing", Throwing.class), part("fixture.roads", Roads.class)));
    assertInstanceOf(IllegalStateException.class, failed.thrown());
    assertEquals("construction failed", failed.thrown().getMessage());
    assertEquals(List.of("construct throwing"), CALLS);
    var finding = assertInstanceOf(Finding.Named.class, failed.finding());
    assertEquals("fixture.a_throwing", finding.name());
    assertEquals(new Place.WholeFile(".ae/components/fixture.a_throwing.jar"), finding.place());
    assertEquals(Cause.INVALID_ENTRY, finding.cause());
    assertEquals("Loading it threw java.lang.IllegalStateException.", finding.reason());
  }

  @Test
  void aPickNeedsADirectRequirementAndARegisteredDefinition() {
    var facts =
        new EditorResult.Aspects(
            Map.of("example.owner:tunable", List.of()),
            Map.of(
                "example.tool",
                List.of("example.middle"),
                "example.middle",
                List.of("example.owner")));
    var indirect = new Registrar("example.tool", List.of(), facts);
    var direct = new Registrar("example.middle", List.of(), facts);
    var missing =
        assertThrows(IllegalArgumentException.class, () -> indirect.tool(picking("tunable")));
    assertTrue(missing.getMessage().contains("tool mix pick sources uses example.owner:tunable"));
    assertTrue(missing.getMessage().contains("Add example.owner to requires"));
    assertTrue(indirect.tools().isEmpty());
    var unknown =
        assertThrows(IllegalArgumentException.class, () -> direct.tool(picking("missing")));
    assertTrue(unknown.getMessage().contains("tool mix pick sources uses example.owner:missing"));
    assertTrue(unknown.getMessage().contains("does not define example.owner:missing"));
    assertTrue(direct.tools().isEmpty());
    direct.tool(picking("tunable"));
    assertEquals(1, direct.tools().size());
    var old = new Registrar("example.owner", List.of());
    assertThrows(IllegalArgumentException.class, () -> old.tool(picking("tunable")));
    assertTrue(old.tools().isEmpty());
  }

  private static ToolDeclaration picking(String aspect) {
    var id = new Aspect.Id("example.owner", new Name(aspect));
    return new ToolDeclaration(
        new Name("mix"),
        List.of(new Name("drum")),
        List.of(),
        TOOL,
        List.of(new Pick(new Name("sources"), List.of(), 1, 2, id)),
        List.of());
  }

  @Test
  void aRepeatedSolverIsRejectedIndependentlyOfToolNames() {
    var registrar = new Registrar("fixture.roads", List.of());
    registrar.tool(tool("a"));
    registrar.solver(solver("a"));
    assertThrows(IllegalArgumentException.class, () -> registrar.solver(solver("a")));
    assertEquals(1, registrar.tools().size());
    assertEquals(1, registrar.solvers().size());
  }

  @Test
  void surveysAreHeldInNameOrderUnderNamesOfTheirOwn() {
    var registrar = new Registrar("fixture.roads", List.of());
    registrar.solver(solver("copy"));
    registrar.survey(survey("z", List.of()));
    registrar.survey(survey("copy", List.of()));

    assertThrows(IllegalArgumentException.class, () -> registrar.survey(survey("copy", List.of())));
    assertEquals(
        List.of("copy", "z"),
        registrar.surveys().stream().map(offered -> offered.declaration().name().text()).toList());
    registrar.close();
    assertThrows(IllegalStateException.class, () -> registrar.survey(survey("late", List.of())));
  }

  @Test
  void aSurveysPresentationIsThatOfAMemberWithoutTheFactsASettingCannotUse() {
    var registrar = new Registrar("fixture.roads", List.of());
    var width = Member.optional(new Name("width"), Member.Type.INTEGER);
    var shown =
        width.withPresentation(MemberPresentation.builder().label("Width").defaultValue(3).build());
    registrar.survey(survey("copy", List.of(width), shown));

    var facts = registrar.surveys().getFirst().presentation().members().get("width").facts();
    assertEquals(new JsonString("Width"), facts.members().get("label"));
    assertEquals(new JsonInteger(3), facts.members().get("default"));

    var inherits =
        width.withPresentation(MemberPresentation.builder().inherits(new Name("width")).build());
    var grouped =
        width.withPresentation(MemberPresentation.builder().group(new Name("shape")).build());
    for (var refused : List.of(inherits, grouped)) {
      assertThrows(
          IllegalArgumentException.class,
          () -> registrar.survey(survey("refused", List.of(width), refused)));
    }
  }

  @Test
  void aBrokenLaterPartPreventsTheEarlierPartFromRegistering() throws IOException {
    byte[] bytes;
    try (InputStream input = Roads.class.getResourceAsStream("RegistrationTest$Roads.class")) {
      bytes = input.readAllBytes();
    }
    var classes = new TreeMap<String, byte[]>();
    classes.put(Roads.class.getName(), bytes);
    var sound =
        new LockedComponent(
            "fixture.a_roads",
            "a.jar",
            List.of(),
            List.of(),
            Optional.of(
                new LockedComponent.AuthoringPart(
                    "0.2.0", Roads.class.getName(), List.of(), new PartClasses.Read(classes))),
            RegistrationTest.class.getClassLoader());
    var broken =
        new LockedComponent(
            "fixture.z_bad",
            "z.jar",
            List.of(),
            List.of(),
            Optional.of(
                new LockedComponent.AuthoringPart(
                    "1.0.0", Roads.class.getName(), List.of(), new PartClasses.Read(classes))),
            RegistrationTest.class.getClassLoader());

    assertInstanceOf(
        PartsLoad.Refused.class, AuthoringParts.load(List.of(sound, broken), List.of()));
    assertEquals(List.of(), CALLS);
  }

  private static LockedComponent part(String id, Class<?> entry) {
    return new LockedComponent(
        id,
        ".ae/components/" + id + ".jar",
        List.of(),
        List.of(),
        Optional.of(
            new LockedComponent.AuthoringPart(
                "0.2.0", entry.getName(), List.of(), new PartClasses.Read(new TreeMap<>()))),
        RegistrationTest.class.getClassLoader());
  }

  private static PartsLoad register(LockedComponent... components) {
    List<LockedComponent> sorted =
        java.util.Arrays.stream(components)
            .sorted(Comparator.comparing(LockedComponent::id))
            .toList();
    return AuthoringParts.register(
        sorted, PartLoaders.of(sorted), List.of(), EditorResult.Aspects.UNAVAILABLE);
  }

  private static ToolDeclaration tool(String name) {
    return new ToolDeclaration(new Name(name), List.of(new Name("road")), List.of(), TOOL);
  }

  private static SolverDeclaration solver(String name) {
    return new SolverDeclaration(
        new Name(name), List.of(new Name("road")), (problem, job) -> new Stopped("", List.of()));
  }

  private static SurveyDeclaration survey(
      String name, List<Member> settings, MemberPresentation.Declaration... presentation) {
    return new SurveyDeclaration(
        new Name(name),
        settings,
        List.of(presentation),
        (problem, job) -> new Stopped("", List.of()));
  }
}

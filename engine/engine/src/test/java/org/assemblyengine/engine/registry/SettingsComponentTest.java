package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.element.SettingRefusals;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Loads the component of the `settings-declared` fixture, which declares a group of settings,
/// binds designs against its kinds and group, and runs its lowerers, rules and report contributors
/// with the settings of the site, through the proxies a component is given.
class SettingsComponentTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "components");
  private static final String ID = "fixture.settings";
  private static final String SITE =
      "site test { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [30, 10, 10] } uses = [\""
          + ID
          + "\"] }";

  private static Loaded load() throws Exception {
    var load = ComponentRegistry.load(FIXTURES.resolve("settings-declared"));
    return (Loaded) assertInstanceOf(Outcome.Done.class, load, load.toString()).value();
  }

  private static Site site(Loaded loaded, String design) {
    Map<String, byte[]> sources =
        Map.of(
            "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
            "design.ae", design.getBytes(StandardCharsets.UTF_8));
    return (Site)
        assertInstanceOf(Outcome.Done.class, TestSites.compile(sources, loaded.kinds())).value();
  }

  private static ElementBlock block(
      Loaded loaded, Site site, String element, SettingRefusals refusals) {
    Site.Extension extension =
        site.extensions().stream().filter(e -> e.name().equals(element)).findFirst().orElseThrow();
    Registration registration = registration(loaded, extension.kind());
    var reads = new GroupSettings(loaded.settings(), site.settings()).reads(extension, refusals);
    return TestBlocks.ofRule(extension, registration.members(), Map.of(), reads);
  }

  private static Registration registration(Loaded loaded, String kind) {
    return loaded.registrations().stream()
        .filter(registration -> registration.name().equals(kind))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void aLoadGivesTheGroupTheComponentDeclaredAndTheKindsKnowIt() throws Exception {
    Loaded loaded = load();

    SettingsDeclaration group = loaded.settings().get(ID);
    assertEquals("transport", group.group().text());
    assertEquals(
        List.of("min_radius", "max_grade_percent", "mode", "class"),
        group.members().stream().map(member -> member.name().text()).toList());
    assertEquals(Member.Presence.REQUIRED, group.members().getFirst().presence());

    Kinds.Group known = loaded.kinds().groups().get(ID);
    assertEquals("transport", known.name());
    assertEquals(Kinds.Type.INTEGER, known.members().get("min_radius").type());
    assertEquals(false, known.members().get("min_radius").optional());
    assertEquals(Kinds.Type.NUMBER, known.members().get("max_grade_percent").type());
    assertEquals(true, known.members().get("max_grade_percent").optional());
    assertEquals(List.of("surface", "tunnel", "viaduct"), known.members().get("mode").choices());
  }

  @Test
  void aLowererReadsTheValuesTheSitesBlockHoldsAndPublishesTheRadius() throws Exception {
    Loaded loaded = load();
    Site site =
        site(
            loaded,
            """
            settings transport {
              min_radius = 3
              max_grade_percent = 6.5
              mode = tunnel
            }

            route r { x = 2 }
            """);
    var refusals = new SettingRefusals();

    List<Form> forms = registration(loaded, "route").lower(block(loaded, site, "r", refusals));

    // The grade 6.5 rounds up to 7, the tunnel is dirt and the radius is the row's width.
    var solid = assertInstanceOf(Form.Solid.class, forms.getFirst());
    assertEquals(new Box(new Position(2, 7, 0), new Position(4, 7, 0)), solid.box());
    assertEquals("minecraft:dirt", solid.part().content().block());
    assertEquals(new Form.Feature(new Name("radius"), new Value.OfInteger(3)), forms.get(1));
    assertEquals(Optional.empty(), refusals.of("r"));
  }

  @Test
  void aSettingTheBlockLeavesOutIsAbsentAndTheComponentDecidesWhatThatMeans() throws Exception {
    Loaded loaded = load();
    Site site = site(loaded, "settings transport { min_radius = 2 }\n\nroute r { x = 0 }\n");

    List<Form> forms =
        registration(loaded, "route").lower(block(loaded, site, "r", new SettingRefusals()));

    var solid = assertInstanceOf(Form.Solid.class, forms.getFirst());
    assertEquals(new Box(new Position(0, 0, 0), new Position(1, 0, 0)), solid.box());
    assertEquals("minecraft:stone", solid.part().content().block());
  }

  @Test
  void aLowererThatReadsARequiredSettingTheSiteWroteNoBlockForIsRefusedWhateverItDoes()
      throws Exception {
    Loaded loaded = load();
    Site site = site(loaded, "route r { x = 0 }\n\nlazy l { x = 0 }\n");
    var refusals = new SettingRefusals();

    // The exception leaves a lowerer that does not catch it, with the refusal already recorded.
    assertThrows(
        IllegalStateException.class,
        () -> registration(loaded, "route").lower(block(loaded, site, "r", refusals)));
    assertEquals(Optional.of("min_radius in settings transport"), refusals.of("r"));

    // A lowerer that catches it goes on, and the refusal stands.
    List<Form> forms = registration(loaded, "lazy").lower(block(loaded, site, "l", refusals));
    assertEquals(1, forms.size());
    assertEquals(Optional.of("min_radius in settings transport"), refusals.of("l"));
  }

  @Test
  void aRuleAndAContributorReadTheSettingsAsTheLowererDoes() throws Exception {
    Loaded loaded = load();
    Site wide = site(loaded, "settings transport { min_radius = 13 }\n\nroute r { x = 0 }\n");
    Site narrow = site(loaded, "settings transport { min_radius = 4 }\n\nroute r { x = 0 }\n");
    Rules.Registered rule = rule(loaded, "wide");
    Reports.Registered contributor = report(loaded, "radius");

    assertEquals(
        List.of("the radius is too wide"),
        rule.rule().check(block(loaded, wide, "r", new SettingRefusals()), (x, y, z) -> ""));
    assertEquals(
        List.of(),
        rule.rule().check(block(loaded, narrow, "r", new SettingRefusals()), (x, y, z) -> ""));
    assertEquals(
        new Report.Int(4),
        contributor
            .contributor()
            .contribute(block(loaded, narrow, "r", new SettingRefusals()), null));
  }

  @Test
  void aRuleAndAContributorThatReadARequiredSettingNoBlockWasWrittenForRefuseTheElement()
      throws Exception {
    Loaded loaded = load();
    Site site = site(loaded, "ruled a { x = 0 }\n\nreported b { x = 0 }\n");
    var refusals = new SettingRefusals();

    var thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                rule(loaded, "needs")
                    .rule()
                    .check(block(loaded, site, "a", refusals), (x, y, z) -> ""));
    assertTrue(
        refusals.threw(thrown), "the exception that left the rule is the one the read threw");

    var again =
        assertThrows(
            IllegalStateException.class,
            () ->
                report(loaded, "needs")
                    .contributor()
                    .contribute(block(loaded, site, "b", refusals), null));
    assertTrue(refusals.threw(again));
    assertEquals(
        Map.of(
            "a", "min_radius in settings transport",
            "b", "min_radius in settings transport"),
        refusals.all());
  }

  @Test
  void aRuleThatReadsASettingAndThrowsAnotherExceptionThrowsAnExceptionNoReadThrew()
      throws Exception {
    Loaded loaded = load();
    Site site = site(loaded, "aborting a { x = 0 }\n");
    var refusals = new SettingRefusals();

    var thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                rule(loaded, "swallows")
                    .rule()
                    .check(block(loaded, site, "a", refusals), (x, y, z) -> ""));

    // The read refused the element, and the exception that left the rule is another one.
    assertEquals("another exception", thrown.getMessage());
    assertEquals(Optional.of("min_radius in settings transport"), refusals.of("a"));
    assertEquals(false, refusals.threw(thrown));
  }

  private static Rules.Registered rule(Loaded loaded, String name) {
    return loaded.rules().stream()
        .filter(rule -> rule.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static Reports.Registered report(Loaded loaded, String name) {
    return loaded.reports().stream()
        .filter(report -> report.name().equals(name))
        .findFirst()
        .orElseThrow();
  }
}

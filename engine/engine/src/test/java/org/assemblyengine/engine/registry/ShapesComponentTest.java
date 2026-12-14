package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;

/// Loads the components of the fixtures that declare optional members and choices, one built
/// against an older level, and lowers their elements with lowerers that test `has` and read
/// `choice` through the proxy a component is given.
class ShapesComponentTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "components");

  private static Loaded load(String directory) throws Exception {
    var load = ComponentRegistry.load(FIXTURES.resolve(directory));
    return (Loaded) assertInstanceOf(Outcome.Done.class, load, load.toString()).value();
  }

  private static Site site(Loaded loaded, String component, String design) {
    String site =
        "site test { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\""
            + component
            + "\"] }";
    Map<String, byte[]> sources =
        Map.of(
            "site.ae", site.getBytes(StandardCharsets.UTF_8),
            "design.ae", design.getBytes(StandardCharsets.UTF_8));
    var compiled = TestSites.compile(sources, loaded.kinds());
    return (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
  }

  private static List<?> lower(Loaded loaded, Site site, String element) throws Exception {
    Registration registration = loaded.registrations().getFirst();
    Site.Extension extension =
        site.extensions().stream().filter(e -> e.name().equals(element)).findFirst().orElseThrow();
    return registration.lower(TestBlocks.ofRule(extension, registration.members(), Map.of()));
  }

  @Test
  void aComponentBuiltAgainstAnOlderLevelRegistersRequiredMembersAndIsLowered() throws Exception {
    Loaded loaded = load("shapes-legacy-member");
    Site site =
        site(loaded, "fixture.legacy", "route r { class = \"transport:freeway_13\" speed = 80 }\n");

    assertEquals(
        List.of(Kinds.Type.RESOURCE_ID, Kinds.Type.INTEGER),
        List.of(
            loaded.kinds().components().get("fixture.legacy").get("route").get("class").type(),
            loaded.kinds().components().get("fixture.legacy").get("route").get("speed").type()));
    assertEquals(
        false,
        loaded.kinds().components().get("fixture.legacy").get("route").get("speed").optional());
    assertEquals(List.of(), lower(loaded, site, "r"));
  }

  @Test
  void aLowererTestsHasAndReadsChoiceThroughTheProxy() throws Exception {
    Loaded loaded = load("shapes-optional-choice");
    Site site =
        site(
            loaded,
            "fixture.declared",
            """
            route alpha { mode = tunnel }
            route beta { mode = viaduct speed = 80 surface_kind = gravel }
            """);

    var members = loaded.kinds().components().get("fixture.declared").get("route");
    assertEquals(true, members.get("solved").optional());
    assertEquals(false, members.get("mode").optional());
    assertEquals(List.of("surface", "tunnel", "viaduct"), members.get("mode").choices());
    assertEquals(true, members.get("surface_kind").optional());
    assertEquals(List.of(), lower(loaded, site, "alpha"));
    assertEquals(List.of(), lower(loaded, site, "beta"));
  }

  @Test
  void bindingKeepsSolvedAndRawDataFileDeclarationsDistinct() throws Exception {
    Loaded original = load("shapes-optional-choice");
    Registration existing = original.registrations().getFirst();
    var registration =
        new Registration(
            existing.name(),
            existing.component(),
            List.of(
                Member.solvedDataFile(new Name("solved")),
                Member.optional(new Name("raw"), Member.Type.DATA_FILE)),
            existing.features(),
            existing.reads(),
            existing.lowers(),
            new TreeMap<>(existing.roles()));
    var loaded =
        new Loaded(
            List.of(registration),
            original.components(),
            original.families(),
            original.conditions(),
            original.rules(),
            original.reports(),
            original.roles(),
            original.settings(),
            original.libraries(),
            original.lockBytes(),
            original.jarBytes());

    var members = loaded.kinds().components().get(existing.component()).get(existing.name());
    assertEquals(true, members.get("solved").solved());
    assertEquals(false, members.get("raw").solved());
  }

  @Test
  void aWordOfAnotherIndexMakesTheLowererSayItsMemberReadWrong() throws Exception {
    Loaded loaded = load("shapes-optional-choice");
    Site site =
        site(
            loaded,
            "fixture.declared",
            """
            route alpha { mode = surface }
            route beta { mode = viaduct speed = 80 surface_kind = asphalt }
            """);

    var alpha = assertThrows(IllegalStateException.class, () -> lower(loaded, site, "alpha"));
    var beta = assertThrows(IllegalStateException.class, () -> lower(loaded, site, "beta"));

    assertEquals("a member read wrong", alpha.getMessage());
    assertEquals("a member read wrong", beta.getMessage());
  }

  private static final String STRETCHES =
      """
        stretches = [
          { from = 600 to = 840 mode = tunnel area = { min = [1, 0, 0] max = [2, 1, 3] }
            owner = "town:hall" },
          { from = 900 to = 960 mode = viaduct area = { min = [1, 0, 0] max = [2, 1, 4] }
            owner = "town:road" }
        ]
      """;

  @Test
  void aLowererReadsTheRecordsOfAListThroughTheProxyAndGetsProxiesOfTheRecords() throws Exception {
    Loaded loaded = load("shapes-records");
    Site site =
        site(
            loaded,
            "fixture.records",
            "route alpha {\n"
                + STRETCHES
                + "}\nroute beta {\n"
                + STRETCHES
                + "  spurs = [{ from = 5 }]\n}\n");

    var rows = loaded.kinds().components().get("fixture.records").get("route").get("stretches");
    assertEquals(Kinds.Type.RECORDS, rows.type());
    assertEquals(false, rows.optional());
    assertEquals(
        List.of("from", "to", "mode", "area", "owner"),
        rows.fields().stream().map(Kinds.Field::name).toList());
    assertEquals(List.of("surface", "tunnel", "viaduct"), rows.fields().get(2).choices());
    assertEquals(
        true,
        loaded.kinds().components().get("fixture.records").get("route").get("spurs").optional());
    assertEquals(List.of(), lower(loaded, site, "alpha"));
    assertEquals(List.of(), lower(loaded, site, "beta"));
  }

  @Test
  void aRecordOfAnotherValueMakesTheLowererSayItsRecordReadWrong() throws Exception {
    Loaded loaded = load("shapes-records");
    Site site =
        site(
            loaded,
            "fixture.records",
            "route alpha {\n" + STRETCHES.replace("mode = tunnel", "mode = surface") + "}\n");

    var thrown = assertThrows(IllegalStateException.class, () -> lower(loaded, site, "alpha"));

    assertEquals("a record read wrong", thrown.getMessage());
  }
}

package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Loads the components of the fixtures that declare numbers, binds a design against the kinds the
/// load gives, and lowers its elements with lowerers that read each number as a `Rational` through
/// the proxy a component is given.
class NumbersComponentTest {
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
    return (Site)
        assertInstanceOf(Outcome.Done.class, TestSites.compile(sources, loaded.kinds())).value();
  }

  private static List<?> lower(Loaded loaded, Site site, String element) throws Exception {
    Registration registration = loaded.registrations().getFirst();
    Site.Extension extension =
        site.extensions().stream().filter(e -> e.name().equals(element)).findFirst().orElseThrow();
    return registration.lower(TestBlocks.ofRule(extension, registration.members(), Map.of()));
  }

  @Test
  void aKindThatDeclaresNumbersBindsThemAndItsLowererReadsThemAsRationals() throws Exception {
    Loaded loaded = load("numbers-declared");

    var members = loaded.kinds().components().get("fixture.numbers").get("route");
    assertEquals(Kinds.Type.NUMBER, members.get("grade").type());
    assertEquals(Kinds.Type.NUMBER, members.get("share").type());
    assertEquals(Kinds.Type.NUMBER, members.get("offset").type());
    assertEquals(Kinds.Type.NUMBER, members.get("extra").type());
    assertEquals(true, members.get("extra").optional());
    assertEquals(Kinds.Type.INTEGER, members.get("lanes").type());

    // The lowerer checks each Rational it reads and throws when one is not as expected.
    Site site =
        site(
            loaded,
            "fixture.numbers",
            "route r { grade = 6.250 share = 2/12 offset = -5/2 lanes = 4 }\n");
    assertEquals(List.of(), lower(loaded, site, "r"));
  }

  @Test
  void aNumberOfAnotherValueMakesTheLowererSayItsNumberReadWrong() throws Exception {
    Loaded loaded = load("numbers-declared");
    Site site =
        site(
            loaded,
            "fixture.numbers",
            "route r { grade = 6.5 share = 2/12 offset = -5/2 lanes = 4 }\n");

    var thrown = assertThrows(IllegalStateException.class, () -> lower(loaded, site, "r"));

    assertEquals("a number read wrong", thrown.getMessage());
  }

  @Test
  void aSumNearTheEndOfTheRangeWrapsAsALongDoesAndGivesTheSameFormsEachRun() throws Exception {
    Loaded loaded = load("numbers-wrapping");
    Site site =
        site(loaded, "fixture.wrapping", "route r { left = 9223372036854775807 right = 1 }\n");

    List<?> first = lower(loaded, site, "r");
    List<?> second = lower(loaded, site, "r");

    // The sum is the smallest long, whose top two bits give the 2.
    assertEquals(
        List.of(new Form.Clear(new Box(new Position(0, 0, 0), new Position(2, 0, 0)))), first);
    assertEquals(first, second);
  }
}

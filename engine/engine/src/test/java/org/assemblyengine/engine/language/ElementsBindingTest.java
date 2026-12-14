package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Pins the binding of a member a kind declares as a list of element names: the value must be a
/// list of strings, each a `Name`, which may be empty and may name an element twice, and a finding
/// is placed where the language contract puts it. Whether an element of a name exists is not asked.
class ElementsBindingTest {
  private static final String SITE =
      "site hall { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.roads\"] }\n";

  private static final Kinds KINDS = kinds();

  private static Kinds kinds() {
    var members = new LinkedHashMap<String, Kinds.Declared>();
    members.put("arms", Kinds.Declared.required(Kinds.Type.ELEMENTS));
    members.put(
        "spurs", new Kinds.Declared(Kinds.Type.ELEMENTS, true, List.of(), List.of(), false));
    return TestSites.declaredKinds(Map.of("example.roads", Map.of("junction", members)), Map.of());
  }

  private static Map<String, byte[]> files(String design) {
    return Map.of(
        "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
        "design.ae", design.getBytes(StandardCharsets.UTF_8));
  }

  private static String junction(String arms) {
    return "junction hub {\n  arms = " + arms + "\n}\n";
  }

  /// The findings as `code cause line:column member`, in the order the compile gives them.
  private static List<String> findings(String design) {
    return TestSites.check(files(design), KINDS).stream().map(ElementsBindingTest::entry).toList();
  }

  private static String entry(Finding finding) {
    var place = (Place.Position) finding.place();
    String named = finding instanceof Finding.Named n ? n.name() : "";
    return finding.code().text()
        + " "
        + finding.cause().text()
        + " "
        + place.line()
        + ":"
        + place.column()
        + " "
        + named;
  }

  @Test
  void aListOfNamesBindsAndKeepsTheNamesInTheOrderWrittenWithARepeatedOneTwice() {
    Outcome<Site> compiled = TestSites.compile(files(junction("[north, east, north]")), KINDS);

    var site = (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();

    assertEquals(
        new Site.MemberValue.ElementsValue(List.of("north", "east", "north")),
        site.extensions().getFirst().members().get("arms"));
  }

  @Test
  void anEmptyListBindsAndAnOptionalListMayBeLeftOut() {
    Outcome<Site> compiled = TestSites.compile(files(junction("[]")), KINDS);

    var site = (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();

    assertEquals(
        new Site.MemberValue.ElementsValue(List.of()),
        site.extensions().getFirst().members().get("arms"));
    assertEquals(false, site.extensions().getFirst().members().containsKey("spurs"));
  }

  @Test
  void aNameThatNamesNoElementOfTheSiteIsNoFindingOfBinding() {
    assertEquals(List.of(), findings(junction("[ghost]")));
  }

  @Test
  void aValueThatIsNoListIsWrongTypeAtItsFirstCharacter() {
    assertEquals(List.of("AE2004 wrong_type 2:10 arms"), findings(junction("north")));
    assertEquals(List.of("AE2004 wrong_type 2:10 arms"), findings(junction("1")));
    assertEquals(List.of("AE2004 wrong_type 2:10 arms"), findings(junction("{}")));
  }

  @Test
  void aListWithAnItemThatIsNoWordIsWrongTypeAtTheValueAndNoItemIsChecked() {
    assertEquals(List.of("AE2004 wrong_type 2:10 arms"), findings(junction("[north, 1]")));
    assertEquals(List.of("AE2004 wrong_type 2:10 arms"), findings(junction("[[north]]")));
    assertEquals(List.of("AE2004 wrong_type 2:10 arms"), findings(junction("[1, \"Bad\"]")));
  }

  @Test
  void eachStringInTheListIsQuotedWordAtItsOpeningQuote() {
    assertEquals(
        List.of(
            "AE2004 quoted_word 2:18 arms",
            "AE2004 quoted_word 2:33 arms",
            "AE2004 quoted_word 2:41 arms",
            "AE2004 quoted_word 2:48 arms"),
        findings(junction("[north, \"North\", east, \"east\", \"a-b\", \"ok\"]")));
    assertEquals(List.of("AE2004 quoted_word 2:11 arms"), findings(junction("[\"\"]")));
  }

  @Test
  void aListThatMissesARequiredMemberIsAFindingAtTheBlockType() {
    assertEquals(List.of("AE2003 missing 1:1 arms"), findings("junction hub {}\n"));
  }
}

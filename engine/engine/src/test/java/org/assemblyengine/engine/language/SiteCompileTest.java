package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins the site a compile makes: its dimension, its elements by name with their boxes, blocks and
/// places and adoption, and the files it read with the fingerprint of each one's canonical form.
class SiteCompileTest {
  private static final int ORIGIN = 0;
  private static final int UNIT = 1;
  private static final int ALPHA_START_X = 8;
  private static final int ALPHA_END_X = 9;
  private static final String SITE =
      """
      site hall {
        language = 1
        dimension = "minecraft:the_nether"
        bounds = { min = [-5, 0, 0] max = [10, 10, 10] }
      }
      """;
  private static final String ZETA =
      """
      # The second element by name.
      cells zeta {
        box = { min = [-5, 1, 2] max = [3, 4, 5] }
        block = "minecraft:dirt"
      }
      """;
  private static final String ALPHA =
      """
      cells alpha {
        box = { min = [0, 0, 0] max = [0, 0, 0] }
        block = "assembly:slab"
      }
      """;

  private static Map<String, byte[]> files(String... pathsAndTexts) {
    var files = new LinkedHashMap<String, byte[]>();

    for (int i = 0; i < pathsAndTexts.length; i += 2) {
      files.put(pathsAndTexts[i], pathsAndTexts[i + 1].getBytes(StandardCharsets.UTF_8));
    }

    return files;
  }

  private static Site compiled(Map<String, byte[]> files) {
    return compiled(files, Kinds.NONE);
  }

  private static Site compiled(Map<String, byte[]> files, Kinds kinds) {
    return switch (TestSites.compile(files, kinds)) {
      case Outcome.Done<Site>(var site) -> site;
      case Outcome.Refused<Site> refused -> throw new AssertionError(refused.findings());
    };
  }

  private static String canonicalFingerprint(String canonical) {
    return Fingerprint.of(canonical.getBytes(StandardCharsets.UTF_8)).text();
  }

  @Test
  void aSiteThatCompilesHasItsDimensionAndItsElementsInOrderOfTheirNames() {
    Site site = compiled(files("site.ae", SITE, "zeta.ae", ZETA, "plots/alpha.ae", ALPHA));

    assertEquals("minecraft:the_nether", site.dimension());
    assertEquals(
        List.of(
            new Site.Element(
                "alpha",
                new Place.Position("plots/alpha.ae", 1, 7),
                new Box(new Position(0, 0, 0), new Position(0, 0, 0)),
                "assembly:slab",
                false),
            new Site.Element(
                "zeta",
                new Place.Position("zeta.ae", 2, 7),
                new Box(new Position(-5, 1, 2), new Position(3, 4, 5)),
                "minecraft:dirt",
                false)),
        site.elements());
  }

  @Test
  void anElementWithAdoptInPlaceAdoptsAndOneWithoutDoesNot() {
    String adopting = ALPHA.replace("alpha", "mu").replace("slab\"", "slab\"\n  adopt = in_place");

    Site site = compiled(files("site.ae", SITE, "alpha.ae", ALPHA, "mu.ae", adopting));

    assertEquals(List.of(false, true), site.elements().stream().map(Site.Element::adopts).toList());
  }

  @Test
  void theElementsAreInOrderOfTheirNamesWhateverFilesTheyAreInAndTheirOrderThere() {
    String twoInOneFile = ZETA + "\n" + ALPHA.replace("alpha", "mu");

    Site site =
        compiled(
            files("site.ae", SITE, "a.ae", twoInOneFile, "b.ae", ALPHA.replace("assembly", "x")));

    assertEquals(
        List.of("alpha", "mu", "zeta"), site.elements().stream().map(Site.Element::name).toList());
    assertEquals(
        List.of("x:slab", "assembly:slab", "minecraft:dirt"),
        site.elements().stream().map(Site.Element::block).toList());
  }

  @Test
  void theFilesTheSiteReadsAreInOrderOfTheirPathsWithTheFingerprintOfTheirCanonicalForm() {
    Site site = compiled(files("zeta.ae", ZETA, "site.ae", SITE, "plots/alpha.ae", ALPHA));

    assertEquals(
        List.of(
            new Site.ModelFile("plots/alpha.ae", canonicalFingerprint(ALPHA)),
            new Site.ModelFile("site.ae", canonicalFingerprint(SITE)),
            new Site.ModelFile("zeta.ae", canonicalFingerprint(ZETA))),
        site.files());
  }

  @Test
  void aFileThatIsNotReadIsNotPartOfTheSite() {
    Site site =
        compiled(
            files(
                "site.ae", SITE,
                "zeta.ae", ZETA,
                "data/notes.ae", "not even a file the grammar reads",
                ".hidden/x.ae", "{{{",
                "readme.txt", "text"));

    assertEquals(
        List.of("site.ae", "zeta.ae"), site.files().stream().map(Site.ModelFile::path).toList());
  }

  @Test
  void aChangeOfLayoutKeepsTheFingerprintAndAChangeOfACommentOrOfMemberOrderChangesIt() {
    Site base = compiled(files("site.ae", SITE, "zeta.ae", ZETA));
    String relaid = ZETA.replace("  box = {", "\tbox   =   {").replace("\n}\n", "\n}\n\n\n");
    String comment = ZETA.replace("second element", "first element");
    String reordered =
        """
        # The second element by name.
        cells zeta {
          block = "minecraft:dirt"
          box = {
            min = [-5, 1, 2]
            max = [3, 4, 5]
          }
        }
        """;

    assertEquals(base.files(), compiled(files("site.ae", SITE, "zeta.ae", relaid)).files());
    assertNotEquals(base.files(), compiled(files("site.ae", SITE, "zeta.ae", comment)).files());
    assertNotEquals(base.files(), compiled(files("site.ae", SITE, "zeta.ae", reordered)).files());
  }

  @Test
  void aSiteWithNoElementsHasNone() {
    assertEquals(List.of(), compiled(files("site.ae", SITE)).elements());
  }

  @Test
  void aSiteWithAFindingIsRefusedWithTheFindingsOfTheFirstStageThatHasAny() {
    Map<String, byte[]> outside =
        files("site.ae", SITE, "zeta.ae", ZETA.replace("[3, 4, 5]", "[30, 4, 5]"));
    Map<String, byte[]> syntax = files("site.ae", SITE, "zeta.ae", ZETA.replace("{", ""));

    Outcome.Refused<Site> form =
        switch (TestSites.compile(outside)) {
          case Outcome.Refused<Site> refused -> refused;
          case Outcome.Done<Site> _ -> throw new AssertionError("expected form refusal");
        };
    Outcome.Refused<Site> broken =
        switch (TestSites.compile(syntax)) {
          case Outcome.Refused<Site> refused -> refused;
          case Outcome.Done<Site> _ -> throw new AssertionError("expected syntax refusal");
        };

    assertEquals(
        List.of(Code.OUTSIDE_BOUNDS), form.findings().stream().map(Finding::code).toList());
    assertEquals(List.of(Code.SYNTAX), broken.findings().stream().map(Finding::code).toList());
    assertEquals(1, compiled(files("site.ae", SITE, "zeta.ae", ZETA)).elements().size());
  }

  @Test
  void syntaxFindingsAreCompleteAndOrderedBeforeCompetingBindingAndFormFindings() {
    String alpha =
        "cells alpha { box = { min = [9223372036854775808, 0, 0] max = [0, 0, 0] } block = \"minecraft:dirt\" }";
    String zeta =
        "cells zeta { box = { min = [0, 0, 0] max = [9223372036854775809, 0, 0] } block = \"minecraft:dirt\" }";
    Map<String, byte[]> files =
        files(
            "zeta.ae", zeta,
            "site.ae", SITE,
            "outside.ae", ZETA.replace("[3, 4, 5]", "[30, 4, 5]"),
            "other.ae", "widget named {}",
            "a.ae", alpha);

    var refused = assertInstanceOf(Outcome.Refused.class, TestSites.compile(files));

    assertEquals(
        List.of(
            new Finding.Plain(
                Code.SYNTAX,
                Cause.INTEGER_OUT_OF_RANGE,
                new Place.Position("a.ae", 1, alpha.indexOf("9223372036854775808") + 1)),
            new Finding.Plain(
                Code.SYNTAX,
                Cause.INTEGER_OUT_OF_RANGE,
                new Place.Position("zeta.ae", 1, zeta.indexOf("9223372036854775809") + 1))),
        refused.findings());
  }

  @Test
  void syntaxFindingsFromEveryFailureKindAreCollectedInPathOrder() {
    String integer = "cells x { value = 9223372036854775808 }";
    var files = files("z.ae", integer, "site.ae", SITE, "b.ae", "cells x {");
    files.put("a.ae", new byte[] {(byte) 0xff});

    var refused = assertInstanceOf(Outcome.Refused.class, TestSites.compile(files));

    assertEquals(
        List.of(
            new Finding.Plain(
                Code.SYNTAX, Cause.INVALID_ENCODING, new Place.Position("a.ae", 1, 1)),
            new Finding.Plain(Code.SYNTAX, Cause.UNEXPECTED_END, new Place.Position("b.ae", 1, 10)),
            new Finding.Plain(
                Code.SYNTAX,
                Cause.INTEGER_OUT_OF_RANGE,
                new Place.Position("z.ae", 1, integer.indexOf("9223372036854775808") + 1))),
        refused.findings());
  }

  @Test
  void bindingFindingsAreCompleteAndOrderedBeforeCompetingFormFindings() {
    String unknown = "widget named {}";
    Map<String, byte[]> files =
        files(
            "site.ae", SITE,
            "zeta.ae", ZETA.replace("[3, 4, 5]", "[30, 4, 5]"),
            "a.ae", unknown);

    var refused = assertInstanceOf(Outcome.Refused.class, TestSites.compile(files));

    assertEquals(
        List.of(
            new Finding.Named(
                Code.BLOCK_TYPE,
                Cause.NOT_ACCEPTED,
                new Place.Position("a.ae", 1, unknown.indexOf("widget") + 1),
                "widget")),
        refused.findings());
  }

  @Test
  void ownershipAndDowngradesRemainAttachedToTheElement() {
    String design =
        ALPHA
            + """
            owns alpha { roles = ["core:base"] }
            downgrade alpha { code = "AE4171" reason = "accepted" }
            """;

    Site site = compiled(files("site.ae", SITE, "design.ae", design));

    assertEquals(Map.of("alpha", Set.of("core:base")), site.roles());
    assertEquals(
        List.of("alpha"), site.downgrades().stream().map(Site.Downgrade::element).toList());
    assertEquals(List.of("AE4171"), site.downgrades().stream().map(Site.Downgrade::code).toList());
  }

  @Test
  void theSiteIsNamedByItsSiteBlockAndNotByItsFiles() {
    String named = SITE.replace("site hall", "site harbor");

    assertEquals("hall", compiled(files("site.ae", SITE, "design.ae", ALPHA)).name());
    assertEquals("harbor", compiled(files("site.ae", named, "design.ae", ALPHA)).name());
  }

  @Test
  void protectionAndViewKeepTheirSeparateFormAndSiteBehavior() {
    String design =
        """
        protection guard { box = { min = [20, 0, 0] max = [21, 1, 1] } }
        view room { look = iso box = { min = [0, 0, 0] max = [1, 1, 1] } }
        """;

    Site site = compiled(files("site.ae", SITE, "design.ae", design));

    assertEquals(
        List.of(new Box(new Position(20, 0, 0), new Position(21, 1, 1))), site.protections());
    assertEquals(
        List.of(
            new Site.View("room", "iso", new Box(new Position(0, 0, 0), new Position(1, 1, 1)))),
        site.views());
    assertEquals(
        List.of(Code.VIEW_OUTSIDE_BOUNDS),
        TestSites.check(
                files(
                    "site.ae",
                    SITE,
                    "design.ae",
                    design.replace("max = [1, 1, 1]", "max = [30, 1, 1]")))
            .stream()
            .map(Finding::code)
            .toList());
  }

  @Test
  void aCellsElementKeepsItsPropertiesAsTextInCodePointOrder() {
    String design =
        """
        cells door {
          box = { min = [0, 0, 0] max = [0, 1, 0] }
          block = "minecraft:oak_door"
          properties = { hinge = right age = 3 facing = east }
        }
        cells bare {
          box = { min = [2, 0, 0] max = [2, 0, 0] }
          block = "minecraft:stone"
          properties = {}
        }
        """;

    Site site = compiled(files("site.ae", SITE, "design.ae", design));

    assertEquals(
        Map.of("age", "3", "facing", "east", "hinge", "right"),
        site.elements().stream()
            .filter(element -> element.name().equals("door"))
            .findFirst()
            .orElseThrow()
            .properties());
    assertEquals(
        List.of("age", "facing", "hinge"),
        List.copyOf(
            site.elements().stream()
                .filter(element -> element.name().equals("door"))
                .findFirst()
                .orElseThrow()
                .properties()
                .keySet()));
    assertEquals(
        Map.of(),
        site.elements().stream()
            .filter(element -> element.name().equals("bare"))
            .findFirst()
            .orElseThrow()
            .properties());
  }

  @Test
  void aQuotedWordAsAPropertyValueIsAQuotedWordAndNoOtherValueIsKept() {
    String design =
        """
        cells door {
          box = { min = [0, 0, 0] max = [0, 1, 0] }
          block = "minecraft:oak_door"
          properties = { facing = "east" }
        }
        """;

    var findings = TestSites.check(files("site.ae", SITE, "design.ae", design));

    assertEquals(List.of(Code.VALUE), findings.stream().map(Finding::code).toList());
    assertEquals(List.of(Cause.QUOTED_WORD), findings.stream().map(Finding::cause).toList());
  }

  @Test
  void protectionsRetainNamesInCodePointOrderAlongsidePositionOrder() {
    String design =
        """
        protection zeta { box = { min = [0, 0, 0] max = [1, 1, 1] } }
        protection alpha { box = { min = [8, 0, 0] max = [9, 1, 1] } }
        """;
    Site site = compiled(files("site.ae", SITE, "design.ae", design));
    Box zeta = new Box(new Position(ORIGIN, ORIGIN, ORIGIN), new Position(UNIT, UNIT, UNIT));
    Box alpha =
        new Box(new Position(ALPHA_START_X, ORIGIN, ORIGIN), new Position(ALPHA_END_X, UNIT, UNIT));

    assertEquals(List.of(zeta, alpha), site.protections());
    assertEquals(List.of("alpha", "zeta"), List.copyOf(site.namedProtections().keySet()));
    assertEquals(List.of(alpha, zeta), List.copyOf(site.namedProtections().values()));
  }

  @Test
  void everyBlockKeepsTheValuesAndPlacesItsMembersGive() {
    Site site = compileDesignWithEveryBlock();

    assertEquals("minecraft:the_nether", site.dimension());
    assertEquals(new Box(new Position(-5, 0, 0), new Position(10, 10, 10)), site.bounds());
    assertEquals(
        List.of(
            new Site.Element(
                "alpha",
                new Place.Position("design.ae", 1, 7),
                new Box(new Position(0, 0, 0), new Position(1, 1, 1)),
                "assembly:slab",
                true)),
        site.elements());
    assertEquals(Map.of("alpha", Set.of("core:base")), site.roles());
    assertEquals(
        List.of(
            new Site.Downgrade(
                "alpha", "AE4171", "said \"so\" \\ here", new Place.Position("design.ae", 7, 26))),
        site.downgrades());
    assertEquals(
        List.of(
            new Site.View("room", "top", new Box(new Position(2, 0, 0), new Position(3, 1, 1)))),
        site.views());
    assertEquals(
        List.of(new Box(new Position(4, 0, 0), new Position(5, 1, 1))), site.protections());
    assertEquals(
        Map.of(
            "area",
            new Site.MemberValue.BoxValue(new Box(new Position(6, 0, 0), new Position(7, 1, 1))),
            "count",
            new Site.MemberValue.IntegerValue(Long.MIN_VALUE),
            "points",
            new Site.MemberValue.PositionsValue(
                List.of(new Position(1, 2, 3), new Position(4, 5, 6))),
            "id",
            new Site.MemberValue.ResourceIdValue("example:thing"),
            "partner",
            new Site.MemberValue.ElementValue("alpha"),
            "slot",
            new Site.MemberValue.SlotValue("left"),
            "shape",
            new Site.MemberValue.DataFileValue("data/shape.json")),
        site.extensions().getFirst().members());
    assertEquals(new Place.Position("design.ae", 10, 8), site.extensions().getFirst().place());
  }

  private static Site compileDesignWithEveryBlock() {
    Kinds kinds =
        TestSites.kinds(
            Map.of(
                "example.first",
                Map.of(
                    "gadget",
                    Map.of(
                        "area", Kinds.Type.BOX,
                        "count", Kinds.Type.INTEGER,
                        "points", Kinds.Type.POSITIONS,
                        "id", Kinds.Type.RESOURCE_ID,
                        "partner", Kinds.Type.ELEMENT,
                        "slot", Kinds.Type.SLOT,
                        "shape", Kinds.Type.DATA_FILE))));
    String design =
        """
        cells alpha {
          box = { min = [0, 0, 0] max = [1, 1, 1] }
          block = "assembly:slab"
          adopt = in_place
        }
        owns alpha { roles = ["core:base"] }
        downgrade alpha { code = "AE4171" reason = "said \\"so\\" \\\\ here" }
        view room { look = top box = { min = [2, 0, 0] max = [3, 1, 1] } }
        protection guard { box = { min = [4, 0, 0] max = [5, 1, 1] } }
        gadget tool {
          area = { min = [6, 0, 0] max = [7, 1, 1] }
          count = -9223372036854775808
          points = [[1, 2, 3], [4, 5, 6]]
          id = "example:thing"
          partner = alpha
          slot = left
          shape = "shape.json"
        }
        """;
    var files =
        files(
            "site.ae",
            SITE.replace("  bounds =", "  uses = [\"example.first\"]\n  bounds ="),
            "design.ae",
            design);
    files.put("data/shape.json", new byte[0]);

    return compiled(files, kinds);
  }

  @Test
  void aFormFindingIsPlacedAtTheNameOfTheBoxMember() {
    String design =
        """
        cells far { box = { min = [0, 0, 0] max = [30, 1, 1] } block = "assembly:slab" }
        protection one { box = { min = [0, 0, 0] max = [2, 2, 2] } }
        protection two { box = { min = [2, 2, 2] max = [3, 3, 3] } }
        """;

    List<Finding> findings = TestSites.check(files("site.ae", SITE, "design.ae", design));

    assertEquals(
        List.of(
            new Place.Position("design.ae", 1, 13),
            new Place.Position("design.ae", 2, 18),
            new Place.Position("design.ae", 3, 18)),
        findings.stream().map(Finding::place).toList());
  }

  @Test
  void overlappingProtectionsEachProduceAFormFinding() {
    String design =
        """
        protection one { box = { min = [0, 0, 0] max = [2, 2, 2] } }
        protection two { box = { min = [2, 2, 2] max = [3, 3, 3] } }
        """;

    assertEquals(
        List.of(Code.OVERLAPPING_PROTECTIONS, Code.OVERLAPPING_PROTECTIONS),
        TestSites.check(files("site.ae", SITE, "design.ae", design)).stream()
            .map(Finding::code)
            .toList());
  }

  @Test
  void extensionKindKeepsItsExactNameAndRegisteringComponent() {
    Kinds kinds = TestSites.kinds(Map.of("example.first", Map.of("unusual_name", Map.of())));
    var files =
        files(
            "site.ae",
            SITE.replace("  bounds =", "  uses = [\"example.first\"]\n  bounds ="),
            "design.ae",
            "unusual_name item {}");

    Site site =
        switch (TestSites.compile(files, kinds)) {
          case Outcome.Done<Site> done -> done.value();
          case Outcome.Refused<Site> refused -> throw new AssertionError(refused.findings());
        };

    assertEquals("unusual_name", site.extensions().getFirst().kind());
    assertEquals("example.first", site.extensions().getFirst().component());
  }

  @Test
  void nestedPositionsChangeTheModelFingerprintButLayoutDoesNot() {
    Kinds kinds =
        TestSites.kinds(
            Map.of("example.first", Map.of("route", Map.of("points", Kinds.Type.POSITIONS))));
    String siteText = SITE.replace("  bounds =", "  uses = [\"example.first\"]\n  bounds =");
    var original =
        TestSites.compile(
            files("site.ae", siteText, "design.ae", "route path { points = [[1,2,3]] }"), kinds);
    var reformatted =
        TestSites.compile(
            files("site.ae", siteText, "design.ae", "route path { points = [ [ 1, 2, 3 ] ] }"),
            kinds);
    var changed =
        TestSites.compile(
            files("site.ae", siteText, "design.ae", "route path { points = [[1,2,4]] }"), kinds);

    Site first = (Site) assertInstanceOf(Outcome.Done.class, original).value();
    Site same = (Site) assertInstanceOf(Outcome.Done.class, reformatted).value();
    Site other = (Site) assertInstanceOf(Outcome.Done.class, changed).value();
    assertEquals(first.files(), same.files());
    assertNotEquals(first.files(), other.files());
    assertEquals(
        new Site.MemberValue.PositionsValue(List.of(new Position(1, 2, 3))),
        first.extensions().getFirst().members().get("points"));
  }

  @Test
  void unknownAndAmbiguousKindsAreBothReportedBeforeFormFindings() {
    Kinds kinds =
        TestSites.kinds(
            Map.of(
                "example.first", Map.of("widget", Map.of()),
                "example.second", Map.of("widget", Map.of())));
    var files =
        files(
            "site.ae",
            SITE.replace(
                "  bounds =", "  uses = [\"example.first\", \"example.second\"]\n  bounds ="),
            "a.ae",
            "unknown a {}\nwidget b {}",
            "zeta.ae",
            ZETA.replace("[3, 4, 5]", "[30, 4, 5]"));

    Outcome.Refused<Site> refused =
        switch (TestSites.compile(files, kinds)) {
          case Outcome.Refused<Site> result -> result;
          case Outcome.Done<Site> _ -> throw new AssertionError("expected refusal");
        };

    assertEquals(
        List.of(Cause.NOT_ACCEPTED, Cause.AMBIGUOUS),
        refused.findings().stream().map(Finding::cause).toList());
  }
}

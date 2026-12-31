package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins the binding of a member a kind declares as a list of records: the value must be a list of
/// records, each record holds the fields once and each of its type, and a finding is placed where
/// the language contract puts it.
class RecordsBindingTest {
  private static final String SITE =
      "site hall { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.lots\"] }\n";

  private static final Kinds KINDS =
      TestSites.declaredKinds(
          Map.of(
              "example.lots",
              Map.of(
                  "plot",
                  members(
                      "name", Kinds.Declared.required(Kinds.Type.RESOURCE_ID),
                      "lots",
                          new Kinds.Declared(
                              Kinds.Type.RECORDS,
                              false,
                              List.of(),
                              List.of(
                                  new Kinds.Field("area", Kinds.Type.BOX, List.of()),
                                  new Kinds.Field("floors", Kinds.Type.INTEGER, List.of()),
                                  new Kinds.Field("owner", Kinds.Type.RESOURCE_ID, List.of()),
                                  new Kinds.Field(
                                      "use", Kinds.Type.CHOICE, List.of("shop", "home"))),
                              false),
                      "extra",
                          new Kinds.Declared(
                              Kinds.Type.RECORDS,
                              true,
                              List.of(),
                              List.of(new Kinds.Field("n", Kinds.Type.INTEGER, List.of())),
                              false)))),
          Map.of());

  private static final String LOT =
      "{ area = { min = [0, 0, 0] max = [2, 3, 4] } floors = 3 owner = \"town:hall\" "
          + "use = home }";

  private static Map<String, Kinds.Declared> members(Object... namesAndMembers) {
    var members = new TreeMap<String, Kinds.Declared>();
    for (int i = 0; i < namesAndMembers.length; i += 2) {
      members.put((String) namesAndMembers[i], (Kinds.Declared) namesAndMembers[i + 1]);
    }
    return members;
  }

  private static Map<String, byte[]> files(String design) {
    return Map.of(
        "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
        "design.ae", design.getBytes(StandardCharsets.UTF_8));
  }

  /// A block of the kind whose list is the text given.
  private static String plot(String lots) {
    return "plot p {\n  name = \"town:plot\"\n  lots = " + lots + "\n}\n";
  }

  /// The findings as `code cause line:column member`, in the order the compile gives them.
  private static List<String> findings(String design) {
    return TestSites.check(files(design), KINDS).stream().map(RecordsBindingTest::entry).toList();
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

  private static Site site(String design) {
    Outcome<Site> compiled = TestSites.compile(files(design), KINDS);
    return (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
  }

  @Test
  void aListOfRecordsBindsAndKeepsEachFieldAsTheValueOfItsType() {
    var box = new Box(new Position(0, 0, 0), new Position(2, 3, 4));
    Map<String, Site.MemberValue> held =
        site(plot("[" + LOT + ", " + LOT + "]")).extensions().getFirst().members();

    var record =
        Map.<String, Site.MemberValue>of(
            "area", new Site.MemberValue.BoxValue(box),
            "floors", new Site.MemberValue.IntegerValue(3),
            "owner", new Site.MemberValue.ResourceIdValue("town:hall"),
            "use", new Site.MemberValue.ChoiceValue("home"));
    assertEquals(new Site.MemberValue.RecordsValue(List.of(record, record)), held.get("lots"));
    assertEquals(Set.of("lots", "name"), held.keySet());
  }

  @Test
  void bindingCaptureKeepsRecordValuesAndTheFullValueRange() {
    String design = plot("[" + LOT + ", " + LOT + "]");
    var value =
        SiteCheck.inspect(files(design), KINDS, _ -> true)
            .elements()
            .orElseThrow()
            .getFirst()
            .members()
            .get("lots");
    var records = (org.assemblyengine.canonical.json.JsonArray) value.value();
    assertEquals(2, records.elements().size());
    var record = (org.assemblyengine.canonical.json.JsonObject) records.elements().getLast();
    assertEquals(
        new org.assemblyengine.canonical.json.JsonInteger(3), record.members().get("floors"));
    assertEquals(new Place.Position("design.ae", 3, 10), value.start());
    assertEquals(
        new Place.Position("design.ae", 3, 10 + ("[" + LOT + ", " + LOT + "]").length()),
        value.end());
  }

  @Test
  void anEmptyListBindsAndAnOptionalListMayBeLeftOut() {
    assertEquals(List.of(), findings(plot("[]")));
    assertEquals(
        new Site.MemberValue.RecordsValue(List.of()),
        site(plot("[]")).extensions().getFirst().members().get("lots"));

    String given = "plot p { name = \"town:plot\" lots = [] extra = [{ n = 1 }, { n = 2 }] }\n";
    assertEquals(
        new Site.MemberValue.RecordsValue(
            List.of(
                Map.of("n", new Site.MemberValue.IntegerValue(1)),
                Map.of("n", new Site.MemberValue.IntegerValue(2)))),
        site(given).extensions().getFirst().members().get("extra"));
  }

  @Test
  void aRequiredListLeftOutIsMissingAtTheBlockType() {
    assertEquals(List.of("AE2003 missing 1:1 lots"), findings("plot p { name = \"town:plot\" }\n"));
  }

  @Test
  void aValueThatIsNoListOfRecordsIsWrongTypeAtItsFirstCharacterAndNothingInsideIsLookedAt() {
    String start = "plot p { name = \"town:plot\" lots = ";
    String expected = "AE2004 wrong_type 1:" + (start.length() + 1) + " lots";

    for (String value : List.of("{ floors = \"x\" }", "[1, 2]", "\"x\"", "3", "[[1]]")) {
      assertEquals(List.of(expected), findings(start + value + " }\n"), value);
    }
  }

  @Test
  void aFieldsFindingIsPlacedAtTheRecordsBraceItsNameOrItsValue() {
    String design =
        """
        plot p {
          name = "town:plot"
          lots = [
            {
              floors = 1
              speed = 2
              floors = 2
              owner = "town:hall"
              use = home
            },
            {}
          ]
        }
        """;

    assertEquals(
        List.of(
            "AE2003 missing 4:5 area",
            "AE2003 duplicate 5:7 floors",
            "AE2003 unknown 6:7 speed",
            "AE2003 duplicate 7:7 floors",
            "AE2003 missing 11:5 area",
            "AE2003 missing 11:5 floors",
            "AE2003 missing 11:5 owner",
            "AE2003 missing 11:5 use"),
        findings(design));
  }

  @Test
  void theValueOfEachFieldIsCheckedAgainstTheFieldsType() {
    String design =
        """
        plot p {
          name = "town:plot"
          lots = [
            {
              area = 5
              floors = "3"
              owner = 7
              use = 1
            },
            {
              area = {
                min = [3, 0, 0]
                max = [1, 0, 0]
              }
              floors = [3]
              owner = "Bad Id"
              use = office
            }
          ]
        }
        """;

    assertEquals(
        List.of(
            "AE2004 wrong_type 5:14 area",
            "AE2004 wrong_type 6:16 floors",
            "AE2004 wrong_type 7:15 owner",
            "AE2004 wrong_type 8:13 use",
            "AE2004 inverted_box 11:7 area",
            "AE2004 wrong_type 15:16 floors",
            "AE2004 malformed_resource_id 16:15 owner",
            "AE2500 unsupported_choice 17:13 use"),
        findings(design));
  }

  @Test
  void aFieldThatHoldsAListOrARecordInsteadOfAScalarIsWrongType() {
    String design =
        """
        plot p {
          name = "town:plot"
          lots = [
            {
              area = { min = [0, 0, 0] max = [1, 1, 1] }
              floors = { n = 1 }
              owner = ["a:b"]
              use = [home]
            }
          ]
        }
        """;

    assertEquals(
        List.of(
            "AE2004 wrong_type 6:16 floors",
            "AE2004 wrong_type 7:15 owner",
            "AE2004 wrong_type 8:13 use"),
        findings(design));
  }

  @Test
  void aBoxFieldHasItsOwnMissingMemberPlacedAtTheFieldsName() {
    String design =
        """
        plot p {
          name = "town:plot"
          lots = [
            {
              area = {
                min = [0, 0, 0]
              }
              floors = 1
              owner = "a:b"
              use = home
            }
          ]
        }
        """;

    assertEquals(List.of("AE2003 missing 5:7 max"), findings(design));
    var finding = TestSites.check(files(design), KINDS).getFirst();
    var explanation = RecordsEditorTest.explain(design, finding);
    assertTrue(explanation.facts().contains(new Explanation.Fact("expected_type", "POINT")));
    assertTrue(explanation.steps().getFirst().text().contains("`max = [x, y, z]` inside the box"));
  }

  @Test
  void eachDuplicateCornerPointsToTheOtherInItsOwnRecord() {
    String repeated = LOT.replace("min = [0, 0, 0]", "min = [0, 0, 0] min = [1, 1, 1]");
    String design = plot("[" + LOT + ", " + repeated + ", " + LOT + "]");
    var findings = TestSites.check(files(design), KINDS);
    assertEquals(2, findings.size());
    int first = design.indexOf("min = [0", design.indexOf(", { area"));
    int second = design.indexOf("min = [1");
    var ranges =
        List.of(
            new EditorQuery.Range("design.ae", second, second + 3),
            new EditorQuery.Range("design.ae", first, first + 3));
    for (int i = 0; i < findings.size(); i++) {
      var explanation = RecordsEditorTest.explain(design, findings.get(i));
      assertTrue(explanation.facts().contains(new Explanation.Fact("occurrences", "2")));
      assertEquals(
          List.of(ranges.get(i)),
          explanation.related().stream().map(Explanation.Related::range).toList());
    }
  }

  @Test
  void aListOfRecordsRepeatedInABlockHasEachValueCheckedAsIfItWereTheOnlyOne() {
    String design =
        """
        plot p {
          name = "town:plot"
          lots = []
          lots = [
            {
              floors = 1
            }
          ]
        }
        """;

    assertEquals(
        List.of(
            "AE2003 duplicate 3:3 lots",
            "AE2003 duplicate 4:3 lots",
            "AE2003 missing 5:5 area",
            "AE2003 missing 5:5 owner",
            "AE2003 missing 5:5 use"),
        findings(design));
  }

  @Test
  void theLayoutOfAListOfRecordsDoesNotChangeTheFingerprintOfTheFileButACommentDoes() {
    String oneLine = plot("[" + LOT + "]");
    String lines =
        plot(
            """
            [
                {
                  area = { min = [0, 0, 0] max = [2, 3, 4] }
                  floors = 3
                  owner = "town:hall"
                  use = home
                }
              ]\
            """);
    String commented = lines.replace("[\n", "[\n    # the first\n");

    assertEquals(site(oneLine).files(), site(lines).files());
    assertNotEquals(site(oneLine).files(), site(commented).files());
  }
}

package org.assemblyengine.engine.language;

import static org.assemblyengine.engine.DeclaredCompletions.field;
import static org.assemblyengine.engine.DeclaredCompletions.word;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.Explainer;
import org.junit.jupiter.api.Test;

/// What the editor offers and says for a member that is a list of records: the fields in its hover,
/// the fields and the words of a choice field in its completion, and the explanation of a finding
/// about a field, which names the record and its fields and not the block's own members.
class RecordsEditorTest {
  private static final String SITE = "site test { uses = [\"example.lots\"] }";
  private static final EditorResult.Kind PLOT = plot();

  private static EditorResult.Kind plot() {
    var members = new LinkedHashMap<String, String>();
    members.put("lots", "RECORDS");
    members.put("name", "RESOURCE_ID");
    // A member of the block that is named as a field of its records, with words of its own.
    members.put("use", "CHOICE");
    return new EditorResult.Kind(
        "example.lots",
        "plot",
        members,
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("lots"),
        Map.of("use", List.of("park", "road")),
        Map.of(
            "lots",
            List.of(
                new EditorResult.Field("area", "BOX", List.of()),
                new EditorResult.Field("floors", "INTEGER", List.of()),
                new EditorResult.Field("use", "CHOICE", List.of("shop", "home")))));
  }

  private static EditorQueries queries(String design) {
    return new EditorQueries(result("a.ae", design));
  }

  private static EditorResult result(String path, String design) {
    return new EditorResult(
        List.of(),
        Map.of(
            "site.ae",
            new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
            path,
            new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
        List.of(),
        Optional.empty(),
        Optional.of(new EditorResult.Metadata(List.of(PLOT), Map.of(), List.of())),
        Optional.empty(),
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of()));
  }

  private static EditorQuery.Completion member(String label, String type) {
    return field(label, type, !label.equals("lots"));
  }

  /// The completions at the end of the text, where the cursor stands.
  private static List<EditorQuery.Completion> completion(String design) {
    return queries(design).completion("a.ae", design.length());
  }

  @Test
  void aRecordsMemberIsOfferedInABlockBodyWithItsTypeName() {
    var offers = completion("plot p {\n  ");
    var rows = offers.getFirst();
    assertEquals("lots", rows.label());
    assertEquals("RECORDS", rows.detail());
    var info = (EditorQuery.FieldInfo) rows.info().orElseThrow();
    assertEquals(false, info.required());
    assertTrue(info.guidance().orElseThrow().contains("a lot"), info::toString);
    assertEquals(
        List.of(member("name", "RESOURCE_ID"), member("use", "CHOICE")),
        offers.subList(1, offers.size()));
  }

  @Test
  void aMemberHoverGivesTheTypeThePresenceAndTheFieldsInDeclarationOrder() {
    String design = "plot p { lots = [] name = \"a:b\" }";

    var doc = queries(design).hover("a.ae", design.indexOf("lots")).orElseThrow().doc();

    assertEquals("lots: RECORDS (optional)", doc.title());
    assertEquals("Fields", doc.sections().getFirst().heading());
    assertEquals(
        List.of("area: BOX", "floors: INTEGER", "use: CHOICE"), doc.sections().getFirst().items());
    assertEquals(1, doc.sections().size());
  }

  @Test
  void aKindHoverMarksTheRecordsMemberAndListsItsFields() {
    var doc = queries("plot p {}").hover("a.ae", 0).orElseThrow().doc();

    assertTrue(doc.title().contains("lots?: RECORDS"), doc.title());
    String members = String.join("\n", doc.sections().getFirst().items());
    assertTrue(members.contains("`lots` (RECORDS, optional)"), members);
    assertTrue(
        members.contains("each record holding `area` (BOX), `floors` (INTEGER), `use` (CHOICE)"),
        members);
    assertTrue(doc.example().orElseThrow().contains("lots = []"), doc.example().get());
  }

  @Test
  void insideARecordTheFieldsItDoesNotHoldYetAreOffered() {
    assertEquals(
        List.of(member("area", "BOX"), member("use", "CHOICE")),
        completion("plot p { lots = [ { floors = 1 "));
    assertEquals(
        List.of(member("area", "BOX"), member("floors", "INTEGER"), member("use", "CHOICE")),
        completion("plot p { lots = [ { "));
    assertEquals(List.of(), completion("plot p { lots = [ { area = {} floors = 1 use = home "));
  }

  /// The completions at the bar in the text, which is not part of the design.
  private static List<EditorQuery.Completion> completionAtBar(String marked) {
    return queries(marked.replace("|", "")).completion("a.ae", marked.indexOf('|'));
  }

  @Test
  void aRecordClosedAroundTheCursorOffersTheSameFieldsAsOneStillBeingWritten() {
    assertEquals(
        List.of(member("area", "BOX"), member("use", "CHOICE")),
        completionAtBar("plot p { lots = [ { floors = 1 | } ] name = \"a:b\" }"));
    assertEquals(
        List.of(word("shop"), word("home")),
        completionAtBar("plot p { lots = [ { use = | } ] name = \"a:b\" }"));
    assertEquals(
        List.of(member("area", "BOX"), member("floors", "INTEGER")),
        completionAtBar("plot p { lots = [ { area = {} } , { use = home | } ] }"));
    assertEquals(List.of(), completionAtBar("plot p { lots = [ { area = { | } } ] }"));
    assertEquals(List.of(), completionAtBar("plot p { lots = [ { floors = 1 } , | ] }"));
  }

  @Test
  void assignmentsAfterTheCursorHideOnlyTheFieldsInThatRow() {
    assertEquals(
        List.of(member("use", "CHOICE")),
        completionAtBar(
            "plot p { lots = [ { | area = { min = [0,0,0] max = [1,1,1] } floors = 2 }, { use ="
                + " home } ] }"));
    assertEquals(
        List.of(member("area", "BOX")),
        completionAtBar("plot p { lots = [ { area = {} }, { floors = 1 | use = home } ] }"));
  }

  @Test
  void aFieldIsOfferedOnlyWhenItStartsWithWhatIsWritten() {
    assertEquals(List.of(member("floors", "INTEGER")), completion("plot p { lots = [ { fl"));
  }

  @Test
  void aRecordOfASecondItemOffersItsOwnFieldsAndNotTheFirstRecordsHeld() {
    assertEquals(
        List.of(member("area", "BOX"), member("floors", "INTEGER")),
        completion("plot p { lots = [ { use = home }, { use = shop "));
  }

  @Test
  void aChoiceFieldOffersItsOwnWordsAndNotThoseOfABlockMemberOfTheSameName() {
    assertEquals(List.of(word("shop"), word("home")), completion("plot p { lots = [ { use = "));
    assertEquals(List.of(word("shop"), word("home")), completion("plot p { lots = [ { use = s"));
    assertEquals(List.of(word("park"), word("road")), completion("plot p { use = "));
  }

  @Test
  void nothingIsOfferedBetweenRecordsOrInAFieldOfAnotherType() {
    assertEquals(List.of(), completion("plot p { lots = [ { floors = 1 }, "));
    assertEquals(List.of(), completion("plot p { lots = [ { floors = "));
    assertEquals(List.of(), completion("plot p { lots = [ { area = { "));
  }

  static Explanation explain(String design, Finding finding) {
    String path = ((Place.Position) finding.place()).path();
    return new Explainer(result(path, design)).explain(finding);
  }

  private static Finding.Named at(Code code, Cause cause, String design, int offset, String name) {
    int line = (int) design.substring(0, offset).chars().filter(c -> c == '\n').count() + 1;
    int column = offset - design.lastIndexOf('\n', offset - 1);
    return new Finding.Named(code, cause, new Place.Position("a.ae", line, column), name);
  }

  private static final String DESIGN =
      """
      plot p {
        lots = [
          {
            floors = 1
            floors = 2
            speed = 3
            use = shed
          }
        ]
      }
      """;

  @Test
  void anUnknownFieldIsExplainedWithTheFieldsOfTheRecordAndNotTheMembersOfTheBlock() {
    Explanation explanation =
        explain(DESIGN, at(Code.MEMBER, Cause.UNKNOWN, DESIGN, DESIGN.indexOf("speed"), "speed"));

    assertEquals(
        "A lot of `plot p` has no field `speed`; the available fields are `area` (BOX).",
        explanation.summary());
    assertTrue(
        explanation
            .facts()
            .contains(
                new Explanation.Fact(
                    "declared_fields", "`area` (BOX), `floors` (INTEGER), `use` (CHOICE)")));
  }

  @Test
  void aMissingFieldIsExplainedAtTheBraceOfTheRecordWithItsType() {
    Explanation explanation =
        explain(
            DESIGN,
            at(Code.MEMBER, Cause.MISSING, DESIGN, DESIGN.indexOf("{\n      floors"), "area"));

    assertEquals(
        "A lot of `plot p` is missing `area`, a box, written"
            + " `{ min = [x, y, z] max = [x, y, z] }`.",
        explanation.summary());
  }

  @Test
  void aMemberTheBoxOfAFieldMissesIsExplainedAsTheBoxsAndNotAsAFieldOfTheRecord() {
    String design =
        "plot p {\n  lots = [\n    {\n      area = { min = [0, 0, 0] }\n    }\n  ]\n}\n";

    Explanation explanation =
        explain(design, at(Code.MEMBER, Cause.MISSING, design, design.indexOf("area"), "max"));

    assertTrue(explanation.summary().contains("The box `area`"), explanation.summary());
    assertTrue(explanation.facts().contains(new Explanation.Fact("expected_type", "POINT")));
    assertTrue(explanation.steps().getFirst().text().contains("`max = [x, y, z]` inside the box"));
  }

  @Test
  void aRepeatedCornerIsRelatedOnlyToOthersInItsOwnBox() {
    String design =
        """
        plot p {
          lots = [
            { area = { min = [0,0,0] max = [1,1,1] } },
            { area = { min = [0,0,0] max = [2,2,2]
                       max = [3,3,3] } },
            { area = { min = [0,0,0] max = [4,4,4] } }
          ]
        }
        """;
    int first = design.indexOf("max = [2");
    int second = design.indexOf("max = [3");
    Explanation explanation =
        explain(design, at(Code.MEMBER, Cause.DUPLICATE, design, second, "max"));
    assertTrue(explanation.summary().contains("The box `area`"), explanation.summary());
    assertTrue(explanation.facts().contains(new Explanation.Fact("occurrences", "2")));
    assertEquals(
        List.of(new EditorQuery.Range("a.ae", first, first + 3)),
        explanation.related().stream().map(Explanation.Related::range).toList());
  }

  @Test
  void aRepeatedFieldIsExplainedAsOneOfTheRecord() {
    Explanation explanation =
        explain(
            DESIGN,
            at(Code.MEMBER, Cause.DUPLICATE, DESIGN, DESIGN.indexOf("floors = 2"), "floors"));

    assertEquals(
        "A lot of `plot p` gives `floors` more than once, so it does not say which"
            + " value applies.",
        explanation.summary());
  }

  @Test
  void aChoiceFieldThatTakesNoSuchWordIsExplainedWithTheWordsOfTheField() {
    Explanation explanation =
        explain(
            DESIGN,
            at(Code.CHOICE, Cause.UNSUPPORTED_CHOICE, DESIGN, DESIGN.indexOf("shed"), "use"));

    assertEquals(
        "`use` of a lot of `plot p` takes one of `shop`, `home`, but it"
            + " holds the word `shed`.",
        explanation.summary());
  }

  @Test
  void aFieldOfTheWrongTypeIsExplainedWithTheTypeOfTheField() {
    String design = DESIGN.replace("floors = 1", "floors = \"one\"");
    Explanation explanation =
        explain(
            design, at(Code.VALUE, Cause.WRONG_TYPE, design, design.indexOf("\"one\""), "floors"));

    assertTrue(
        explanation.summary().contains("must be an integer, such as `4`"), explanation.summary());
  }

  @Test
  void aFindingAboutTheRecordsMemberItselfIsStillExplainedAsAboutTheBlockMember() {
    String design = "plot p {\n  lots = {}\n}\n";
    Explanation explanation =
        explain(design, at(Code.VALUE, Cause.WRONG_TYPE, design, design.indexOf("{}"), "lots"));

    assertTrue(
        explanation.summary().startsWith("`lots` of `plot p` must be a list of records"),
        explanation.summary());
  }
}

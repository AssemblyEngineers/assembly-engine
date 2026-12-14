package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Pins the binding of members a kind declares as optional and as choices: a block may leave out an
/// optional member and has the ones it holds checked as any other, and a choice takes one of its
/// words and gives a finding of its own for another string.
class OptionalChoiceBindingTest {
  private static final String SITE =
      "site hall { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.roads\"] }\n";
  private static final String BASE =
      "class = \"transport:freeway_13\" points = [[1, 2, 3]] mode = tunnel";

  private static final Kinds KINDS =
      TestSites.declaredKinds(
          Map.of(
              "example.roads",
              Map.of(
                  "route",
                  members(
                      "class", Kinds.Declared.required(Kinds.Type.RESOURCE_ID),
                      "points", Kinds.Declared.required(Kinds.Type.POSITIONS),
                      "solved",
                          new Kinds.Declared(
                              Kinds.Type.DATA_FILE, true, List.of(), List.of(), false),
                      "mode",
                          new Kinds.Declared(
                              Kinds.Type.CHOICE,
                              false,
                              List.of("surface", "tunnel", "viaduct"),
                              List.of(),
                              false),
                      "grade",
                          new Kinds.Declared(
                              Kinds.Type.CHOICE,
                              true,
                              List.of("flat", "steep"),
                              List.of(),
                              false)))),
          Map.of());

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
        "design.ae", design.getBytes(StandardCharsets.UTF_8),
        "data/shape.txt", new byte[0]);
  }

  /// A block of the kind with the members given after the three that are always there.
  private static String route(String more) {
    return "route r { " + BASE + " " + more + " }\n";
  }

  /// A finding as `findings` writes it, where `at` is the last text in the design that is a
  /// member's value, since the members that come before it hold values of their own.
  private static String found(String design, String code, String cause, String at, String named) {
    return code + " " + cause + " 1:" + (design.lastIndexOf(at) + 1) + " " + named;
  }

  private static List<String> findings(String design) {
    return TestSites.check(files(design), KINDS).stream()
        .map(finding -> {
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
        })
        .toList();
  }

  @Test
  void aBlockMayLeaveOutEveryOptionalMember() {
    assertEquals(List.of(), findings(route("")));
  }

  @Test
  void aBlockThatGivesTheOptionalMembersHasThemCheckedAsAnyOther() {
    assertEquals(List.of(), findings(route("solved = \"shape.txt\" grade = steep")));

    String wrong = route("solved = 1");
    assertEquals(List.of(found(wrong, "AE2004", "wrong_type", "1 }", "solved")), findings(wrong));

    String unsupported = route("grade = sloped");
    assertEquals(
        List.of(found(unsupported, "AE2500", "unsupported_choice", "sloped", "grade")),
        findings(unsupported));
  }

  @Test
  void eachMissingRequiredMemberIsAFindingAtTheBlockTypeAndNoOptionalMemberIs() {
    assertEquals(
        List.of("AE2003 missing 1:1 class", "AE2003 missing 1:1 mode"),
        findings("route r { points = [[1, 2, 3]] }\n"));
  }

  @Test
  void aWordThatIsNoWordOfAChoiceIsFoundAtTheWord() {
    String design = route("").replace("tunnel", "bridge");

    assertEquals(
        List.of(found(design, "AE2500", "unsupported_choice", "bridge", "mode")), findings(design));
  }

  @Test
  void aWordIsComparedWholeAndNotByItsStart() {
    String design = route("").replace("tunnel", "tunnels");

    assertEquals(
        List.of(found(design, "AE2500", "unsupported_choice", "tunnels", "mode")),
        findings(design));
  }

  @Test
  void aStringInAChoiceIsQuotedWordAtItsOpeningQuoteBeforeAnyUnsupportedChoice() {
    // A string is found as quoted whether it holds a word of the choice, another word, an escaped
    // quote or nothing.
    for (String written : List.of("\"tunnel\"", "\"bridge\"", "\"tun\\\"nel\"", "\"\"")) {
      String design = route("").replace("tunnel", written);

      assertEquals(
          List.of(found(design, "AE2004", "quoted_word", written, "mode")),
          findings(design),
          written);
    }
  }

  @Test
  void aValueThatIsNoWordIsWrongTypeAloneForAChoice() {
    for (String value : List.of("1", "[tunnel]", "{}")) {
      String design = route("").replace("tunnel", value);

      assertEquals(
          List.of(found(design, "AE2004", "wrong_type", value, "mode")), findings(design), value);
    }
  }

  @Test
  void theSiteHoldsTheWordTheChoiceGaveAndNothingForAnOptionalMemberLeftOut() {
    Outcome<Site> compiled = TestSites.compile(files(route("grade = flat")), KINDS);

    Site site = (Site) assertInstanceOf(Outcome.Done.class, compiled).value();
    Map<String, Site.MemberValue> members = site.extensions().getFirst().members();

    assertEquals(new Site.MemberValue.ChoiceValue("tunnel"), members.get("mode"));
    assertEquals(new Site.MemberValue.ChoiceValue("flat"), members.get("grade"));
    assertEquals(Set.of("class", "grade", "mode", "points"), members.keySet());
  }

  @Test
  void theChoiceFindingIsACodeOfItsOwnAndNotACauseOfTheValueCode() {
    List<Finding> found = TestSites.check(files(route("").replace("tunnel", "bridge")), KINDS);

    assertEquals(Code.CHOICE, found.getFirst().code());
    assertEquals(Cause.UNSUPPORTED_CHOICE, found.getFirst().cause());
    assertEquals(
        "The value of mode is not one of its choices: unsupported_choice.",
        found.getFirst().message());
  }
}

package org.assemblyengine.engine.plan.element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins the reads of an element's settings: the setting each name stands for, what each typed read
/// gives or throws, and the refusal a read of a required setting without a value records.
class SettingReadsTest {
  private static final String COMPONENT = "fixture.settings";
  private static final Name GROUP = new Name("transport");
  private static final Member RADIUS = Member.required(new Name("min_radius"), Member.Type.INTEGER);
  private static final Member SPARE = Member.optional(new Name("spare"), Member.Type.INTEGER);
  private static final Member SPAN = Member.required(new Name("span"), Member.Type.BOX);
  private static final Member PATH = Member.required(new Name("path"), Member.Type.POSITIONS);
  private static final Member CLASS = Member.required(new Name("class"), Member.Type.RESOURCE_ID);
  private static final Member MODE =
      Member.choice(new Name("mode"), "surface", "tunnel", "viaduct");
  private static final Member GRADE = Member.number(new Name("grade"));
  private static final Member STRETCHES =
      Member.records(
          new Name("stretches"),
          Member.required(new Name("from"), Member.Type.INTEGER),
          Member.choice(new Name("kind"), "flat", "steep"));
  private static final SettingsDeclaration DECLARED =
      new SettingsDeclaration(
          GROUP, List.of(RADIUS, SPARE, SPAN, PATH, CLASS, MODE, GRADE, STRETCHES));
  private static final Site.Extension ELEMENT =
      new Site.Extension(
          "r1", new Place.Position("r1.ae", 1, 7), COMPONENT, "route", Map.of(), Map.of());
  private static final Box BOX = new Box(new Position(0, 0, 0), new Position(2, 3, 4));

  private static Site.Settings held() {
    return new Site.Settings(
        "transport",
        COMPONENT,
        Map.of(
            "min_radius", new Site.MemberValue.IntegerValue(48),
            "span", new Site.MemberValue.BoxValue(BOX),
            "path", new Site.MemberValue.PositionsValue(List.of(new Position(1, 2, 3))),
            "class", new Site.MemberValue.ResourceIdValue("transport:freeway_13"),
            "mode", new Site.MemberValue.ChoiceValue("tunnel"),
            "grade", new Site.MemberValue.NumberValue(new Rational(25, 4)),
            "stretches",
                new Site.MemberValue.RecordsValue(
                    List.of(
                        Map.of(
                            "from", new Site.MemberValue.IntegerValue(7),
                            "kind", new Site.MemberValue.ChoiceValue("steep"))))));
  }

  private static Setting setting(Site.Settings block, String name, SettingRefusals refusals) {
    var group = new GroupSettings(Map.of(COMPONENT, DECLARED), Map.of("transport", block));
    return TestBlocks.ofRule(ELEMENT, List.of(), Map.of(), group.reads(ELEMENT, refusals))
        .setting(new Name(name));
  }

  private static Setting setting(String name) {
    return setting(held(), name, new SettingRefusals());
  }

  private static Setting absent(String name, SettingRefusals refusals) {
    var group = new GroupSettings(Map.of(COMPONENT, DECLARED), Map.of());
    return TestBlocks.ofRule(ELEMENT, List.of(), Map.of(), group.reads(ELEMENT, refusals))
        .setting(new Name(name));
  }

  @Test
  void eachTypedReadGivesTheValueTheBlockHoldsForTheSettingsOfThatType() {
    assertEquals(48, setting("min_radius").integer());
    assertEquals(BOX, setting("span").box());
    assertEquals(List.of(new Position(1, 2, 3)), setting("path").positions());
    assertEquals("transport:freeway_13", setting("class").resourceId());
    assertEquals(1, setting("mode").choice());
    assertEquals(new Rational(25, 4), setting("grade").number());
    assertEquals(1, setting("stretches").count());

    RecordValue record = setting("stretches").record(0);
    assertEquals(7, record.integer(new Name("from")));
    assertEquals(1, record.choice(new Name("kind")));
    assertEquals(7, record.integerOrDefault(STRETCHES.fields().getFirst()));
    assertEquals(1, record.choiceOrDefault(STRETCHES.fields().getLast()));
  }

  // The index of a choice is the place of its word among the words declared, so the first word is
  // 0 and the last is one less than the count, whatever the word between them gives.
  @Test
  void aChoiceReadGivesTheIndexOfTheWordForTheFirstAndTheLastWordAsForTheMiddleOne() {
    var words = List.of("surface", "tunnel", "viaduct");
    for (int index = 0; index < words.size(); index++) {
      var values = new java.util.HashMap<>(held().members());
      values.put("mode", new Site.MemberValue.ChoiceValue(words.get(index)));
      values.put(
          "stretches",
          new Site.MemberValue.RecordsValue(
              List.of(
                  Map.of(
                      "from", new Site.MemberValue.IntegerValue(7),
                      "kind", new Site.MemberValue.ChoiceValue(index == 0 ? "flat" : "steep")))));
      var block = new Site.Settings("transport", COMPONENT, values);

      assertEquals(index, setting(block, "mode", new SettingRefusals()).choice(), words.get(index));
      assertEquals(
          index == 0 ? 0 : 1,
          setting(block, "stretches", new SettingRefusals()).record(0).choice(new Name("kind")));
    }
  }

  @Test
  void aReadOfAnotherTypeThanTheSettingsThrowsAnIllegalArgumentExceptionBeforeAnyCheckOfAbsence() {
    // The setting `spare` is an integer the block leaves out: a read as a box is wrong by type,
    // and not absent.
    assertThrows(IllegalArgumentException.class, () -> setting("spare").box());
    assertThrows(IllegalArgumentException.class, () -> setting("min_radius").box());
    assertThrows(IllegalArgumentException.class, () -> setting("span").integer());
    assertThrows(IllegalArgumentException.class, () -> setting("class").positions());
    assertThrows(IllegalArgumentException.class, () -> setting("path").resourceId());
    assertThrows(IllegalArgumentException.class, () -> setting("grade").choice());
    assertThrows(IllegalArgumentException.class, () -> setting("mode").number());
    assertThrows(IllegalArgumentException.class, () -> setting("min_radius").count());
    assertThrows(IllegalArgumentException.class, () -> setting("min_radius").record(0));

    // A wrong read refuses nothing, even of a required setting no block was written for.
    var refusals = new SettingRefusals();
    assertThrows(IllegalArgumentException.class, () -> absent("min_radius", refusals).box());
    assertEquals(Optional.empty(), refusals.of("r1"));
  }

  @Test
  void aSettingTheGroupDoesNotDeclareIsRefusedAndSoIsAnyNameWhenTheComponentDeclaredNoGroup() {
    var group = new GroupSettings(Map.of(COMPONENT, DECLARED), Map.of());
    var none = new GroupSettings(Map.of(), Map.of());
    var refusals = new SettingRefusals();
    Element declared =
        TestBlocks.ofRule(ELEMENT, List.of(), Map.of(), group.reads(ELEMENT, refusals));
    Element undeclared =
        TestBlocks.ofRule(ELEMENT, List.of(), Map.of(), none.reads(ELEMENT, refusals));

    assertThrows(IllegalArgumentException.class, () -> declared.setting(new Name("speed")));
    assertThrows(IllegalArgumentException.class, () -> undeclared.setting(new Name("min_radius")));
    assertThrows(NullPointerException.class, () -> declared.setting(null));
    assertSame(Optional.empty(), refusals.of("r1"));
  }

  @Test
  void hasIsTrueForAHeldSettingFalseForOneTheBlockLeavesOutAndRefusedForARequiredOne() {
    assertFalse(setting("spare").has());
    assertThrows(IllegalArgumentException.class, () -> setting("min_radius").has());

    var withSpare =
        new Site.Settings(
            "transport", COMPONENT, Map.of("spare", new Site.MemberValue.IntegerValue(1)));
    assertTrue(setting(withSpare, "spare", new SettingRefusals()).has());

    // Without a block for the group an optional setting is absent too, and `has` records nothing.
    var refusals = new SettingRefusals();
    assertFalse(absent("spare", refusals).has());
    assertEquals(Optional.empty(), refusals.of("r1"));
  }

  @Test
  void aTypedReadOfAnOptionalSettingTheBlockLeavesOutThrowsAndRefusesNothing() {
    var refusals = new SettingRefusals();

    assertThrows(IllegalStateException.class, () -> absent("spare", refusals).integer());
    assertThrows(IllegalStateException.class, () -> setting(held(), "spare", refusals).integer());

    assertEquals(Optional.empty(), refusals.of("r1"));
    assertEquals(Map.of(), refusals.all());
  }

  @Test
  void aTypedReadOfARequiredSettingNoBlockWasWrittenForRecordsTheRefusalBeforeItThrows() {
    var refusals = new SettingRefusals();
    var thrown =
        assertThrows(IllegalStateException.class, () -> absent("min_radius", refusals).integer());

    assertEquals(Optional.of("min_radius in settings transport"), refusals.of("r1"));
    assertTrue(refusals.threw(thrown));

    // Another exception of a later call is not one a read threw, and a new call forgets this one.
    assertFalse(refusals.threw(new IllegalStateException("min_radius")));
    refusals.begin();
    assertFalse(refusals.threw(thrown));
    assertEquals(Optional.of("min_radius in settings transport"), refusals.of("r1"));
  }

  @Test
  void theFirstRefusalOfAnElementStandsWhateverReadFollows() {
    var refusals = new SettingRefusals();

    assertThrows(IllegalStateException.class, () -> absent("min_radius", refusals).integer());
    assertThrows(IllegalStateException.class, () -> absent("span", refusals).box());

    assertEquals(Map.of("r1", "min_radius in settings transport"), refusals.all());
  }

  @Test
  void aRecordOfAListThatTheIndexIsOutsideOfIsRefusedAfterTheValueIsLookedAt() {
    assertThrows(IllegalArgumentException.class, () -> setting("stretches").record(-1));
    assertThrows(IllegalArgumentException.class, () -> setting("stretches").record(1));

    // An absent list throws as absent before the index is looked at.
    var withoutList =
        new Site.Settings(
            "transport", COMPONENT, Map.of("min_radius", new Site.MemberValue.IntegerValue(1)));
    assertThrows(
        IllegalStateException.class,
        () -> setting(withoutList, "stretches", new SettingRefusals()).record(-1));
  }

  @Test
  void aBlockOfAnotherComponentsGroupOfTheSameNameIsNoBlockOfThisComponentsGroup() {
    var other =
        new Site.Settings(
            "transport",
            "fixture.other",
            Map.of("min_radius", new Site.MemberValue.IntegerValue(5)));
    var group = new GroupSettings(Map.of(COMPONENT, DECLARED), Map.of("transport", other));
    var refusals = new SettingRefusals();
    Setting radius =
        TestBlocks.ofRule(ELEMENT, List.of(), Map.of(), group.reads(ELEMENT, refusals))
            .setting(new Name("min_radius"));

    assertThrows(IllegalStateException.class, radius::integer);
    assertEquals(Optional.of("min_radius in settings transport"), refusals.of("r1"));
  }
}

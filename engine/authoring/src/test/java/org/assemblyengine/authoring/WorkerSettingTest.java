package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Pins a setting's reads where the settings case of the fixtures, whose settings are all integers,
/// does not reach: the type checked before the absence, the two messages of an absent required
/// setting, and the records of a setting.
class WorkerSettingTest {
  private static final Name GROUP = new Name("transport");
  private static final String COMPONENT = "fixture.routes";

  private static Setting setting(Member member, @Nullable Map<String, JsonValue> block) {
    var declaration = new SettingsDeclaration(GROUP, List.of(member));
    return new SiteSettings(
            List.of(new SiteSettings.Component(COMPONENT, true, Optional.of(declaration))),
            block == null ? Map.of() : Map.of(GROUP.text(), block))
        .setting(GROUP, member.name());
  }

  private static Member member(Member.Type type, Member.Presence presence) {
    return new Member(new Name("grade"), type, presence, List.of(), List.of());
  }

  @Test
  void theTypeIsCheckedBeforeTheAbsence() {
    Setting optional = setting(member(Member.Type.NUMBER, Member.Presence.OPTIONAL), Map.of());

    assertThrows(IllegalArgumentException.class, optional::integer);
    assertThrows(IllegalArgumentException.class, optional::box);
    assertThrows(IllegalArgumentException.class, optional::count);
    assertThrows(IllegalStateException.class, optional::number);
  }

  @Test
  void aRequiredSettingNamesItsBlockOnlyWhenTheSiteWritesNone() {
    Member required = member(Member.Type.INTEGER, Member.Presence.REQUIRED);

    IllegalStateException noBlock =
        assertThrows(IllegalStateException.class, () -> setting(required, null).integer());
    assertEquals("grade in settings transport", noBlock.getMessage());
    IllegalStateException leftOut =
        assertThrows(IllegalStateException.class, () -> setting(required, Map.of()).integer());
    assertNotEquals("grade in settings transport", leftOut.getMessage());
    assertThrows(IllegalArgumentException.class, () -> setting(required, null).has());
  }

  @Test
  void anOptionalSettingIsHeldOnlyWhenTheBlockHoldsIt() {
    Member optional = member(Member.Type.RESOURCE_ID, Member.Presence.OPTIONAL);

    assertFalse(setting(optional, null).has());
    assertFalse(setting(optional, Map.of("other", new JsonString("x"))).has());
    Setting held = setting(optional, Map.of("grade", new JsonString("minecraft:stone")));
    assertTrue(held.has());
    assertEquals("minecraft:stone", held.resourceId());
  }

  @Test
  void anIntegerListSettingIsReadInOrderWithTheEndsOfALong() {
    Member optional = member(Member.Type.INTEGERS, Member.Presence.OPTIONAL);
    Setting held =
        setting(
            optional,
            Map.of(
                "grade",
                new JsonArray(
                    List.of(
                        new JsonInteger(Long.MAX_VALUE),
                        new JsonInteger(2),
                        new JsonInteger(Long.MIN_VALUE),
                        new JsonInteger(2)))));

    assertTrue(held.has());
    assertEquals(List.of(Long.MAX_VALUE, 2L, Long.MIN_VALUE, 2L), held.integers());
    assertEquals(
        List.of(), setting(optional, Map.of("grade", new JsonArray(List.of()))).integers());
    assertThrows(IllegalArgumentException.class, held::integer);
    assertThrows(IllegalArgumentException.class, held::positions);
    assertThrows(IllegalStateException.class, () -> setting(optional, Map.of()).integers());
    assertThrows(
        IllegalArgumentException.class,
        () -> setting(member(Member.Type.INTEGER, Member.Presence.OPTIONAL), Map.of()).integers());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            setting(optional, Map.of("grade", new JsonArray(List.of(new JsonString("2")))))
                .integers());
  }

  @Test
  void aSettingsRecordsAreCountedAndReadByIndex() {
    var piers =
        new Member(
            new Name("grade"),
            Member.Type.RECORDS,
            Member.Presence.OPTIONAL,
            List.of(),
            List.of(new Member(new Name("at"), Member.Type.INTEGER)));
    Setting setting =
        setting(
            piers,
            Map.of(
                "grade",
                new JsonArray(
                    List.of(
                        new JsonObject(Map.of("at", new JsonInteger(3))),
                        new JsonObject(Map.of("at", new JsonInteger(8)))))));

    assertEquals(2, setting.count());
    assertEquals(8, setting.record(1).integer(new Name("at")));
    assertThrows(IllegalArgumentException.class, () -> setting.record(2));
    assertThrows(IllegalArgumentException.class, () -> setting.record(-1));
  }

  @Test
  void typedFallbackLookupsRecordExactlyWhatTheCallbackReads() {
    var level = optional("level", Member.Type.INTEGER);
    var grade = optional("grade", Member.Type.NUMBER);
    var mode = Member.optional(Member.choice(new Name("mode"), "slow", "fast"));
    var missing = optional("missing", Member.Type.INTEGER);
    var written = optional("written", Member.Type.INTEGER);
    var slope = new Rational(-3, 2);
    var group =
        new SettingsDeclaration(
            GROUP,
            List.of(mode, grade, missing, written, level),
            new MemberPresentation.Kind(
                List.of(
                    presented(mode, MemberPresentation.builder().defaultValue("fast")),
                    presented(grade, MemberPresentation.builder().defaultValue(slope)),
                    presented(written, MemberPresentation.builder().defaultValue(5)),
                    presented(level, MemberPresentation.builder().defaultValue(3))),
                List.of()));
    var settings =
        new SiteSettings(
            List.of(new SiteSettings.Component(COMPONENT, true, Optional.of(group))),
            Map.of(GROUP.text(), Map.of(written.name().text(), new JsonInteger(7))));

    assertEquals(7, settings.setting(GROUP, written.name()).integerOrDefault());
    var gradeView = settings.setting(GROUP, grade.name());
    assertFalse(gradeView.has());
    assertThrows(IllegalStateException.class, gradeView::number);
    assertThrows(IllegalArgumentException.class, gradeView::integerOrDefault);
    assertEquals("[]", encodedDefaults(settings));

    assertEquals(1, settings.setting(GROUP, mode.name()).choiceOrDefault());
    assertEquals(3, settings.setting(GROUP, level.name()).integerOrDefault());
    assertEquals(slope, gradeView.numberOrDefault());
    assertEquals(3, settings.own(COMPONENT, level.name()).integerOrDefault());
    assertThrows(
        IllegalArgumentException.class, settings.setting(GROUP, missing.name())::integerOrDefault);
    assertEquals(
        """
        [["fixture.routes","grade","-3/2"],["fixture.routes","level",3],["fixture.routes","missing",null],["fixture.routes","mode","fast"]]\
        """,
        encodedDefaults(settings));
  }

  @Test
  void fallbackLookupsIdentifyTheComponentThatSuppliedTheDefault() {
    var level = optional("level", Member.Type.INTEGER);
    var used = new SiteSettings.Component(COMPONENT, true, Optional.of(levelGroup(level, 3)));
    var unused =
        new SiteSettings.Component("fixture.other", false, Optional.of(levelGroup(level, 5)));
    var settings = new SiteSettings(List.of(used, unused), Map.of());

    assertEquals(3, settings.setting(GROUP, level.name()).integerOrDefault());
    assertEquals(5, settings.own(unused.id(), level.name()).integerOrDefault());
    assertEquals(
        """
        [["fixture.other","level",5],["fixture.routes","level",3]]\
        """,
        encodedDefaults(settings));
  }

  private static SettingsDeclaration levelGroup(Member level, long value) {
    return new SettingsDeclaration(
        GROUP,
        List.of(level),
        new MemberPresentation.Kind(
            List.of(presented(level, MemberPresentation.builder().defaultValue(value))),
            List.of()));
  }

  private static MemberPresentation.Declaration presented(
      Member member, MemberPresentation.Builder facts) {
    return new MemberPresentation.Declaration(member, facts.build(), List.of());
  }

  private static Member optional(String name, Member.Type type) {
    return Member.optional(new Name(name), type);
  }

  private static String encodedDefaults(SiteSettings settings) {
    return new String(CanonicalJson.write(settings.observedDefaults()), StandardCharsets.UTF_8);
  }
}

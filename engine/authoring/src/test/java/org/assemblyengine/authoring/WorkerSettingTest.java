package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.junit.jupiter.api.Test;

/// Pins a setting's reads where the settings case of the fixtures, whose settings are all integers,
/// does not reach: the type checked before the absence, the two messages of an absent required
/// setting, and the records of a setting.
class WorkerSettingTest {
  private static final Name GROUP = new Name("transport");

  private static Setting setting(Member member, Map<String, JsonValue> block) {
    return new WorkerSetting(new SettingsDeclaration(GROUP, List.of(member)), member, block);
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
}

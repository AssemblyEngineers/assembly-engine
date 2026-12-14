package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.junit.jupiter.api.Test;

/// What the registry makes of a group of settings: it keeps the first group of a component that
/// breaks no rule, refuses a second call whatever the first came to, gives the finding of the first
/// rule a group breaks, in the order of the contract, and names the group and not a kind.
class RecorderSettingsTest {
  private static final Name TRANSPORT = new Name("transport");
  private static final Member RADIUS = Member.optional(new Name("min_radius"), Member.Type.INTEGER);

  private static SettingsDeclaration group(String name, Member... members) {
    return new SettingsDeclaration(new Name(name), List.of(members));
  }

  private static Recorder.Refusal refusal(Code code, Cause cause, String group) {
    return new Recorder.Refusal(code, cause, group);
  }

  @Test
  void aGroupThatBreaksNoRuleIsKeptAsDeclared() {
    var recorder = new Recorder("transport");
    var declared = new SettingsDeclaration(TRANSPORT, List.of(RADIUS));

    recorder.settings(declared);

    assertEquals(Optional.of(declared), recorder.group());
    assertEquals(Set.of(), recorder.refused());
  }

  @Test
  void aComponentThatDeclaresNoGroupHasNone() {
    var recorder = new Recorder("transport");
    recorder.elementKind(new ElementKind(new Name("route")));

    assertEquals(Optional.empty(), recorder.group());
  }

  @Test
  void aSecondCallIsADuplicateGroupAndTheFirstGroupStaysWhenItBrokeNoRule() {
    var recorder = new Recorder("transport");
    recorder.settings(group("transport", RADIUS));

    recorder.settings(group("roads", RADIUS));

    assertEquals(
        Set.of(refusal(Code.SETTINGS_REGISTRATION, Cause.DUPLICATE_GROUP, "roads")),
        recorder.refused());
    assertEquals(TRANSPORT, recorder.group().orElseThrow().group());
  }

  @Test
  void aSecondCallIsADuplicateGroupAlsoWhenTheFirstGroupWasRefused() {
    var recorder = new Recorder("transport");
    recorder.settings(group("first", RADIUS, RADIUS));

    // The second group breaks no rule of its own and is refused all the same, and it is not kept.
    recorder.settings(group("second", RADIUS));

    assertEquals(
        Set.of(
            refusal(Code.SETTINGS_REGISTRATION, Cause.DUPLICATE_MEMBER, "first"),
            refusal(Code.SETTINGS_REGISTRATION, Cause.DUPLICATE_GROUP, "second")),
        recorder.refused());
    assertEquals(Optional.empty(), recorder.group());
  }

  @Test
  void aSecondCallThatBreaksAnotherRuleIsStillOnlyADuplicateGroup() {
    var recorder = new Recorder("transport");
    recorder.settings(group("first", RADIUS));

    recorder.settings(group("second", Member.optional(new Name("table"), Member.Type.DATA_FILE)));

    assertEquals(
        Set.of(refusal(Code.SETTINGS_REGISTRATION, Cause.DUPLICATE_GROUP, "second")),
        recorder.refused());
  }

  @Test
  void aGroupGetsTheFindingOfTheFirstRuleItBreaksInTheOrderOfTheContract() {
    var data = Member.optional(new Name("table"), Member.Type.DATA_FILE);
    var element = Member.optional(new Name("road"), Member.Type.ELEMENT);
    var empty = Member.choice(new Name("mode"));

    assertEquals(
        Set.of(refusal(Code.SETTINGS_REGISTRATION, Cause.DUPLICATE_MEMBER, "g")),
        refused(group("g", data, data, element, empty)));
    assertEquals(
        Set.of(refusal(Code.SETTINGS_REGISTRATION, Cause.DATA_FILE_SETTING, "g")),
        refused(group("g", element, data, empty)));
    assertEquals(
        Set.of(refusal(Code.SETTINGS_REGISTRATION, Cause.ELEMENT_SETTING, "g")),
        refused(group("g", empty, element)));
    assertEquals(
        Set.of(refusal(Code.MEMBER_SHAPE, Cause.EMPTY_CHOICE, "g")), refused(group("g", empty)));
  }

  @Test
  void twoSettingsThatBreakOneRuleGiveOneFindingAndAGroupThatBreaksNoneGivesNone() {
    var data = Member.optional(new Name("table"), Member.Type.DATA_FILE);
    var other = Member.optional(new Name("more"), Member.Type.DATA_FILE);

    assertEquals(
        Set.of(refusal(Code.SETTINGS_REGISTRATION, Cause.DATA_FILE_SETTING, "g")),
        refused(group("g", data, other)));
    assertEquals(Set.of(), refused(group("g", RADIUS)));
  }

  @Test
  void aGroupAndAKindOfOneNameAreRefusedApartAndAKindNamedSettingsIsAKernelName() {
    var recorder = new Recorder("transport");

    recorder.settings(group("settings", RADIUS, RADIUS));
    recorder.elementKind(new ElementKind(new Name("settings")));
    recorder.partKind(new PartKind(new Name("settings"), List.of(), _ -> java.util.Map.of()));

    assertEquals(
        Set.of(
            refusal(Code.SETTINGS_REGISTRATION, Cause.DUPLICATE_MEMBER, "settings"),
            refusal(Code.REGISTRATION, Cause.KERNEL_NAME, "settings")),
        recorder.refused());
    assertEquals(true, Recorder.KERNEL.contains("settings"));
  }

  @Test
  void aCallAfterRegisterHasReturnedThrowsBeforeItsArgumentIsRead() {
    var recorder = new Recorder("transport");
    recorder.close();

    assertThrows(IllegalStateException.class, () -> recorder.settings(null));
    assertThrows(IllegalStateException.class, () -> recorder.settings(group("transport", RADIUS)));
  }

  @Test
  void aNullGroupIsNoRegistration() {
    var recorder = new Recorder("transport");

    assertThrows(NullPointerException.class, () -> recorder.settings(null));
    assertEquals(Set.of(), recorder.refused());
  }

  @Test
  void aGroupsFieldsStayRequiredAndAreNeverANumberOrAnElementName() {
    var optional =
        Member.records(new Name("rows"), Member.optional(new Name("a"), Member.Type.INTEGER));
    var number = Member.records(new Name("rows"), Member.number(new Name("a")));
    var element =
        Member.records(new Name("rows"), Member.required(new Name("a"), Member.Type.ELEMENT));
    var fine =
        Member.records(new Name("rows"), Member.required(new Name("a"), Member.Type.INTEGER));

    assertEquals(
        Set.of(refusal(Code.MEMBER_SHAPE, Cause.OPTIONAL_FIELD, "g")),
        refused(group("g", optional)));
    assertEquals(
        Set.of(refusal(Code.MEMBER_SHAPE, Cause.FIELD_TYPE, "g")), refused(group("g", number)));
    assertEquals(
        Set.of(refusal(Code.MEMBER_SHAPE, Cause.FIELD_TYPE, "g")), refused(group("g", element)));
    assertEquals(Set.of(), refused(group("g", fine)));
  }

  private static Set<Recorder.Refusal> refused(SettingsDeclaration declaration) {
    var recorder = new Recorder("transport");
    recorder.settings(declaration);
    return recorder.refused();
  }
}

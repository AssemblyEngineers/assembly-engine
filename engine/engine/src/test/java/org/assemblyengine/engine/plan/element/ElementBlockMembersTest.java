package org.assemblyengine.engine.plan.element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/// Pins what an element gives for a member the kind declares as optional: `has` tells whether the
/// design gave it, `choice` gives the index of the word, and a read of the value of an absent
/// member is an error of the caller, never a fault of the engine.
class ElementBlockMembersTest {
  private static final Name CLASS = new Name("class");
  private static final Name SOLVED = new Name("solved");
  private static final Name MODE = new Name("mode");
  private static final Name SURFACE = new Name("surface_kind");
  private static final Name SPEED = new Name("speed");
  private static final Name AREA = new Name("area");
  private static final Name POINTS = new Name("points");
  private static final Name PARTNER = new Name("partner");
  private static final Name ABSENT_CHOICE = new Name("grade");
  private static final List<Member> MEMBERS =
      List.of(
          new Member(CLASS, Member.Type.RESOURCE_ID),
          Member.optional(SOLVED, Member.Type.DATA_FILE),
          // Both are declared out of code point order, so an index counted over the sorted words
          // differs from one counted in the order of declaration.
          Member.choice(MODE, "viaduct", "tunnel", "surface"),
          Member.optional(Member.choice(SURFACE, "gravel", "asphalt")),
          Member.optional(SPEED, Member.Type.INTEGER),
          Member.optional(AREA, Member.Type.BOX),
          Member.optional(POINTS, Member.Type.POSITIONS),
          Member.optional(PARTNER, Member.Type.ELEMENT),
          Member.optional(Member.choice(ABSENT_CHOICE, "flat", "steep")));

  private static ElementBlock element(Map<String, Site.MemberValue> given) {
    var extension =
        new Site.Extension(
            "alpha", new Place.Position("alpha.ae", 1, 7), "fixture", "route", given, Map.of());
    return TestBlocks.ofRule(extension, MEMBERS, Map.of());
  }

  /// A design that gives the required members and two optional ones.
  private static ElementBlock given() {
    return element(
        Map.of(
            "class", new Site.MemberValue.ResourceIdValue("transport:freeway_13"),
            "mode", new Site.MemberValue.ChoiceValue("viaduct"),
            "surface_kind", new Site.MemberValue.ChoiceValue("gravel"),
            "speed", new Site.MemberValue.IntegerValue(80)));
  }

  /// A design that gives the required members alone.
  private static ElementBlock bare() {
    return element(
        Map.of(
            "class", new Site.MemberValue.ResourceIdValue("transport:freeway_13"),
            "mode", new Site.MemberValue.ChoiceValue("surface")));
  }

  @Test
  void hasIsTrueExactlyForAnOptionalMemberTheDesignGave() {
    assertEquals(true, given().has(SPEED));
    assertEquals(true, given().has(SURFACE));
    assertEquals(false, given().has(SOLVED));
    assertEquals(false, bare().has(SPEED));
    assertEquals(false, bare().has(SURFACE));
  }

  @Test
  void hasRefusesARequiredMemberAnUndeclaredOneAndANullName() {
    assertThrows(IllegalArgumentException.class, () -> given().has(CLASS));
    assertThrows(IllegalArgumentException.class, () -> given().has(MODE));
    assertThrows(IllegalArgumentException.class, () -> given().has(new Name("missing")));
    assertThrows(NullPointerException.class, () -> given().has(null));
  }

  @Test
  void hasNeverThrowsForAnAbsentOptionalMemberOfAnyType() {
    for (Name optional : List.of(SOLVED, SPEED, AREA, POINTS, PARTNER, SURFACE)) {
      assertEquals(false, bare().has(optional), optional.text());
    }
  }

  @Test
  void choiceGivesTheIndexOfTheWordInTheOrderTheKindDeclaresThem() {
    var tunnel =
        element(
            Map.of(
                "class", new Site.MemberValue.ResourceIdValue("transport:freeway_13"),
                "mode", new Site.MemberValue.ChoiceValue("tunnel")));

    assertEquals(0, given().choice(MODE));
    assertEquals(1, tunnel.choice(MODE));
    assertEquals(2, bare().choice(MODE));
    assertEquals(0, given().choice(SURFACE));
  }

  @Test
  void choiceRefusesAMemberOfAnotherTypeAnUndeclaredOneAndANullName() {
    assertThrows(IllegalArgumentException.class, () -> given().choice(CLASS));
    assertThrows(IllegalArgumentException.class, () -> given().choice(SPEED));
    assertThrows(IllegalArgumentException.class, () -> given().choice(new Name("missing")));
    assertThrows(NullPointerException.class, () -> given().choice(null));
  }

  /// The read throws a state error that is the caller's and no fault of the engine, which is a
  /// state error too.
  private static void assertAbsent(Executable read) {
    var thrown = assertThrows(IllegalStateException.class, read);

    assertFalse(thrown instanceof EngineFault, thrown.getMessage());
  }

  @Test
  void anAbsentOptionalChoiceIsAStateErrorAndNotAnIndex() {
    assertAbsent(() -> bare().choice(SURFACE));
    assertAbsent(() -> given().choice(ABSENT_CHOICE));
  }

  @Test
  void aTypedReadOfAnAbsentOptionalMemberIsAStateError() {
    ElementBlock bare = bare();

    assertAbsent(() -> bare.dataFile(SOLVED));
    assertAbsent(() -> bare.integer(SPEED));
    assertAbsent(() -> bare.box(AREA));
    assertAbsent(() -> bare.positions(POINTS));
    assertAbsent(() -> bare.element(PARTNER));
    assertAbsent(() -> bare.choice(SURFACE));
  }

  @Test
  void aReadOfAMemberOfTheWrongTypeIsAnArgumentErrorWhetherOrNotTheDesignGaveIt() {
    assertThrows(IllegalArgumentException.class, () -> bare().integer(SOLVED));
    assertThrows(IllegalArgumentException.class, () -> bare().box(SPEED));
    assertThrows(IllegalArgumentException.class, () -> given().integer(SURFACE));
    assertThrows(NullPointerException.class, () -> given().integer(null));
  }

  @Test
  void aRequiredMemberTheBinderLeftUnboundStaysAFaultOfTheEngine() {
    ElementBlock unbound = element(Map.of());

    assertThrows(EngineFault.class, () -> unbound.resourceId(CLASS));
    assertThrows(EngineFault.class, () -> unbound.choice(MODE));
  }

  @Test
  void theValuesTheDesignGaveAreRead() {
    assertEquals("transport:freeway_13", given().resourceId(CLASS));
    assertEquals(80, given().integer(SPEED));
  }
}

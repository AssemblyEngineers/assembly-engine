package org.assemblyengine.engine.plan.element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/// Pins what an element gives for a member the kind declares as a list of records: the number of
/// records, a view of the one at an index with the values the design gave each field, and the
/// exceptions of a member or a field that is not what the call needs.
class ElementBlockRecordsTest {
  private static final Name CLASS = new Name("class");
  private static final Name STRETCHES = new Name("stretches");
  private static final Name LOTS = new Name("lots");
  private static final Name MODE = new Name("mode");
  private static final Name FROM = new Name("from");
  private static final Name TO = new Name("to");
  private static final Name GRADE = new Name("grade");
  private static final Name SUPPORT = new Name("support");
  private static final Name AREA = new Name("area");
  private static final Name OWNER = new Name("owner");
  private static final List<Member> MEMBERS =
      List.of(
          new Member(CLASS, Member.Type.RESOURCE_ID),
          // The words are declared out of code point order, so an index counted over the sorted
          // words differs from one counted in the order of declaration.
          Member.optional(
              Member.records(
                  STRETCHES,
                  Member.required(FROM, Member.Type.INTEGER),
                  Member.required(TO, Member.Type.INTEGER),
                  Member.choice(MODE, "viaduct", "tunnel", "surface"),
                  Member.optional(Member.number(GRADE)),
                  Member.optional(Member.required(SUPPORT, Member.Type.ELEMENT)))),
          Member.optional(
              Member.records(
                  LOTS,
                  Member.required(AREA, Member.Type.BOX),
                  Member.required(OWNER, Member.Type.RESOURCE_ID))));
  private static final Box BOX = new Box(new Position(1, 0, 0), new Position(5, 3, 2));

  private static Map<String, Site.MemberValue> stretch(long from, long to, String mode) {
    return Map.of(
        "from", new Site.MemberValue.IntegerValue(from),
        "to", new Site.MemberValue.IntegerValue(to),
        "mode", new Site.MemberValue.ChoiceValue(mode));
  }

  private static ElementBlock element(Map<String, Site.MemberValue> given) {
    var extension =
        new Site.Extension(
            "alpha", new Place.Position("alpha.ae", 1, 7), "fixture", "route", given, Map.of());
    return TestBlocks.ofRule(extension, MEMBERS, Map.of());
  }

  /// A design that gives two stretches and one lot.
  private static ElementBlock given() {
    var detailedStretch = new LinkedHashMap<>(stretch(600, 840, "tunnel"));
    detailedStretch.put("grade", new Site.MemberValue.NumberValue(new Rational(1, 3)));
    detailedStretch.put("support", new Site.MemberValue.ElementValue("unbuilt_support"));

    return element(
        Map.of(
            "class", new Site.MemberValue.ResourceIdValue("transport:freeway_13"),
            "stretches",
                new Site.MemberValue.RecordsValue(
                    List.of(detailedStretch, stretch(900, 960, "surface"))),
            "lots",
                new Site.MemberValue.RecordsValue(
                    List.of(
                        Map.of(
                            "area", new Site.MemberValue.BoxValue(BOX),
                            "owner", new Site.MemberValue.ResourceIdValue("town:hall"))))));
  }

  /// A design that gives an empty list and leaves the other out.
  private static ElementBlock empty() {
    return element(
        Map.of(
            "class", new Site.MemberValue.ResourceIdValue("transport:freeway_13"),
            "stretches", new Site.MemberValue.RecordsValue(List.of())));
  }

  /// A design that gives neither list.
  private static ElementBlock bare() {
    return element(Map.of("class", new Site.MemberValue.ResourceIdValue("transport:freeway_13")));
  }

  /// The read throws a state error that is the caller's and no fault of the engine, which is a
  /// state error too.
  private static void assertAbsent(Executable read) {
    var thrown = assertThrows(IllegalStateException.class, read);

    assertFalse(thrown instanceof EngineFault, thrown.getMessage());
  }

  @Test
  void countIsTheNumberOfRecordsTheDesignWrote() {
    assertEquals(2, given().count(STRETCHES));
    assertEquals(1, given().count(LOTS));
    assertEquals(0, empty().count(STRETCHES));
  }

  @Test
  void recordGivesTheRecordAtTheIndexInTheOrderTheDesignWroteThem() {
    RecordValue first = given().record(STRETCHES, 0);
    RecordValue second = given().record(STRETCHES, 1);

    assertEquals(600, first.integer(FROM));
    assertEquals(840, first.integer(TO));
    assertEquals(900, second.integer(FROM));
    assertEquals(960, second.integer(TO));
  }

  @Test
  void aFieldOfTypeChoiceGivesTheIndexOfTheWordInTheOrderTheKindDeclaresThem() {
    assertEquals(1, given().record(STRETCHES, 0).choice(MODE));
    assertEquals(2, given().record(STRETCHES, 1).choice(MODE));
  }

  @Test
  void aBoxAndAResourceIdFieldGiveTheValuesTheDesignWrote() {
    RecordValue lot = given().record(LOTS, 0);

    assertEquals(BOX, lot.box(AREA));
    assertEquals("town:hall", lot.resourceId(OWNER));
  }

  @Test
  void presentOptionalFieldsGiveAnExactNumberAndAnElementNameWithoutARead() {
    ElementBlock block = given();
    RecordValue stretch = block.record(STRETCHES, 0);

    assertTrue(stretch.has(GRADE));
    assertTrue(stretch.has(SUPPORT));
    assertEquals(new Rational(1, 3), stretch.number(GRADE));
    assertEquals(new Name("unbuilt_support"), stretch.element(SUPPORT));
    assertFalse(block.reads().log().refused());
  }

  @Test
  void omittedOptionalFieldsHaveNoValueAndRefuseNoDependency() {
    ElementBlock block = given();
    RecordValue stretch = block.record(STRETCHES, 1);

    assertFalse(stretch.has(GRADE));
    assertFalse(stretch.has(SUPPORT));
    assertAbsent(() -> stretch.number(GRADE));
    assertAbsent(() -> stretch.element(SUPPORT));
    assertFalse(block.reads().log().refused());
  }

  @Test
  void presenceRequiresAnOptionalFieldAndTypedReadsCheckTheDeclarationBeforeAbsence() {
    RecordValue stretch = given().record(STRETCHES, 1);
    var unknown = new Name("unknown");

    assertThrows(IllegalArgumentException.class, () -> stretch.has(FROM));
    assertThrows(IllegalArgumentException.class, () -> stretch.has(unknown));
    assertThrows(NullPointerException.class, () -> stretch.has(null));

    assertThrows(IllegalArgumentException.class, () -> stretch.number(SUPPORT));
    assertThrows(IllegalArgumentException.class, () -> stretch.element(GRADE));
    assertThrows(IllegalArgumentException.class, () -> stretch.number(unknown));
    assertThrows(IllegalArgumentException.class, () -> stretch.element(unknown));
    assertThrows(NullPointerException.class, () -> stretch.number(null));
    assertThrows(NullPointerException.class, () -> stretch.element(null));
  }

  @Test
  void anAbsentListIsAStateErrorForCountAndForRecordAtAnyIndex() {
    assertAbsent(() -> bare().count(STRETCHES));
    assertAbsent(() -> bare().record(STRETCHES, 0));
    assertAbsent(() -> bare().record(STRETCHES, -1));
    assertAbsent(() -> bare().record(STRETCHES, 99));
  }

  @Test
  void anEmptyListIsNoAbsentOneAndHasNoRecordToGive() {
    assertEquals(true, empty().has(STRETCHES));
    assertEquals(false, bare().has(STRETCHES));
    assertThrows(IllegalArgumentException.class, () -> empty().record(STRETCHES, 0));
  }

  @Test
  void anIndexBelowZeroOrNotBelowTheCountIsAnArgumentError() {
    assertThrows(IllegalArgumentException.class, () -> given().record(STRETCHES, -1));
    assertThrows(IllegalArgumentException.class, () -> given().record(STRETCHES, 2));
    assertThrows(
        IllegalArgumentException.class, () -> given().record(STRETCHES, Integer.MAX_VALUE));
    assertThrows(
        IllegalArgumentException.class, () -> given().record(STRETCHES, Integer.MIN_VALUE));
    assertEquals(900, given().record(STRETCHES, 1).integer(FROM));
  }

  @Test
  void countAndRecordRefuseAMemberOfAnotherTypeAnUndeclaredOneAndANullName() {
    assertThrows(IllegalArgumentException.class, () -> given().count(CLASS));
    assertThrows(IllegalArgumentException.class, () -> given().count(new Name("missing")));
    assertThrows(NullPointerException.class, () -> given().count(null));
    assertThrows(IllegalArgumentException.class, () -> given().record(CLASS, 0));
    assertThrows(IllegalArgumentException.class, () -> given().record(new Name("missing"), 0));
    assertThrows(NullPointerException.class, () -> given().record(null, 0));
    assertThrows(NullPointerException.class, () -> given().record(null, -1));
  }

  @Test
  void aRecordsMemberIsNoOtherTypeOfRead() {
    assertThrows(IllegalArgumentException.class, () -> given().integer(STRETCHES));
    assertThrows(IllegalArgumentException.class, () -> given().choice(STRETCHES));
    assertThrows(IllegalArgumentException.class, () -> given().box(LOTS));
  }

  @Test
  void aFieldReadRefusesAFieldOfAnotherTypeAnUndeclaredOneAndANullName() {
    RecordValue stretch = given().record(STRETCHES, 0);
    RecordValue lot = given().record(LOTS, 0);

    assertThrows(IllegalArgumentException.class, () -> stretch.integer(MODE));
    assertThrows(IllegalArgumentException.class, () -> stretch.choice(FROM));
    assertThrows(IllegalArgumentException.class, () -> stretch.box(FROM));
    assertThrows(IllegalArgumentException.class, () -> stretch.resourceId(FROM));
    assertThrows(IllegalArgumentException.class, () -> stretch.integer(new Name("speed")));
    assertThrows(IllegalArgumentException.class, () -> stretch.integer(OWNER));
    assertThrows(IllegalArgumentException.class, () -> lot.box(OWNER));
    assertThrows(IllegalArgumentException.class, () -> lot.resourceId(AREA));
    assertThrows(NullPointerException.class, () -> stretch.integer(null));
    assertThrows(NullPointerException.class, () -> stretch.choice(null));
    assertThrows(NullPointerException.class, () -> lot.box(null));
    assertThrows(NullPointerException.class, () -> lot.resourceId(null));
  }

  @Test
  void aRequiredRecordsMemberTheBinderLeftUnboundStaysAFaultOfTheEngine() {
    var required =
        TestBlocks.ofRule(
            new Site.Extension(
                "alpha",
                new Place.Position("alpha.ae", 1, 7),
                "fixture",
                "route",
                Map.of(),
                Map.of()),
            List.of(Member.records(STRETCHES, Member.required(FROM, Member.Type.INTEGER))),
            Map.of());

    assertThrows(EngineFault.class, () -> required.count(STRETCHES));
    assertThrows(EngineFault.class, () -> required.record(STRETCHES, 0));
  }
}

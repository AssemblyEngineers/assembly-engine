package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// Which members can declare an element or a library's file as their default, and in which scope.
class PresentationDefaultsTest {
  private static final Name MEMBER = new Name("value");
  private static final String FILE = "fixture.kit:notes/plain.json";
  private static final String KIT = "fixture.kit:kits/plain.aekit";

  private static final Member ELEMENT = Member.optional(MEMBER, Member.Type.ELEMENT);
  private static final Member RAW = Member.optional(MEMBER, Member.Type.DATA_FILE);
  private static final Member KIT_FILE = Member.optional(Member.kitFile(MEMBER));

  @ParameterizedTest
  @MethodSource("accepted")
  void takesADefaultOfTheMembersType(Member member, MemberPresentation facts) {
    assertEquals(Optional.empty(), kind(member, facts));
  }

  static Stream<Arguments> accepted() {
    return Stream.of(
        Arguments.of(ELEMENT, element("plain")),
        Arguments.of(RAW, file(FILE)),
        Arguments.of(RAW, file(KIT)),
        Arguments.of(RAW, file("fixture:heights.json")),
        Arguments.of(KIT_FILE, file(KIT)));
  }

  @ParameterizedTest
  @MethodSource("refused")
  void refusesADefaultTheMemberCannotStandFor(Member member, MemberPresentation facts) {
    assertEquals(
        Optional.of(new PresentationChecks.Refusal(Cause.INVALID_MEMBER_DEFAULT, "value")),
        kind(member, facts));
  }

  static Stream<Arguments> refused() {
    return Stream.of(
        // A required member is written in every block.
        Arguments.of(new Member(MEMBER, Member.Type.ELEMENT), element("plain")),
        Arguments.of(new Member(MEMBER, Member.Type.DATA_FILE), file(FILE)),
        Arguments.of(Member.kitFile(MEMBER), file(KIT)),
        // Other types, a list of elements and a solved file among them.
        Arguments.of(Member.optional(MEMBER, Member.Type.ELEMENTS), element("plain")),
        Arguments.of(Member.optional(MEMBER, Member.Type.INTEGER), element("plain")),
        Arguments.of(Member.optional(MEMBER, Member.Type.RESOURCE_ID), file(FILE)),
        Arguments.of(Member.solvedDataFile(MEMBER), file(FILE)),
        // A name for a data file and the reverse.
        Arguments.of(RAW, element("plain")),
        Arguments.of(ELEMENT, file(FILE)),
        // Strings that do not name one file of one library.
        Arguments.of(RAW, file("notes/plain.json")),
        Arguments.of(RAW, file("fixture.kit:")),
        Arguments.of(RAW, file("Fixture:notes/plain.json")),
        Arguments.of(RAW, file("fixture:../plain.json")),
        Arguments.of(RAW, file("fixture:a:b.json")),
        Arguments.of(RAW, file("fixture:solved/answer.json")),
        Arguments.of(RAW, file("fixture:stores/answer.json")),
        Arguments.of(KIT_FILE, file(FILE)));
  }

  @ParameterizedTest
  @MethodSource("refused")
  void refusesEveryRefusedShapeOfASetting(Member member, MemberPresentation facts) {
    assertEquals(
        Optional.of(new PresentationChecks.Refusal(Cause.INVALID_MEMBER_DEFAULT, "value")),
        PresentationChecks.settings(List.of(member), declared(member, facts)));
  }

  /// A setting and a record field name nothing a site could follow, whatever their type.
  @ParameterizedTest
  @MethodSource("accepted")
  void refusesTheseDefaultsOutsideAKind(Member member, MemberPresentation facts) {
    var refusal = new PresentationChecks.Refusal(Cause.INVALID_MEMBER_DEFAULT, "value");
    assertEquals(
        Optional.of(refusal),
        PresentationChecks.settings(List.of(member), declared(member, facts)));
  }

  @ParameterizedTest
  @MethodSource("fields")
  void refusesTheseDefaultsOnARecordField(Member field, MemberPresentation facts) {
    var records =
        new Member(
            new Name("rows"),
            Member.Type.RECORDS,
            Member.Presence.REQUIRED,
            List.of(),
            List.of(field));
    var nested =
        new Declaration(
            records,
            MemberPresentation.builder().build(),
            List.of(new Declaration(field, facts, List.of())));
    assertEquals(
        Optional.of(new PresentationChecks.Refusal(Cause.INVALID_MEMBER_DEFAULT, "rows.value")),
        PresentationChecks.kind(
            List.of(records), new MemberPresentation.Kind(List.of(nested), List.of()), List.of()));
  }

  /// A record field takes an element's name but no data file.
  static Stream<Arguments> fields() {
    return Stream.of(Arguments.of(ELEMENT, element("plain")));
  }

  private static Optional<PresentationChecks.Refusal> kind(
      Member member, MemberPresentation facts) {
    return PresentationChecks.kind(List.of(member), declared(member, facts), List.of());
  }

  private static MemberPresentation.Kind declared(Member member, MemberPresentation facts) {
    return new MemberPresentation.Kind(
        List.of(new Declaration(member, facts, List.of())), List.of());
  }

  private static MemberPresentation element(String name) {
    return MemberPresentation.builder().defaultElement(new Name(name)).build();
  }

  private static MemberPresentation file(String file) {
    return MemberPresentation.builder().defaultDataFile(file).build();
  }
}

package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins the facts a kind author can state and the shape of a presentation declaration.
class MemberPresentationTest {
  private static final Member DEPTH = Member.optional(new Name("depth"), Member.Type.INTEGER);

  @Test
  void aBuilderStatesEachFactOnceAndAnAbsentFactStaysAbsent() {
    var facts =
        MemberPresentation.builder()
            .label("Depth")
            .description("How deep the cut goes.")
            .unit("blocks")
            .defaultValue(4L)
            .minimum(0L)
            .maximum(new Rational(19, 2))
            .build();

    assertEquals(Optional.of("Depth"), facts.label());
    assertEquals(Optional.empty(), facts.singular());
    assertEquals(Optional.of(new MemberPresentation.IntegerValue(4)), facts.defaultValue());
    assertEquals(
        Optional.of(new MemberPresentation.NumberValue(new Rational(19, 2))), facts.maximum());
    assertEquals(List.of(), facts.choices());
    assertEquals(Optional.empty(), facts.group());
  }

  @Test
  void aLaterStatementOfAFactReplacesTheEarlierOne() {
    var facts = MemberPresentation.builder().defaultValue(1L).defaultValue(2L).build();

    assertEquals(Optional.of(new MemberPresentation.IntegerValue(2)), facts.defaultValue());
  }

  @Test
  void eachConditionReplacesOnlyItsOwnFactAndKeepsTheAuthoredWordOrder() {
    var flag = new Name("flag");
    var profile = new Name("profile");
    String[] words = {"hill", "bowl"};
    var builder = MemberPresentation.builder().appliesWhen(flag, "no").closedWhen(profile, "ridge");

    var facts = builder.closedWhen(profile, words).appliesWhen(flag, "yes").build();
    words[0] = "ridge";

    assertEquals(
        new MemberPresentation.Condition(flag, List.of("yes")), facts.appliesWhen().orElseThrow());
    assertEquals(
        new MemberPresentation.Condition(profile, List.of("hill", "bowl")),
        facts.closedWhen().orElseThrow());
  }

  @Test
  void footprintIsOptIn() {
    var builder = MemberPresentation.builder();

    assertFalse(builder.build().footprint());
    assertTrue(builder.footprint().build().footprint());
  }

  @Test
  void anExplicitBlankSurvivesUntilItsDeclarationCanBeNamed() {
    var facts = MemberPresentation.builder().label("").build();

    assertEquals(Optional.of(""), facts.label());
    assertEquals(Optional.empty(), facts.description());
  }

  @Test
  void plainTextIsKeptAsWritten() {
    String eighty = "\uD83D\uDE00".repeat(80);

    var facts =
        MemberPresentation.builder().label(eighty).description("<b>plain</b> **text**").build();

    assertEquals(Optional.of(eighty), facts.label());
    assertEquals(Optional.of("<b>plain</b> **text**"), facts.description());
  }

  @Test
  void aChoiceWithoutTextSurvivesUntilItsDeclarationCanBeNamed() {
    var choice = new MemberPresentation.Choice("hold", Optional.empty(), Optional.empty());

    assertEquals(List.of(choice), MemberPresentation.builder().choice(choice).build().choices());
  }

  @Test
  void aMemberAndItsPresentationAreSeparateSoTheDeclarationKeepsItsShape() {
    var declaration = DEPTH.withPresentation(MemberPresentation.builder().label("Depth").build());

    assertEquals(DEPTH, declaration.member());
    assertEquals(Optional.of("Depth"), declaration.facts().label());
    assertEquals(Member.optional(new Name("depth"), Member.Type.INTEGER), DEPTH);
  }

  @Test
  void aKindWithNoPresentationHoldsNone() {
    var kind =
        new ElementKind(new Name("route"), List.of(DEPTH), List.of(), List.of(), _ -> List.of());

    assertEquals(List.of(), kind.presentation().members());
    assertEquals(List.of(), kind.presentation().groups());
  }

  @Test
  void aKindWithNoPresentationHoldsNoGroupEither() {
    var part = new PartKind(new Name("pier"), List.of(DEPTH), _ -> java.util.Map.of());

    assertEquals(List.of(), part.presentation().members());
    assertEquals(List.of(), part.presentation().groups());
  }
}

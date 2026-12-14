package org.assemblyengine.engine.registry.presentation;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.Group;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.space.Position;

/// Registers one deliberately invalid kind per rule so a locked load must report each refusal.
public final class Entry implements Component, PartLowerer {
  private static final String TEXT_24 = "xxxxxxxxxxxxxxxxxxxxxxxx";
  private static final String TEXT_80 = TEXT_24 + TEXT_24 + TEXT_24 + "xxxxxxxx";
  private static final String TEXT_241 = TEXT_80 + TEXT_80 + TEXT_80 + "x";

  private static final Name SHAPE = new Name("shape");
  private static final Name VALUE = new Name("value");
  private static final Member INTEGER = Member.optional(VALUE, Member.Type.INTEGER);
  private static final Member REQUIRED = Member.required(VALUE, Member.Type.INTEGER);
  private static final Member NUMBER = Member.optional(VALUE, Member.Type.NUMBER);
  private static final Member CHOICE = Member.optional(Member.choice(VALUE, "hold", "change"));
  private static final Member BOX = Member.optional(VALUE, Member.Type.BOX);
  private static final Member ROWS = Member.records(new Name("rows"), INTEGER);
  private static final Declaration LABELED =
      INTEGER.withPresentation(MemberPresentation.builder().label("Value").build());

  @Override
  public void register(Registry registry) {
    text(registry);
    attachment(registry);
    types(registry);
    choices(registry);
    defaults(registry);
  }

  /// Uses invalid prose at each place a registration can attach it.
  private void text(Registry registry) {
    fact(registry, "blank_label", INTEGER, MemberPresentation.builder().label(""));
    fact(registry, "multiline_label", INTEGER, MemberPresentation.builder().label("two\nlines"));
    fact(registry, "non_scalar", INTEGER, MemberPresentation.builder().label("\uD800"));
    fact(registry, "long_label", INTEGER, MemberPresentation.builder().label(TEXT_80 + "x"));
    fact(registry, "long_singular", ROWS, MemberPresentation.builder().singular(TEXT_80 + "x"));
    fact(registry, "long_description", INTEGER, MemberPresentation.builder().description(TEXT_241));
    fact(registry, "long_unit", INTEGER, MemberPresentation.builder().unit(TEXT_24 + "x"));
    fact(registry, "line_separator", INTEGER, MemberPresentation.builder().label("line\u2028"));
    fact(
        registry, "paragraph_separator", INTEGER, MemberPresentation.builder().label("line\u2029"));

    kind(
        registry,
        "field_text",
        ROWS,
        rows(INTEGER.withPresentation(MemberPresentation.builder().label("bad\ttext").build())));
    part(registry, "group_text", new Group(SHAPE, "\nStyle"));
    fact(
        registry,
        "choice_label",
        CHOICE,
        MemberPresentation.builder().choice("hold", TEXT_80 + "x", "Keep"));
    fact(
        registry,
        "choice_description",
        CHOICE,
        MemberPresentation.builder().choice("hold", "Hold", TEXT_241));
  }

  /// Breaks exact membership, uniqueness and the permitted record depth independently.
  private void attachment(Registry registry) {
    kind(registry, "wrong_member", REQUIRED, LABELED);
    kind(registry, "repeated_member", INTEGER, LABELED, LABELED);
    kind(registry, "field_on_scalar", INTEGER, LABELED.withFields(LABELED));
    kind(registry, "wrong_field", ROWS, rows(REQUIRED.withPresentation(LABELED.facts())));
    kind(registry, "repeated_field", ROWS, rows(LABELED, LABELED));
    kind(registry, "nested_field", ROWS, rows(LABELED.withFields(LABELED)));
    part(registry, "repeated_group", new Group(SHAPE, "First"), new Group(SHAPE, "Second"));
    fact(registry, "unknown_group", INTEGER, MemberPresentation.builder().group(SHAPE));
  }

  /// Breaks permitted shapes and either side of the numeric limit comparison.
  private static void types(Registry registry) {
    fact(registry, "unit_on_choice", CHOICE, MemberPresentation.builder().unit("blocks"));
    fact(registry, "singular_on_scalar", INTEGER, MemberPresentation.builder().singular("Value"));
    fact(registry, "bound_on_choice", CHOICE, MemberPresentation.builder().minimum(0L));
    fact(
        registry,
        "wrong_minimum",
        INTEGER,
        MemberPresentation.builder().minimum(new Rational(1, 2)));
    fact(registry, "wrong_maximum", NUMBER, MemberPresentation.builder().maximum(2L));
    fact(
        registry,
        "inverted_integers",
        INTEGER,
        MemberPresentation.builder().minimum(2L).maximum(1L));
    fact(
        registry,
        "inverted_numbers",
        NUMBER,
        MemberPresentation.builder().minimum(new Rational(2, 3)).maximum(new Rational(1, 2)));
  }

  /// Breaks the choice type, membership, uniqueness and text presence independently.
  private static void choices(Registry registry) {
    fact(
        registry,
        "choices_on_integer",
        INTEGER,
        MemberPresentation.builder().choice("hold", "Hold", "Keep"));
    fact(
        registry,
        "unknown_word",
        CHOICE,
        MemberPresentation.builder().choice("other", "Other", "Other action"));
    fact(
        registry,
        "repeated_word",
        CHOICE,
        MemberPresentation.builder()
            .choice("hold", "Hold", "Keep")
            .choice("hold", "Hold again", "Keep"));
    fact(
        registry,
        "no_choice_text",
        CHOICE,
        MemberPresentation.builder()
            .choice(new MemberPresentation.Choice("hold", Optional.empty(), Optional.empty())));
  }

  /// Breaks default presence, supported types, type matching and choice membership.
  private static void defaults(Registry registry) {
    fact(registry, "required_default", REQUIRED, MemberPresentation.builder().defaultValue(1L));
    fact(registry, "box_default", BOX, MemberPresentation.builder().defaultValue(1L));
    fact(registry, "integer_default", NUMBER, MemberPresentation.builder().defaultValue(1L));
    fact(
        registry,
        "number_default",
        INTEGER,
        MemberPresentation.builder().defaultValue(new Rational(1, 2)));
    fact(registry, "choice_default", INTEGER, MemberPresentation.builder().defaultValue("hold"));
    fact(registry, "unknown_default", CHOICE, MemberPresentation.builder().defaultValue("other"));
  }

  private static Declaration rows(Declaration... fields) {
    return ROWS.withPresentation(MemberPresentation.builder().build()).withFields(fields);
  }

  private static void fact(
      Registry registry, String name, Member member, MemberPresentation.Builder facts) {
    kind(registry, name, member, member.withPresentation(facts.build()));
  }

  private static void kind(Registry registry, String name, Member member, Declaration... facts) {
    registry.elementKind(
        ElementKind.dataOnly(new Name(name), List.of(member))
            .withPresentation(new MemberPresentation.Kind(List.of(facts), List.of())));
  }

  private void part(Registry registry, String name, Group... groups) {
    registry.partKind(
        new PartKind(new Name(name), List.of(), this)
            .withPresentation(new MemberPresentation.Kind(List.of(), List.of(groups))));
  }

  @Override
  public Map<Position, Part> lower(Element element) {
    return Map.of();
  }
}

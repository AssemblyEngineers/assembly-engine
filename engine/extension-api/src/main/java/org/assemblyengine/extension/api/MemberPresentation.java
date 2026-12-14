package org.assemblyengine.extension.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/// Optional human-facing facts for a writable member or record field.
public record MemberPresentation(
    Optional<String> label,
    Optional<String> singular,
    Optional<String> description,
    Optional<String> unit,
    Optional<Scalar> defaultValue,
    Optional<Name> group,
    Optional<Scalar> minimum,
    Optional<Scalar> maximum,
    List<Choice> choices,
    Optional<Condition> appliesWhen,
    Optional<Condition> closedWhen,
    boolean footprint,
    Optional<Coordinate> coordinate,
    Optional<Name> inherits) {
  /// The world axis a numeric declaration measures in the site's dimension.
  public enum Coordinate {
    Y
  }

  /// An exact scalar default or numeric limit.
  public sealed interface Scalar permits IntegerValue, NumberValue, ChoiceValue {}

  /// A signed integer.
  public record IntegerValue(long value) implements Scalar {}

  /// An exact rational number.
  public record NumberValue(Rational value) implements Scalar {
    /// Requires an exact value.
    public NumberValue {
      Objects.requireNonNull(value, "number");
    }
  }

  /// A choice's design word, not its display label.
  public record ChoiceValue(String word) implements Scalar {
    /// Requires a word.
    public ChoiceValue {
      Objects.requireNonNull(word, "choice word");
    }
  }

  /// The presentation of one of a choice's design words.
  public record Choice(String word, Optional<String> label, Optional<String> description) {
    /// Retains the supplied facts so registration can validate them against the member.
    public Choice {
      Objects.requireNonNull(word, "choice word");
      Objects.requireNonNull(label, "choice label");
      Objects.requireNonNull(description, "choice description");
    }
  }

  /// An editor condition on a choice in the same element or record row.
  public record Condition(Name member, List<String> words) {
    /// Copies the design words in author order for registration to validate.
    public Condition {
      Objects.requireNonNull(member, "condition member");
      words = List.copyOf(words);
    }
  }

  /// A named group of writable declarations, in the kind's display order.
  public record Group(Name id, String label) {
    /// Requires an id and display text.
    public Group {
      Objects.requireNonNull(id, "group id");
      Objects.requireNonNull(label, "group label");
    }
  }

  /// Presentation attached to a member and, for records, any of its declared fields.
  public record Declaration(Member member, MemberPresentation facts, List<Declaration> fields) {
    /// Copies the record field declarations.
    public Declaration {
      Objects.requireNonNull(member, "member declaration");
      Objects.requireNonNull(facts, "member presentation");
      fields = List.copyOf(fields);
    }

    /// Attaches presentation to the given record fields.
    public Declaration withFields(Declaration... fields) {
      return new Declaration(member, facts, List.of(fields));
    }
  }

  /// A kind's member presentation and ordered display groups.
  public record Kind(List<Declaration> members, List<Group> groups) {
    /// Copies both declaration lists.
    public Kind {
      members = List.copyOf(members);
      groups = List.copyOf(groups);
    }
  }

  /// Copies the choice facts and retains presentation text for registration.
  public MemberPresentation {
    Objects.requireNonNull(label, "label");
    Objects.requireNonNull(singular, "singular");
    Objects.requireNonNull(description, "description");
    Objects.requireNonNull(unit, "unit");
    Objects.requireNonNull(defaultValue, "default value");
    Objects.requireNonNull(group, "group");
    Objects.requireNonNull(minimum, "minimum");
    Objects.requireNonNull(maximum, "maximum");
    Objects.requireNonNull(appliesWhen, "applicability condition");
    Objects.requireNonNull(closedWhen, "closed outline condition");
    Objects.requireNonNull(coordinate, "coordinate");
    Objects.requireNonNull(inherits, "inherited setting");
    choices = List.copyOf(choices);
  }

  /// Creates presentation without world coordinates, setting inheritance or editor conditions.
  public MemberPresentation(
      Optional<String> label,
      Optional<String> singular,
      Optional<String> description,
      Optional<String> unit,
      Optional<Scalar> defaultValue,
      Optional<Name> group,
      Optional<Scalar> minimum,
      Optional<Scalar> maximum,
      List<Choice> choices) {
    this(
        label,
        singular,
        description,
        unit,
        defaultValue,
        group,
        minimum,
        maximum,
        choices,
        Optional.empty(),
        Optional.empty(),
        false,
        Optional.empty(),
        Optional.empty());
  }

  /// Creates presentation without a world coordinate or setting inheritance.
  public MemberPresentation(
      Optional<String> label,
      Optional<String> singular,
      Optional<String> description,
      Optional<String> unit,
      Optional<Scalar> defaultValue,
      Optional<Name> group,
      Optional<Scalar> minimum,
      Optional<Scalar> maximum,
      List<Choice> choices,
      Optional<Condition> appliesWhen,
      Optional<Condition> closedWhen,
      boolean footprint) {
    this(
        label,
        singular,
        description,
        unit,
        defaultValue,
        group,
        minimum,
        maximum,
        choices,
        appliesWhen,
        closedWhen,
        footprint,
        Optional.empty(),
        Optional.empty());
  }

  /// Starts a presentation with no facts declared.
  public static Builder builder() {
    return new Builder();
  }

  /// Accumulates one member's optional display facts before the member is registered.
  public static final class Builder {
    private final List<Choice> choices = new ArrayList<>();
    private final List<String> label = new ArrayList<>();
    private final List<String> singular = new ArrayList<>();
    private final List<String> description = new ArrayList<>();
    private final List<String> unit = new ArrayList<>();
    private final List<Name> group = new ArrayList<>();
    private final List<Scalar> defaultValue = new ArrayList<>();
    private final List<Scalar> minimum = new ArrayList<>();
    private final List<Scalar> maximum = new ArrayList<>();
    private List<Coordinate> coordinate = List.of();
    private List<Name> inherits = List.of();
    private List<Condition> appliesWhen = List.of();
    private List<Condition> closedWhen = List.of();
    private boolean footprint;

    private Builder() {}

    /// Names the member in a form.
    public Builder label(String text) {
      replace(label, text);
      return this;
    }

    /// Names one item of a list member.
    public Builder singular(String text) {
      replace(singular, text);
      return this;
    }

    /// Describes the member on one line.
    public Builder description(String text) {
      replace(description, text);
      return this;
    }

    /// Names the unit of a numeric member.
    public Builder unit(String text) {
      replace(unit, text);
      return this;
    }

    /// Identifies a numeric member or field as a world coordinate in the site's dimension.
    public Builder coordinate(Coordinate axis) {
      coordinate = List.of(axis);
      return this;
    }

    /// Identifies the component's setting used when this member or field is unset.
    public Builder inherits(Name setting) {
      inherits = List.of(setting);
      return this;
    }

    /// Makes the member or field applicable for the given words of a sibling choice.
    public Builder appliesWhen(Name member, String... words) {
      appliesWhen = List.of(new Condition(member, List.of(words)));
      return this;
    }

    /// Presents a point list as closed for the given words of a sibling choice.
    public Builder closedWhen(Name member, String... words) {
      closedWhen = List.of(new Condition(member, List.of(words)));
      return this;
    }

    /// Presents a box as an x-z footprint without changing its written y extent.
    public Builder footprint() {
      footprint = true;
      return this;
    }

    /// References the id of a group declared by the kind.
    public Builder group(Name id) {
      replace(group, id);
      return this;
    }

    /// States the integer fallback when the member is absent.
    public Builder defaultValue(long value) {
      replace(defaultValue, new IntegerValue(value));
      return this;
    }

    /// States the exact number fallback when the member is absent.
    public Builder defaultValue(Rational value) {
      replace(defaultValue, new NumberValue(value));
      return this;
    }

    /// States the choice word fallback when the member is absent.
    public Builder defaultValue(String word) {
      replace(defaultValue, new ChoiceValue(word));
      return this;
    }

    /// Suggests the lowest integer to enter.
    public Builder minimum(long value) {
      replace(minimum, new IntegerValue(value));
      return this;
    }

    /// Suggests the lowest exact number to enter.
    public Builder minimum(Rational value) {
      replace(minimum, new NumberValue(value));
      return this;
    }

    /// Suggests the highest integer to enter.
    public Builder maximum(long value) {
      replace(maximum, new IntegerValue(value));
      return this;
    }

    /// Suggests the highest exact number to enter.
    public Builder maximum(Rational value) {
      replace(maximum, new NumberValue(value));
      return this;
    }

    /// Supplies both a label and a description for a choice word.
    public Builder choice(String word, String label, String description) {
      return choice(new Choice(word, Optional.of(label), Optional.of(description)));
    }

    /// Supplies the display facts for a choice word.
    public Builder choice(Choice choice) {
      choices.add(Objects.requireNonNull(choice, "choice"));
      return this;
    }

    /// Captures the supplied facts as an immutable declaration.
    public MemberPresentation build() {
      return new MemberPresentation(
          first(label),
          first(singular),
          first(description),
          first(unit),
          first(defaultValue),
          first(group),
          first(minimum),
          first(maximum),
          choices,
          first(appliesWhen),
          first(closedWhen),
          footprint,
          first(coordinate),
          first(inherits));
    }

    private static <T> void replace(List<T> target, T value) {
      Objects.requireNonNull(value, "presentation fact");
      target.clear();
      target.add(value);
    }

    private static <T> Optional<T> first(List<T> values) {
      return values.isEmpty() ? Optional.empty() : Optional.of(values.getFirst());
    }
  }
}

package org.assemblyengine.extension.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/// Editor metadata and fallbacks for a writable member, record field or assembly setting.
///
/// Attach facts to the owning declaration through [Declaration] and [Kind]. Constructors and the
/// builder preserve supplied facts. The registry checks them against the member and its scope and
/// reports invalid facts as findings. Ordinary reads and presence checks use written values.
///
/// Display text is a nonblank line of Unicode scalar values, without control characters, line or
/// paragraph separators, or leading or trailing spaces. Label limits also apply to group and choice
/// labels, and the description limit also applies to choice descriptions.
///
/// Footprints are an opt-in editor orientation. For a [Member.Type#BOX] on an element or part,
/// including a box field in a record, the editor uses the X/Z bounds and preserves both written Y
/// bounds. Since extension API 0.5.23, a [Member.Type#POSITIONS] member of an element or part kind
/// can use its X/Z coordinates as the horizontal footprint. The editor preserves each position's
/// written Y. Orientation is independent of whether the positions form an open or closed outline,
/// including [#closedWhen()]. The flag leaves the written XYZ values and their ordinary reads
/// intact.
///
/// @param label display name, up to 80 code points
/// @param singular display name for one entry of an element or part list, up to 80 code points
/// @param description help text, up to 240 code points
/// @param unit unit of an integer, exact number or each entry of an integer list, up to 24 code
///   points
/// @param defaultValue fallback for an optional integer, exact number or choice of the same type,
///   or for an optional element or data file member of an element or part kind. A choice default
///   must be one of the member's words
/// @param group id of a display group declared by the owner
/// @param minimum suggested lower bound for a number or an integer, including each entry of an
///   integer list. It must match the numeric type
/// @param maximum suggested upper bound of the same numeric type, at least the minimum when both
///   are present
/// @param choices display facts for distinct words of a choice. Editors show them in the member's
///   choice order
/// @param appliesWhen editor condition for whether an element or part member or field applies
/// @param closedWhen editor condition for showing a positions member as a closed outline
/// @param footprint whether the editor uses the horizontal footprint of a supported declaration
/// @param coordinate world axis for an integer or exact number on an element or part
/// @param inherits setting of the same component to read when an optional integer, exact number or
///   choice is absent. The setting must match the member type and all its choice words must occur
///   in the member's choices. An inheriting declaration cannot also declare a default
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
  /// The world axis a numeric declaration measures in the assembly's dimension.
  public enum Coordinate {
    /// Height on the world's vertical axis.
    Y
  }

  /// A fallback or an advisory numeric bound, with its declared type.
  public sealed interface Scalar
      permits IntegerValue, NumberValue, ChoiceValue, ElementValue, DataFileValue {}

  /// A signed 64-bit integer for an integer default or bound.
  ///
  /// @param value the exact integer, also usable as a bound on each entry of an integer list
  public record IntegerValue(long value) implements Scalar {}

  /// A rational number for a default or bound on a member of type [Member.Type#NUMBER].
  ///
  /// @param value the exact value in reduced form
  public record NumberValue(Rational value) implements Scalar {
    /// Wraps an exact value without rounding it.
    ///
    /// @throws NullPointerException if the value is null
    public NumberValue {
      Objects.requireNonNull(value, "number");
    }
  }

  /// A default for a choice member.
  ///
  /// @param word the spelling from the member's declared choices, as used in a design file
  public record ChoiceValue(String word) implements Scalar {
    /// Stores the word for validation against the member at registration.
    ///
    /// @throws NullPointerException if the word is null
    public ChoiceValue {
      Objects.requireNonNull(word, "choice word");
    }
  }

  /// The default of an optional member of type [Member.Type#ELEMENT] on an element or part kind:
  /// the element an element that leaves the member out names. The assembly must contain it, which
  /// is a question for each assembly, so registration judges only the member it is attached to.
  ///
  /// A component that uses this declares extension API 0.5.24 or later.
  ///
  /// @param name the element's name
  public record ElementValue(Name name) implements Scalar {
    /// Stores the name for validation against the member at registration.
    ///
    /// @throws NullPointerException if the name is null
    public ElementValue {
      Objects.requireNonNull(name, "element name");
    }
  }

  /// The default of an optional member of type [Member.Type#DATA_FILE] on an element or part kind,
  /// whose file is raw or a kit: a file of a locked library, written as a design writes it, with
  /// the library's id, a colon and a path under the library's `data/`, such as
  /// `"example.tiles:kits/plain_glazed_tiles.aekit"`. Registration refuses a path with no library,
  /// one under `solved/` or `stores/` and, for a member that names a kit, one that does not end in
  /// `.aekit`.
  ///
  /// A component that uses this declares extension API 0.5.24 or later.
  ///
  /// @param file the library's id, a colon and the path
  public record DataFileValue(String file) implements Scalar {
    /// Stores the string for validation against the member at registration.
    ///
    /// @throws NullPointerException if the string is null
    public DataFileValue {
      Objects.requireNonNull(file, "data file");
    }
  }

  /// Display text for one declared choice word. Registration requires at least one text value.
  ///
  /// @param word the spelling from the member's declared choices
  /// @param label name shown for the word in a form, if supplied
  /// @param description help text for the word, if supplied
  public record Choice(String word, Optional<String> label, Optional<String> description) {
    /// Stores the supplied text as written for validation at registration.
    ///
    /// @throws NullPointerException if the word or either optional is null
    public Choice {
      Objects.requireNonNull(word, "choice word");
      Objects.requireNonNull(label, "choice label");
      Objects.requireNonNull(description, "choice description");
    }
  }

  /// An editor condition that matches any of the listed choice words.
  ///
  /// @param member the name of another choice in the same element or the same record row
  /// @param words nonempty list of distinct words declared by that choice, in author order
  public record Condition(Name member, List<String> words) {
    /// Takes an unmodifiable copy of the words. Registration checks the controller and its words.
    ///
    /// @throws NullPointerException if the name, the list or any word is null
    public Condition {
      Objects.requireNonNull(member, "condition member");
      words = List.copyOf(words);
    }
  }

  /// A display group within a kind or settings group.
  ///
  /// @param id the name writable declarations use to join this group, unique within its owner
  /// @param label the heading shown in the editor, up to 80 code points
  public record Group(Name id, String label) {
    /// Stores the heading as written for validation at registration.
    ///
    /// @throws NullPointerException if the id or heading is null
    public Group {
      Objects.requireNonNull(id, "group id");
      Objects.requireNonNull(label, "group label");
    }
  }

  /// Presentation for one writable declaration and, on an element or part, its record fields.
  ///
  /// The member must equal the owning declaration by [Member]'s record equality. Each member or
  /// field can carry one presentation entry in its scope.
  ///
  /// @param member the complete declaration to match in the owning member or field list
  /// @param facts the metadata attached to that declaration
  /// @param fields presentation for any of this records member's declared fields. Use an empty list
  ///   for other member types, settings and field declarations
  public record Declaration(Member member, MemberPresentation facts, List<Declaration> fields) {
    /// Takes an unmodifiable copy of the field presentations.
    ///
    /// @throws NullPointerException if any argument or field presentation is null
    public Declaration {
      Objects.requireNonNull(member, "member declaration");
      Objects.requireNonNull(facts, "member presentation");
      fields = List.copyOf(fields);
    }

    /// Replaces the field presentations on this records member.
    ///
    /// @param fields the field presentations to use in place of the current list
    /// @return a declaration for the same member with the same member-level facts
    /// @throws NullPointerException if the array or any field presentation is null
    public Declaration withFields(Declaration... fields) {
      return new Declaration(member, facts, List.of(fields));
    }
  }

  /// Presentation owned by one element kind, part kind or settings declaration.
  ///
  /// @param members presentation entries for the writable members that supply facts
  /// @param groups display groups in display order, with ids unique to this owner
  public record Kind(List<Declaration> members, List<Group> groups) {
    /// Takes unmodifiable copies of both lists in the supplied order.
    ///
    /// @throws NullPointerException if either list or any entry is null
    public Kind {
      members = List.copyOf(members);
      groups = List.copyOf(groups);
    }
  }

  /// Takes an unmodifiable copy of the choice facts in the supplied order.
  ///
  /// @throws NullPointerException if any optional, the choice list or any choice fact is null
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

  /// Creates presentation with no conditions, footprint, coordinate or inherited setting.
  ///
  /// @param label display name in a form
  /// @param singular display name for one list entry
  /// @param description single line of help text
  /// @param unit unit of a numeric value or integer list entry
  /// @param defaultValue the member's fallback
  /// @param group id of an owner's display group
  /// @param minimum suggested lower bound in the member's numeric type
  /// @param maximum suggested upper bound in the member's numeric type
  /// @param choices display facts keyed by declared choice words
  /// @throws NullPointerException if any optional, the choice list or any choice fact is null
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

  /// Creates presentation with editor controls and no coordinate or inherited setting.
  ///
  /// @param label display name in a form
  /// @param singular display name for one list entry
  /// @param description single line of help text
  /// @param unit unit of a numeric value or integer list entry
  /// @param defaultValue the member's fallback
  /// @param group id of an owner's display group
  /// @param minimum suggested lower bound in the member's numeric type
  /// @param maximum suggested upper bound in the member's numeric type
  /// @param choices display facts keyed by declared choice words
  /// @param appliesWhen condition for the member or field to apply in the editor
  /// @param closedWhen condition for showing a positions member as a closed outline
  /// @param footprint whether the editor uses the horizontal footprint of a supported declaration
  /// @throws NullPointerException if any optional, the choice list or any choice fact is null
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

  /// Starts a presentation declaration.
  ///
  /// @return a builder with no facts declared
  public static Builder builder() {
    return new Builder();
  }

  /// Collects facts for one member or field. Each setter replaces the previous value of its fact,
  /// and each `choice` call appends an entry. All inputs must be non-null. Each [#build()] captures
  /// an immutable snapshot. Registration checks the snapshot against its owning declaration.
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
    ///
    /// @param text display name, up to 80 code points
    /// @return this builder
    public Builder label(String text) {
      replace(label, text);
      return this;
    }

    /// Names a single entry in a list editor.
    ///
    /// @param text display name for one entry, up to 80 code points
    /// @return this builder
    public Builder singular(String text) {
      replace(singular, text);
      return this;
    }

    /// Adds help text where the member is shown.
    ///
    /// @param text a single line, up to 240 code points
    /// @return this builder
    public Builder description(String text) {
      replace(description, text);
      return this;
    }

    /// Labels a number or each entry of an integer list with its unit.
    ///
    /// @param text unit shown alongside the value, up to 24 code points
    /// @return this builder
    public Builder unit(String text) {
      replace(unit, text);
      return this;
    }

    /// Marks an integer or exact number as an absolute coordinate in the assembly's dimension.
    ///
    /// @param axis the world axis measured by the member or field
    /// @return this builder
    public Builder coordinate(Coordinate axis) {
      coordinate = List.of(axis);
      return this;
    }

    /// Supplies a fallback from the owning component's settings for an optional scalar.
    ///
    /// @param setting the name of a setting with a compatible type and choices, as described in
    ///   [MemberPresentation]
    /// @return this builder
    public Builder inherits(Name setting) {
      inherits = List.of(setting);
      return this;
    }

    /// Tells the editor when the member or field applies.
    ///
    /// @param member the name of another choice in the same element or record row
    /// @param words one or more distinct words of that choice that make this declaration apply
    /// @return this builder
    public Builder appliesWhen(Name member, String... words) {
      appliesWhen = List.of(new Condition(member, List.of(words)));
      return this;
    }

    /// Tells the editor when a positions member represents a closed outline.
    ///
    /// @param member the name of another choice in the same element
    /// @param words one or more distinct words of that choice that close the outline
    /// @return this builder
    public Builder closedWhen(Name member, String... words) {
      closedWhen = List.of(new Condition(member, List.of(words)));
      return this;
    }

    /// Presents a [Member.Type#BOX] or kind-level [Member.Type#POSITIONS] as a horizontal
    /// footprint. The editor preserves both written Y bounds of a box or the written Y of each
    /// position. The positions can be open or closed, independently of this flag.
    ///
    /// @return this builder
    public Builder footprint() {
      footprint = true;
      return this;
    }

    /// Places the declaration in a display group.
    ///
    /// @param id the id of a group declared alongside this presentation
    /// @return this builder
    public Builder group(Name id) {
      replace(group, id);
      return this;
    }

    /// Supplies the fallback for an optional integer.
    ///
    /// @param value the integer to read when the design leaves the member out
    /// @return this builder
    public Builder defaultValue(long value) {
      replace(defaultValue, new IntegerValue(value));
      return this;
    }

    /// Supplies the fallback for an optional exact number.
    ///
    /// @param value the rational number to read when the design leaves the member out
    /// @return this builder
    public Builder defaultValue(Rational value) {
      replace(defaultValue, new NumberValue(value));
      return this;
    }

    /// Supplies the fallback for an optional choice.
    ///
    /// @param word the declared design word to use when the design leaves the member out
    /// @return this builder
    public Builder defaultValue(String word) {
      replace(defaultValue, new ChoiceValue(word));
      return this;
    }

    /// Supplies the fallback for an optional member of type [Member.Type#ELEMENT], as
    /// [ElementValue] says.
    ///
    /// A component that calls this declares extension API 0.5.24 or later.
    ///
    /// @param element the name of the element the member stands for when the design leaves it out
    /// @return this builder
    public Builder defaultElement(Name element) {
      replace(defaultValue, new ElementValue(element));
      return this;
    }

    /// Supplies the fallback for an optional data file member whose file is raw or a kit, as
    /// [DataFileValue] says.
    ///
    /// A component that calls this declares extension API 0.5.24 or later.
    ///
    /// @param file the library's id, a colon and a path under the library's `data/`
    /// @return this builder
    public Builder defaultDataFile(String file) {
      replace(defaultValue, new DataFileValue(file));
      return this;
    }

    /// Suggests the lowest integer to enter for a scalar or each list entry.
    ///
    /// @param value the inclusive lower bound, at most the maximum if supplied
    /// @return this builder
    public Builder minimum(long value) {
      replace(minimum, new IntegerValue(value));
      return this;
    }

    /// Suggests the lowest exact number to enter for a member of type [Member.Type#NUMBER].
    ///
    /// @param value the inclusive lower bound, at most the maximum if supplied
    /// @return this builder
    public Builder minimum(Rational value) {
      replace(minimum, new NumberValue(value));
      return this;
    }

    /// Suggests the highest integer to enter for a scalar or each list entry.
    ///
    /// @param value the inclusive upper bound, at least the minimum if supplied
    /// @return this builder
    public Builder maximum(long value) {
      replace(maximum, new IntegerValue(value));
      return this;
    }

    /// Suggests the highest exact number to enter for a member of type [Member.Type#NUMBER].
    ///
    /// @param value the inclusive upper bound, at least the minimum if supplied
    /// @return this builder
    public Builder maximum(Rational value) {
      replace(maximum, new NumberValue(value));
      return this;
    }

    /// Adds a label and help text for one choice word.
    ///
    /// @param word a word declared by the member, with no other presentation entry for it
    /// @param label display name for the word, up to 80 code points
    /// @param description help text for the word, up to 240 code points
    /// @return this builder
    public Builder choice(String word, String label, String description) {
      return choice(new Choice(word, Optional.of(label), Optional.of(description)));
    }

    /// Adds display text for a single choice word.
    ///
    /// @param choice facts for a declared word, with a label, a description or both
    /// @return this builder
    public Builder choice(Choice choice) {
      choices.add(Objects.requireNonNull(choice, "choice"));
      return this;
    }

    /// Captures the facts supplied so far.
    ///
    /// @return an immutable snapshot independent of later builder calls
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

package org.assemblyengine.extension.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A conservative place computed from a finite tree of design inputs. A populated reference outside
/// the tree, a missing fact or a failed calculation leaves the entire place unknown.
///
/// @param implementation stable identity of this calculation, including its version
/// @param inputs distinct paths starting at the registered kind
/// @param calculation a pure function of the projected inputs
public record ReferencePlace(String implementation, List<Path> inputs, Calculation calculation) {
  /// Keeps the declared input order.
  public ReferencePlace {
    Objects.requireNonNull(implementation);
    inputs = List.copyOf(inputs);
    Objects.requireNonNull(calculation);
  }

  /// Calculate a bound covering every effect of the design, including rounding and the whole extent
  /// of any shared contact. Use checked arithmetic throughout. Return empty whenever coverage is
  /// uncertain, including when a solution could move the written geometry. Use only the supplied
  /// projection and immutable constants.
  ///
  /// In a packaged component, implement this interface with a concrete class. The component loader
  /// permits `StrictMath.addExact` and `List.get`, and rejects lambda expressions, method
  /// references, `Math`, streams and `List.getFirst`. Return `Optional.empty()` whenever the inputs
  /// do not establish a complete bound.
  @FunctionalInterface
  public interface Calculation {
    /// Return empty if any part of the design cannot be bounded.
    ///
    /// @param design the current declared inputs
    /// @return a complete bound or empty for unknown
    Optional<Bound> calculate(Projection design);
  }

  /// Inclusive boxes already covering all effects. The distances expand only raw questions asked by
  /// this element, horizontally on X and Z and separately above and below on Y.
  ///
  /// @param boxes the final inclusive boxes
  /// @param horizontal reach along X and Z
  /// @param up upward reach
  /// @param down downward reach
  public record Bound(List<Box> boxes, long horizontal, long up, long down) {
    /// Copies the boxes and checks that the result can cover a nonempty place.
    public Bound {
      boxes = List.copyOf(boxes);
      if (boxes.isEmpty() || horizontal < 0 || up < 0 || down < 0) {
        throw new IllegalArgumentException("a bound needs boxes and nonnegative reach");
      }
    }
  }

  /// The expected kind of every element reached through a reference.
  ///
  /// @param component the component id
  /// @param kind the element kind
  public record Target(String component, String kind) {
    /// Requires both parts of the kind's identity.
    public Target {
      Objects.requireNonNull(component);
      Objects.requireNonNull(kind);
    }
  }

  /// A member, record field or setting and the paths to follow from it. References have a target,
  /// records have fields and scalar paths have neither. List paths apply to each entry in order. By
  /// default an omitted value without a fallback or an empty list gives unknown.
  ///
  /// @param name the member, field or setting name
  /// @param type its declared type
  /// @param target the expected kind for a reference
  /// @param children paths on the referenced element or record
  /// @param setting whether this is a setting
  /// @param omissionAllowed whether an omitted value without fallback is supported
  /// @param emptyAllowed whether an empty list is supported
  public record Path(
      String name,
      Member.Type type,
      Optional<Target> target,
      List<Path> children,
      boolean setting,
      boolean omissionAllowed,
      boolean emptyAllowed) {
    /// Copies each branch. Registration checks the whole tree against the kinds.
    public Path {
      Objects.requireNonNull(name);
      Objects.requireNonNull(type);
      Objects.requireNonNull(target);
      children = List.copyOf(children);
    }

    /// A design value, including a list of integers or positions.
    ///
    /// @param name the member or field name
    /// @param type its declared type
    /// @return the value path
    public static Path value(String name, Member.Type type) {
      return new Path(name, type, Optional.empty(), List.of(), false, false, false);
    }

    /// An ELEMENT or ELEMENTS reference with the requested inputs of its destination.
    ///
    /// @param name the member or field name
    /// @param type the reference type
    /// @param component the destination component id
    /// @param kind the destination kind
    /// @param inputs the paths on each destination
    /// @return the reference path
    public static Path reference(
        String name, Member.Type type, String component, String kind, List<Path> inputs) {
      return new Path(
          name, type, Optional.of(new Target(component, kind)), inputs, false, false, false);
    }

    /// A RECORDS member with paths through its fields.
    ///
    /// @param name the records member
    /// @param fields the paths on each record
    /// @return the records path
    public static Path records(String name, List<Path> fields) {
      return new Path(name, Member.Type.RECORDS, Optional.empty(), fields, false, false, false);
    }

    /// A scalar setting from the current element's component.
    ///
    /// @param name the setting name
    /// @param type its declared type
    /// @return the setting path
    public static Path setting(String name, Member.Type type) {
      return new Path(name, type, Optional.empty(), List.of(), true, false, false);
    }

    /// The calculation handles an optional input with neither a written value nor a fallback.
    ///
    /// @return this path with omission allowed
    public Path allowOmission() {
      return new Path(name, type, target, children, setting, true, emptyAllowed);
    }

    /// The calculation handles a present but empty list.
    ///
    /// @return this path with an empty list allowed
    public Path allowEmpty() {
      return new Path(name, type, target, children, setting, omissionAllowed, true);
    }
  }

  /// How the effective value was supplied.
  public enum Source {
    /// A value supplied by the design.
    WRITTEN,
    /// A registered default.
    DEFAULT,
    /// A value inherited from a written setting.
    SETTING,
    /// A value inherited from a setting's registered default.
    SETTING_DEFAULT,
    /// An allowed absence without a fallback.
    OMITTED
  }

  /// The full identity of a setting used directly or through inheritance.
  ///
  /// @param component the component id
  /// @param group the settings group name
  /// @param setting the setting name
  public record SettingSource(String component, Name group, Name setting) {
    /// Requires all three parts of the setting's identity.
    public SettingSource {
      Objects.requireNonNull(component);
      Objects.requireNonNull(group);
      Objects.requireNonNull(setting);
    }
  }

  /// An immutable input. Scalars have one entry, lists retain their order and omissions have none.
  /// The engine supplies only immutable design values and nested projections.
  ///
  /// @param source the origin of the value
  /// @param values the entries in design order
  /// @param setting the setting's identity for an explicit or inherited setting input
  /// @param choiceWord the spelling of an effective choice
  public record Input(Source source, List<?> values, Optional<SettingSource> setting,
      Optional<Name> choiceWord) {
    /// Copies the entries in their design order.
    public Input {
      Objects.requireNonNull(source);
      Objects.requireNonNull(setting);
      Objects.requireNonNull(choiceWord);
      values = List.copyOf(values);
    }

    /// An input without a projected choice word.
    ///
    /// @param source the origin of the value
    /// @param values the entries in design order
    /// @param setting the supplying setting, when present
    public Input(Source source, List<?> values, Optional<SettingSource> setting) {
      this(source, values, setting, Optional.empty());
    }

    /// A member or field with no setting source.
    ///
    /// @param source the origin of the value
    /// @param values the entries in design order
    public Input(Source source, List<?> values) {
      this(source, values, Optional.empty());
    }
  }

  /// Only declared inputs, in declaration order. A record has no element name. A reference supplies
  /// the referenced element's name and its projected inputs, even for a default.
  ///
  /// @param elementName the element name, empty for records
  /// @param inputs the requested inputs in declaration order
  public record Projection(Optional<Name> elementName, Map<String, Input> inputs) {
    /// Keeps a read-only copy of the declared inputs.
    public Projection {
      Objects.requireNonNull(elementName);
      inputs = Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
    }

    /// The element's name, including the name reached by a reference.
    ///
    /// @return the element name
    public Name name() {
      return elementName.orElseThrow();
    }

    /// The source of a declared input.
    ///
    /// @param name the declared input
    /// @return how the value was supplied
    public Source source(String name) {
      return Objects.requireNonNull(inputs.get(name), "undeclared input").source();
    }

    /// The setting supplying a declared input, even when the member inherits its value.
    ///
    /// @param name the input that uses the setting
    /// @return the setting's identity
    /// @throws java.util.NoSuchElementException when the input has no setting source
    public SettingSource setting(String name) {
      return Objects.requireNonNull(inputs.get(name), "undeclared input").setting().orElseThrow();
    }

    /// Whether the input has an effective value, including an empty list.
    ///
    /// @param name the declared input
    /// @return true for a written value or a fallback
    public boolean has(String name) {
      return source(name) != Source.OMITTED;
    }

    /// Whether the design supplied the value explicitly.
    ///
    /// @param name the declared input
    /// @return true for a written value
    public boolean written(String name) {
      return source(name) == Source.WRITTEN;
    }

    private List<?> values(String name) {
      if (!has(name)) throw new IllegalStateException("omitted input " + name);
      return Objects.requireNonNull(inputs.get(name)).values();
    }

    /// The effective integer.
    ///
    /// @param name the INTEGER input
    /// @return its value
    public long integer(String name) {
      return (Long) values(name).getFirst();
    }

    /// The exact reduced number.
    ///
    /// @param name the NUMBER input
    /// @return its value
    public Rational number(String name) {
      return (Rational) values(name).getFirst();
    }

    /// The index in the member's choice order.
    ///
    /// @param name the CHOICE input
    /// @return its zero-based index
    public int choice(String name) {
      if (values(name).getFirst() instanceof Name) {
        throw new IllegalArgumentException("A socket choice has no index. Use choiceWord instead.");
      }
      return (Integer) values(name).getFirst();
    }

    /// The effective word of a fixed or socket choice.
    ///
    /// @param name the CHOICE input
    /// @return the selected word
    /// @since 0.5.41
    public Name choiceWord(String name) {
      if (!has(name)) throw new IllegalStateException("omitted input " + name);
      return Objects.requireNonNull(inputs.get(name)).choiceWord().orElseThrow();
    }

    /// The resource id as written.
    ///
    /// @param name the RESOURCE_ID input
    /// @return its value
    public String resourceId(String name) {
      return (String) values(name).getFirst();
    }

    /// A local name.
    ///
    /// @param member the NAME input
    /// @return its value
    public Name name(String member) {
      return (Name) values(member).getFirst();
    }

    /// The inclusive box.
    ///
    /// @param name the BOX input
    /// @return its value
    public Box box(String name) {
      return (Box) values(name).getFirst();
    }

    /// The positions in design order.
    ///
    /// @param name the POSITIONS input
    /// @return its points
    public List<Position> positions(String name) {
      return values(name).stream().map(Position.class::cast).toList();
    }

    /// The integers in design order.
    ///
    /// @param name the INTEGERS input
    /// @return its entries
    public List<Long> integers(String name) {
      return values(name).stream().map(Long.class::cast).toList();
    }

    /// The element reached by a single reference.
    ///
    /// @param name the ELEMENT input
    /// @return its destination
    public Projection element(String name) {
      return (Projection) values(name).getFirst();
    }

    /// The elements reached by the list, including repetitions.
    ///
    /// @param name the ELEMENTS input
    /// @return its destinations
    public List<Projection> elements(String name) {
      return values(name).stream().map(Projection.class::cast).toList();
    }

    /// The projected fields of each record in order.
    ///
    /// @param name the RECORDS input
    /// @return its records
    public List<Projection> records(String name) {
      return elements(name);
    }
  }
}

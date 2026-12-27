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
  @FunctionalInterface
  public interface Calculation {
    /// Return empty if any part of the design cannot be bounded.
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
    public static Path value(String name, Member.Type type) {
      return new Path(name, type, Optional.empty(), List.of(), false, false, false);
    }

    /// An ELEMENT or ELEMENTS reference with the requested inputs of its destination.
    public static Path reference(
        String name, Member.Type type, String component, String kind, List<Path> inputs) {
      return new Path(
          name, type, Optional.of(new Target(component, kind)), inputs, false, false, false);
    }

    /// A RECORDS member with paths through its fields.
    public static Path records(String name, List<Path> fields) {
      return new Path(name, Member.Type.RECORDS, Optional.empty(), fields, false, false, false);
    }

    /// A scalar setting from the current element's component.
    public static Path setting(String name, Member.Type type) {
      return new Path(name, type, Optional.empty(), List.of(), true, false, false);
    }

    /// The calculation handles an optional input with neither a written value nor a fallback.
    public Path allowOmission() {
      return new Path(name, type, target, children, setting, true, emptyAllowed);
    }

    /// The calculation handles a present but empty list.
    public Path allowEmpty() {
      return new Path(name, type, target, children, setting, omissionAllowed, true);
    }
  }

  /// How the effective value was supplied.
  public enum Source {
    WRITTEN,
    DEFAULT,
    SETTING,
    SETTING_DEFAULT,
    OMITTED
  }

  /// An immutable input. Scalars have one entry, lists retain their order and omissions have none.
  /// The engine supplies only immutable design values and nested projections.
  ///
  /// @param source the origin of the value
  /// @param values the entries in design order
  public record Input(Source source, List<?> values) {
    /// Copies the entries in their design order.
    public Input {
      Objects.requireNonNull(source);
      values = List.copyOf(values);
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
    public Name name() {
      return elementName.orElseThrow();
    }

    /// The source of a declared input.
    public Source source(String name) {
      return Objects.requireNonNull(inputs.get(name), "undeclared input").source();
    }

    /// Whether the input has an effective value, including an empty list.
    public boolean has(String name) {
      return source(name) != Source.OMITTED;
    }

    /// Whether the design supplied the value explicitly.
    public boolean written(String name) {
      return source(name) == Source.WRITTEN;
    }

    private List<?> values(String name) {
      if (!has(name)) throw new IllegalStateException("omitted input " + name);
      return Objects.requireNonNull(inputs.get(name)).values();
    }

    /// The effective integer.
    public long integer(String name) {
      return (Long) values(name).getFirst();
    }

    /// The exact reduced number.
    public Rational number(String name) {
      return (Rational) values(name).getFirst();
    }

    /// The index in the member's choice order.
    public int choice(String name) {
      return (Integer) values(name).getFirst();
    }

    /// The resource id as written.
    public String resourceId(String name) {
      return (String) values(name).getFirst();
    }

    /// A local name.
    public Name name(String member) {
      return (Name) values(member).getFirst();
    }

    /// The inclusive box.
    public Box box(String name) {
      return (Box) values(name).getFirst();
    }

    /// The positions in design order.
    public List<Position> positions(String name) {
      return values(name).stream().map(Position.class::cast).toList();
    }

    /// The integers in design order.
    public List<Long> integers(String name) {
      return values(name).stream().map(Long.class::cast).toList();
    }

    /// The element reached by a single reference.
    public Projection element(String name) {
      return (Projection) values(name).getFirst();
    }

    /// The elements reached by the list, including repetitions.
    public List<Projection> elements(String name) {
      return values(name).stream().map(Projection.class::cast).toList();
    }

    /// The projected fields of each record in order.
    public List<Projection> records(String name) {
      return elements(name);
    }
  }
}

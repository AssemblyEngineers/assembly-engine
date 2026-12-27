package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;

/// The source and typed answer of each omitted scalar lookup by one solve. Unlike a registered
/// field default, inheritance depends on whether that particular record wrote the field.
public final class InheritanceObservations {
  private final Map<Slot, Answer> observed = new ConcurrentSkipListMap<>();

  /// Starts a fresh record for the target, direct references and peer views of one solve.
  public InheritanceObservations() {}

  /// The exact record in a records member and the field read within it.
  ///
  /// @param index zero-based index in the written list
  /// @param name declared field name
  public record Field(int index, String name) {
    /// Checks the index even when it comes from a saved file.
    public Field {
      if (index < 0) throw SolveInputs.invalid();
      new Name(name);
    }
  }

  /// A scalar member or one field at a specific index of a records member.
  ///
  /// @param element name of the element providing the view
  /// @param member name of the scalar or records member
  /// @param field address within the records member, empty for a scalar
  public record Slot(String element, String member, Optional<Field> field)
      implements Comparable<Slot> {
    /// Checks the names in both forms of the path.
    public Slot {
      new Name(element);
      new Name(member);
    }

    /// Addresses a scalar member.
    ///
    /// @param element name of the element
    /// @param member name of its scalar member
    public Slot(String element, String member) {
      this(element, member, Optional.empty());
    }

    /// Addresses one record field.
    ///
    /// @param element name of the element
    /// @param member name of its records member
    /// @param index zero-based index in the written list
    /// @param field declared field name
    public Slot(String element, String member, int index, String field) {
      this(element, member, Optional.of(new Field(index, field)));
    }

    @Override
    public int compareTo(Slot other) {
      var order = CodePointOrder.INSTANCE;
      int byElement = order.compare(element, other.element);
      if (byElement != 0) return byElement;
      int byMember = order.compare(member, other.member);
      if (byMember != 0) return byMember;
      if (field.isEmpty()) return other.field.isEmpty() ? 0 : -1;
      if (other.field.isEmpty()) return 1;
      var left = field.orElseThrow();
      var right = other.field.orElseThrow();
      int byIndex = Integer.compare(left.index(), right.index());
      return byIndex != 0 ? byIndex : order.compare(left.name(), right.name());
    }

    /// Keeps indexes numeric, so record 2 sorts before record 10.
    private JsonArray encode() {
      var owner = new JsonString(element);
      var name = new JsonString(member);
      if (field.isEmpty()) return new JsonArray(List.of(owner, name));
      var address = field.orElseThrow();
      return new JsonArray(
          List.of(owner, name, new JsonInteger(address.index()), new JsonString(address.name())));
    }

    /// A saved path may stop at the member or identify a record and its field.
    private static Slot read(JsonValue value) {
      var parts = ((JsonArray) value).elements();
      if (parts.size() == 2) return new Slot(text(parts.getFirst()), text(parts.getLast()));
      if (parts.size() != 4) throw SolveInputs.invalid();
      return new Slot(
          text(parts.getFirst()),
          text(parts.get(1)),
          Math.toIntExact(((JsonInteger) parts.get(2)).value()),
          text(parts.getLast()));
    }
  }

  /// A setting of the component that owns the element, even for a read through another component.
  ///
  /// @param component id of the element's component
  /// @param group settings group registered by that component
  /// @param setting setting identified by the member's inheritance declaration
  public record Source(String component, String group, String setting) {
    /// Uses the component and name grammars of a captured setting.
    public Source {
      if (!Forms.COMPONENT_ID.matcher(component).matches()) throw SolveInputs.invalid();
      new Name(group);
      new Name(setting);
    }

    private JsonArray encode() {
      return new JsonArray(
          List.of(new JsonString(component), new JsonString(group), new JsonString(setting)));
    }

    /// Absence and an address have different wire shapes.
    private static Optional<Source> read(JsonValue value) {
      if (value == JsonNull.NULL) return Optional.empty();
      var parts = ((JsonArray) value).elements();
      if (parts.size() != 3) throw SolveInputs.invalid();
      return Optional.of(
          new Source(text(parts.getFirst()), text(parts.get(1)), text(parts.getLast())));
    }
  }

  /// One read, including the two distinct ways a solver can catch a refusal. A null source means
  /// the member inherits nothing. A source with a null value means the setting supplied no value.
  ///
  /// @param type the declared scalar type
  /// @param source the supplying setting, empty when the member has no binding
  /// @param value the typed result or JSON null on refusal
  public record Answer(Member.Type type, Optional<Source> source, JsonValue value) {
    /// A number is a reduced pair. A choice uses the inheriting member's word order.
    public Answer {
      if (source.isEmpty() && value != JsonNull.NULL) throw SolveInputs.invalid();
      boolean valid =
          switch (type) {
            case INTEGER -> value == JsonNull.NULL || value instanceof JsonInteger;
            case NUMBER ->
                value == JsonNull.NULL || MemberDefaultObservations.reducedFraction(value);
            case CHOICE ->
                value == JsonNull.NULL
                    || (value instanceof JsonInteger(long index)
                        && index >= 0
                        && index <= Integer.MAX_VALUE);
            case BOX,
                POSITIONS,
                INTEGERS,
                RECORDS,
                NAME,
                RESOURCE_ID,
                ELEMENT,
                ELEMENTS,
                DATA_FILE ->
                false;
          };
      if (!valid) throw SolveInputs.invalid();
    }
  }

  /// Adds the result of a declaration-checked read on the omitted branch. Repeated reads of the
  /// same address see the same captured values, so they share a row.
  ///
  /// @param slot the omitted member or field that was read
  /// @param answer the result of that read
  public void observe(Slot slot, Answer answer) {
    observed.putIfAbsent(slot, answer);
  }

  /// Actual reads need evidence even if none of them found an inheritance declaration.
  ///
  /// @return the recorded rows in path order, empty when no lookup took place
  public Optional<JsonArray> observation() {
    if (observed.isEmpty()) return Optional.empty();
    return Optional.of(
        new JsonArray(
            observed.entrySet().stream()
                .<JsonValue>map(row -> new Lookup(row.getKey(), row.getValue()).encode())
                .toList()));
  }

  /// The address and the typed outcome, in canonical order.
  private record Lookup(Slot slot, Answer answer) {
    /// Writes the source even when the setting supplied no value.
    private JsonArray encode() {
      return new JsonArray(
          List.of(
              slot.encode(),
              new JsonString(answer.type().name()),
              answer.source().<JsonValue>map(Source::encode).orElse(JsonNull.NULL),
              answer.value()));
    }

    /// Each row carries exactly one address and one typed outcome.
    private static Lookup read(JsonArray row) {
      var parts = row.elements();
      if (parts.size() != 4) throw SolveInputs.invalid();
      var answer =
          new Answer(
              Member.Type.valueOf(text(parts.get(1))), Source.read(parts.get(2)), parts.getLast());
      return new Lookup(Slot.read(parts.getFirst()), answer);
    }
  }

  /// An empty list is evidence that the solver made no such read. A missing list is a legacy file.
  public static final class Replay {
    private final List<Lookup> lookups;

    private Replay(List<Lookup> lookups) {
      this.lookups = List.copyOf(lookups);
    }

    /// Each saved slot must still be visible and omitted, with the same source and value.
    ///
    /// @param binding the current design and settings declarations
    /// @param scope the current target, directly named elements and recorded peer views
    /// @return whether every saved lookup still gives the same answer
    public boolean matches(EditorResult.SolvedBinding binding, List<EditorResult.Element> scope) {
      if (lookups.isEmpty()) return true;
      var current = new InheritedSettings(binding, scope);
      return lookups.stream().allMatch(row -> current.matches(row.slot(), row.answer()));
    }
  }

  /// Reads only complete, distinct paths in canonical order, before looking up any current names.
  ///
  /// @param input stream positioned immediately before the array of rows
  /// @return the validated observations
  /// @throws NotCanonical if the input is malformed
  public static Replay read(CanonicalStream input) throws NotCanonical {
    SolveInputs.require(input, Token.START_ARRAY);
    var lookups = new ArrayList<Lookup>();
    for (Token token = input.next(); token != Token.END_ARRAY; token = input.next()) {
      if (token != Token.START_ARRAY) throw SolveInputs.invalid();
      var row = Lookup.read((JsonArray) input.value());
      if (!lookups.isEmpty() && lookups.getLast().slot().compareTo(row.slot()) >= 0) {
        throw SolveInputs.invalid();
      }
      lookups.add(row);
    }
    return new Replay(lookups);
  }

  /// Both the writer and the legacy reader use the same scope and omission test.
  ///
  /// @param metadata the current declarations
  /// @param scope the target, directly named elements and recorded peer views
  /// @return whether the scope contains an omitted scalar with an inheritance declaration
  public static boolean eligible(EditorResult.Metadata metadata, List<EditorResult.Element> scope) {
    return InheritedSettings.eligible(metadata, scope);
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }
}

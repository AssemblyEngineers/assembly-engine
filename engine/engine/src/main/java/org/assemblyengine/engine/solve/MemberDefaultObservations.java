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
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.jspecify.annotations.Nullable;

/// The registered fallbacks consulted through a solve's target and named elements.
public final class MemberDefaultObservations {
  private final Map<Slot, Fallback> observed = new ConcurrentSkipListMap<>();

  /// Starts an observation set for one solve and its retained binding.
  public MemberDefaultObservations() {}

  /// Called only after declaration checking and only on the omitted branch of a default read. Every
  /// record in a records member shares its field registration, regardless of index.
  public void observe(Slot slot, String declaredType, List<String> choices, JsonObject facts) {
    var type = FallbackType.valueOf(declaredType);
    observed.computeIfAbsent(slot, _ -> new Fallback(type, effective(type, choices, facts)));
  }

  /// No lookup yields no field, preserving the context bytes of solves without these reads.
  public Optional<JsonArray> observation() {
    if (observed.isEmpty()) return Optional.empty();
    return Optional.of(
        new JsonArray(
            observed.entrySet().stream()
                .<JsonValue>map(entry -> new Lookup(entry.getKey(), entry.getValue()).encode())
                .toList()));
  }

  /// A validated, immutable set of observations to compare independently of the payload.
  public static final class Replay {
    private final List<Lookup> lookups;

    private Replay(List<Lookup> lookups) {
      this.lookups = List.copyOf(lookups);
    }

    /// Only the same scope the worker could read may supply a registered fallback.
    public boolean matches(EditorResult.Metadata metadata, List<EditorResult.Element> scope) {
      return lookups.stream().allMatch(lookup -> lookup.matches(metadata, scope));
    }
  }

  /// Reads only canonical, nonempty and strictly ordered evidence.
  public static Replay read(CanonicalStream input) throws NotCanonical {
    SolveInputs.require(input, Token.START_ARRAY);
    var lookups = new ArrayList<Lookup>();
    for (Token token = input.next(); token != Token.END_ARRAY; token = input.next()) {
      if (token != Token.START_ARRAY) throw SolveInputs.invalid();
      var lookup = Lookup.read((JsonArray) input.value());
      if (!lookups.isEmpty() && lookups.getLast().slot().compareTo(lookup.slot()) >= 0) {
        throw SolveInputs.invalid();
      }
      lookups.add(lookup);
    }
    if (lookups.isEmpty()) throw SolveInputs.invalid();
    return new Replay(lookups);
  }

  /// Identifies an element member or a field of its records member by their design names.
  public record Slot(String element, String member, Optional<String> field)
      implements Comparable<Slot> {
    /// Uses the same name grammar whether the slot comes from a worker or a saved context.
    public Slot {
      new Name(element);
      new Name(member);
      field.ifPresent(Name::new);
    }

    @Override
    public int compareTo(Slot other) {
      var order = CodePointOrder.INSTANCE;
      int byElement = order.compare(element, other.element);
      if (byElement != 0) return byElement;
      int byMember = order.compare(member, other.member);
      if (byMember != 0) return byMember;
      return order.compare(field.orElse(""), other.field.orElse(""));
    }

    /// The path length distinguishes an element member from a record field.
    private JsonArray encode() {
      var owner = new JsonString(element);
      var memberName = new JsonString(member);
      return new JsonArray(
          field.isEmpty()
              ? List.of(owner, memberName)
              : List.of(owner, memberName, new JsonString(field.orElseThrow())));
    }

    /// A lookup stops at a scalar member or one field of its records member.
    private static Slot read(JsonArray path) {
      var parts = path.elements();
      if (parts.size() != 2 && parts.size() != 3) throw SolveInputs.invalid();
      return new Slot(
          text(parts.getFirst()),
          text(parts.get(1)),
          parts.size() == 3 ? Optional.of(text(parts.getLast())) : Optional.empty());
    }

    private static String text(JsonValue value) {
      return ((JsonString) value).value();
    }
  }

  /// One observed outcome at a declaration that can supply it.
  private record Lookup(Slot slot, Fallback fallback) {
    private JsonArray encode() {
      return new JsonArray(
          List.of(slot.encode(), new JsonString(fallback.type().name()), fallback.value()));
    }

    /// Checks the address and outcome before any access to the current registration.
    private static Lookup read(JsonArray encoded) {
      var row = encoded.elements();
      if (row.size() != 3) throw SolveInputs.invalid();
      var slot = Slot.read((JsonArray) row.getFirst());
      var type = FallbackType.valueOf(((JsonString) row.get(1)).value());
      return new Lookup(slot, new Fallback(type, row.getLast()));
    }

    /// The element's component disambiguates kinds with the same local name.
    private boolean matches(EditorResult.Metadata metadata, List<EditorResult.Element> scope) {
      return scope.stream()
          .filter(element -> element.name().equals(slot.element()))
          .filter(element -> !element.component().equals("kernel"))
          .findFirst()
          .flatMap(element ->
              metadata.kinds().stream()
                  .filter(kind ->
                      kind.component().equals(element.component())
                          && kind.name().equals(element.kind()))
                  .findFirst())
          .filter(this::matches)
          .isPresent();
    }

    /// A current declaration must still support the same kind of fallback.
    private boolean matches(EditorResult.Kind kind) {
      String member = slot.member();
      String type = kind.members().get(member);
      var presentation = kind.presentation().member(member);
      if (slot.field().isEmpty()) {
        return kind.optional().contains(member)
            && fallback.matches(
                type, kind.choices().getOrDefault(member, List.of()), presentation.facts());
      }
      if (!"RECORDS".equals(type)) return false;
      String fieldName = slot.field().orElseThrow();
      var facts =
          presentation
              .fields()
              .getOrDefault(fieldName, EditorResult.MemberPresentation.EMPTY.facts());
      return kind.fields().getOrDefault(member, List.of()).stream()
          .filter(field -> field.optional() && field.name().equals(fieldName))
          .anyMatch(field -> fallback.matches(field.type(), field.choices(), facts));
    }
  }

  /// These are the only member types with a registered default.
  private enum FallbackType {
    INTEGER,
    CHOICE,
    NUMBER,
    ELEMENT,
    DATA_FILE
  }

  /// Null retains a caught missing-default refusal. A choice's index is the value read by Java, so
  /// reordering the words can matter even when the registered default word stays the same. An
  /// element or a data file is the name or the file string as the kind declares it.
  private record Fallback(FallbackType type, JsonValue value) {
    /// A typed outcome has one wire representation.
    private Fallback {
      boolean valid =
          switch (type) {
            case INTEGER -> value == JsonNull.NULL || value instanceof JsonInteger;
            case CHOICE ->
                value == JsonNull.NULL
                    || (value instanceof JsonInteger(long index)
                        && index >= 0
                        && index <= Integer.MAX_VALUE);
            case NUMBER -> value == JsonNull.NULL || reducedFraction(value);
            case ELEMENT, DATA_FILE -> value == JsonNull.NULL || value instanceof JsonString;
          };
      if (!valid) throw SolveInputs.invalid();
    }

    private boolean matches(@Nullable String declared, List<String> choices, JsonObject facts) {
      return type.name().equals(declared) && value.equals(effective(type, choices, facts));
    }
  }

  /// The rational constructor checks positivity and reduction without changing the stored terms.
  private static boolean reducedFraction(JsonValue value) {
    if (!(value instanceof JsonArray(var parts)) || parts.size() != 2) return false;
    if (!(parts.getFirst() instanceof JsonInteger(long numerator))
        || !(parts.getLast() instanceof JsonInteger(long denominator))) return false;
    new Rational(numerator, denominator);
    return true;
  }

  /// Projects presentation to the value the accessor exposes, independent of its display facts.
  private static JsonValue effective(FallbackType type, List<String> choices, JsonObject facts) {
    var registered = facts.members().get("default");
    if (registered == null) return JsonNull.NULL;
    return switch (type) {
      case INTEGER, ELEMENT, DATA_FILE -> registered;
      case CHOICE -> new JsonInteger(choices.indexOf(((JsonString) registered).value()));
      case NUMBER -> {
        var fraction = Numbers.reduced(((JsonString) registered).value()).orElseThrow();
        yield new JsonArray(
            List.of(
                new JsonInteger(fraction.numerator().longValueExact()),
                new JsonInteger(fraction.denominator().longValueExact())));
      }
    };
  }
}

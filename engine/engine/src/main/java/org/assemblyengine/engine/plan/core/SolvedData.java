package org.assemblyengine.engine.plan.core;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.CapturedWorld;
import org.assemblyengine.engine.core.SolveInputs;
import org.assemblyengine.engine.core.SolveInputs.AreaObservation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.jspecify.annotations.Nullable;

/// Framing and structural checks for a solved-data file.
public final class SolvedData {
  private static final int HEADER_SIZE = 13;
  private static final int MAGIC_SIZE = 8;
  private static final int VERSION_OFFSET = 8;
  private static final int FORMAT_VERSION = 1;
  private static final int CONTEXT_LENGTH_OFFSET = 9;
  private static final int CONTEXT_LENGTH_SIZE = 4;
  private static final int PAIR_SIZE = 2;
  private static final int GROUP_SIZE = 4;
  private static final int DECLARATION_SIZE = 6;
  private static final int FIELD_SIZE = 5;
  private static final int POSITION_SIZE = 3;
  private static final int FIRST_INDEX = 0;
  private static final int SECOND_INDEX = 1;
  private static final int THIRD_INDEX = 2;
  private static final int FOURTH_INDEX = 3;
  private static final int FIFTH_INDEX = 4;
  private static final int SIXTH_INDEX = 5;

  private static final byte[] MAGIC = "AEJOBDAT".getBytes(StandardCharsets.US_ASCII);

  private SolvedData() {}

  /// A view over captured file bytes: validation reads only the context, never copies the payload.
  public static final class Envelope {
    private final Header header;
    private final WorldObservations.Comparison comparison;
    private final byte[] file;
    private final int payloadStart;

    /// Holds the checked header and a slice of the compile-owned file until a lowerer needs its
    /// payload.
    private Envelope(
        Header header, WorldObservations.Comparison comparison, byte[] file, int payloadStart) {
      this.header = header;
      this.comparison = comparison;
      this.file = file;
      this.payloadStart = payloadStart;
    }

    /// Returns the validated context fields shared by both wire shapes.
    public JsonObject constraints() {
      return header.constraints();
    }

    /// Returns the observed area scope and projection, including an observed empty projection.
    public Optional<AreaObservation> areas() {
      return header.areas();
    }

    /// Whether every replayed world value matches the selected snapshot.
    public boolean worldMatches() {
      return comparison == WorldObservations.Comparison.MATCH;
    }

    /// Returns an independent copy of the payload.
    public byte[] payload() {
      return Arrays.copyOfRange(file, payloadStart, file.length);
    }
  }

  /// The context data retained across world rows and the wire shape that follows it.
  private record Header(
      JsonObject constraints, Optional<AreaObservation> areas, boolean observed) {}

  /// Writes the framing around a kernel-produced context and the solver's payload.
  public static byte[] write(byte[] context, byte[] payload) {
    return ByteBuffer.allocate(
            Math.addExact(HEADER_SIZE, Math.addExact(context.length, payload.length)))
        .put(MAGIC)
        .put((byte) FORMAT_VERSION)
        .putInt(context.length)
        .put(context)
        .put(payload)
        .array();
  }

  /// Reads a structurally valid envelope, without comparing it to a current binding.
  public static Optional<Envelope> read(byte[] bytes) {
    return checked(bytes, null);
  }

  /// Validates and compares the observed world rows against one captured planning snapshot.
  public static Optional<Envelope> read(byte[] bytes, CapturedWorld world) {
    return checked(bytes, world);
  }

  /// Confines the canonical reader to the declared context, leaving the payload uninterpreted.
  private static Optional<Envelope> checked(byte[] bytes, @Nullable CapturedWorld world) {
    if (bytes.length < HEADER_SIZE
        || !Arrays.equals(MAGIC, 0, MAGIC_SIZE, bytes, 0, MAGIC_SIZE)
        || bytes[VERSION_OFFSET] != FORMAT_VERSION) {
      return Optional.empty();
    }
    long length =
        Integer.toUnsignedLong(
            ByteBuffer.wrap(bytes, CONTEXT_LENGTH_OFFSET, CONTEXT_LENGTH_SIZE).getInt());
    if (length > Integer.MAX_VALUE || length > bytes.length - (long) HEADER_SIZE)
      return Optional.empty();
    int end = HEADER_SIZE + (int) length;
    try {
      var input = CanonicalJson.stream(bytes, HEADER_SIZE, (int) length);
      Header header = header(input);
      var comparison = WorldObservations.Comparison.MATCH;
      if (header.observed()) {
        require(input, Token.KEY);
        field(input, "world", Token.START_ARRAY);
        Token first = input.next();
        if (header.areas().isEmpty() && first == Token.END_ARRAY) throw invalid();
        comparison = new WorldObservations(input, world).read(first);
      }
      require(input, Token.END_OBJECT);
      require(input, Token.END);
      return Optional.of(new Envelope(header, comparison, bytes, end));
    } catch (NotCanonical | InvalidContext invalid) {
      return Optional.empty();
    }
  }

  /// Checks the header before snapshot access so a snapshot fault is never classified as bad data.
  private static Header header(CanonicalStream input) throws NotCanonical {
    try {
      require(input, Token.START_OBJECT);
      require(input, Token.KEY);
      boolean observed = input.string().equals("areas");
      Optional<AreaObservation> areas = Optional.empty();
      if (observed) {
        Token type = input.next();
        if (type == Token.START_ARRAY) areas = Optional.of(SolveInputs.readAreas(input));
        else if (type != Token.NULL) throw invalid();
        require(input, Token.KEY);
      }

      return new Header(constraints(input), areas, observed);
    } catch (IllegalArgumentException
        | ArithmeticException
        | ClassCastException
        | IndexOutOfBoundsException
        | NullPointerException invalid) {
      throw new InvalidContext(invalid);
    }
  }

  /// Reads the four required base members in canonical key order and checks their typed values.
  private static JsonObject constraints(CanonicalStream input) throws NotCanonical {
    field(input, "bounds", Token.START_ARRAY);
    JsonValue bounds = input.value();
    box(bounds);
    require(input, Token.KEY);
    field(input, "groups", Token.START_ARRAY);
    JsonValue declarations = input.value();
    groups(declarations);

    require(input, Token.KEY);
    field(input, "member", Token.STRING);
    JsonValue member = input.value();
    name(member);
    require(input, Token.KEY);
    field(input, "protections", Token.START_ARRAY);
    JsonValue protectedBoxes = input.value();
    protections(protectedBoxes);

    return new JsonObject(
        Map.of(
            "bounds",
            bounds,
            "groups",
            declarations,
            "member",
            member,
            "protections",
            protectedBoxes));
  }

  private static void field(CanonicalStream input, String key, Token type) throws NotCanonical {
    if (!input.string().equals(key)) throw invalid();
    require(input, type);
  }

  private static void require(CanonicalStream input, Token expected) throws NotCanonical {
    if (input.next() != expected) throw invalid();
  }

  /// Checks boxes and the order and uniqueness of their protection names.
  private static void protections(JsonValue value) {
    String previous = "";
    for (JsonValue entry : array(value)) {
      List<JsonValue> pair = exact(entry, PAIR_SIZE);
      String current = name(pair.get(FIRST_INDEX));
      if (CodePointOrder.INSTANCE.compare(previous, current) >= 0) throw invalid();
      previous = current;
      box(pair.get(SECOND_INDEX));
    }
  }

  /// Checks group order and all declarations against their own typed values.
  private static void groups(JsonValue value) {
    List<JsonValue> groups = array(value);
    var components = new LinkedHashSet<String>();
    String previousComponent = "";
    String previousGroup = "";
    for (JsonValue item : groups) {
      List<JsonValue> group = exact(item, GROUP_SIZE);
      String component = text(group.get(FIRST_INDEX));
      if (!component.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*")) throw invalid();

      String groupName = name(group.get(SECOND_INDEX));
      int order = CodePointOrder.INSTANCE.compare(previousComponent, component);
      if (!(order < 0
          || (order == 0 && CodePointOrder.INSTANCE.compare(previousGroup, groupName) < 0)))
        throw invalid();
      if (!components.add(component)) throw invalid();
      previousComponent = component;
      previousGroup = groupName;

      boolean used = bool(group.get(THIRD_INDEX));
      long usedOfName =
          groups.stream()
              .map(g -> exact(g, GROUP_SIZE))
              .filter(g -> text(g.get(SECOND_INDEX)).equals(groupName) && bool(g.get(THIRD_INDEX)))
              .count();
      members(
          group.get(FOURTH_INDEX),
          !used ? State.ABSENT : usedOfName > 1 ? State.AMBIGUOUS : State.ACCESSIBLE);
    }
  }

  /// How the values of a selected group can be read.
  private enum State {
    ABSENT,
    AMBIGUOUS,
    ACCESSIBLE
  }

  /// Checks member declarations and the states of their values.
  private static void members(JsonValue value, State groupState) {
    String previous = "";
    for (JsonValue item : array(value)) {
      List<JsonValue> declaration = exact(item, DECLARATION_SIZE);
      String current = name(declaration.get(FIRST_INDEX));
      if (CodePointOrder.INSTANCE.compare(previous, current) >= 0) throw invalid();
      previous = current;

      String type = text(declaration.get(SECOND_INDEX));
      if (!Set.of(
              "INTEGER",
              "RESOURCE_ID",
              "CHOICE",
              "BOX",
              "POSITIONS",
              "NUMBER",
              "RECORDS",
              "INTEGERS")
          .contains(type)) throw invalid();
      String presence = text(declaration.get(THIRD_INDEX));
      if (!presence.equals("REQUIRED") && !presence.equals("OPTIONAL")) throw invalid();

      List<JsonValue> choices = choices(type, declaration.get(FOURTH_INDEX));
      List<JsonValue> fields = fields(type, declaration.get(FIFTH_INDEX));
      List<JsonValue> held = array(declaration.get(SIXTH_INDEX));
      if (held.isEmpty()) throw invalid();
      String state = text(held.get(FIRST_INDEX));
      if (groupState == State.ABSENT && !state.equals("absent")) throw invalid();
      if (groupState == State.AMBIGUOUS && !state.equals("ambiguous")) throw invalid();
      if (groupState == State.ACCESSIBLE && state.equals("ambiguous")) throw invalid();

      switch (state) {
        case "absent", "ambiguous" -> {
          if (held.size() != 1) throw invalid();
        }
        case "present" -> {
          if (held.size() != 2) throw invalid();
          typed(type, choices, fields, held.get(SECOND_INDEX));
        }
        default -> throw new IllegalArgumentException("invalid setting state");
      }
    }
  }

  /// Checks the choices of a declaration.
  private static List<JsonValue> choices(String type, JsonValue value) {
    List<JsonValue> choices = array(value);
    if (type.equals("CHOICE") == choices.isEmpty()) throw invalid();
    var seen = new LinkedHashSet<String>();
    for (JsonValue choice : choices) if (!seen.add(name(choice))) throw invalid();
    return choices;
  }

  /// Checks record fields, whose order is declaration order rather than name order.
  private static List<JsonValue> fields(String type, JsonValue value) {
    List<JsonValue> fields = array(value);
    if (type.equals("RECORDS") == fields.isEmpty()) throw invalid();
    var seen = new LinkedHashSet<String>();
    for (JsonValue item : fields) {
      List<JsonValue> field = exact(item, FIELD_SIZE);
      if (!seen.add(name(field.get(FIRST_INDEX)))) throw invalid();
      String fieldType = text(field.get(SECOND_INDEX));
      if (!Set.of("BOX", "INTEGER", "RESOURCE_ID", "CHOICE").contains(fieldType)) throw invalid();
      if (!text(field.get(THIRD_INDEX)).equals("REQUIRED")) throw invalid();
      choices(fieldType, field.get(FOURTH_INDEX));
      if (!array(field.get(FIFTH_INDEX)).isEmpty()) throw invalid();
    }
    return fields;
  }

  /// Checks a typed setting or record field without coercing it.
  private static void typed(
      String type, List<JsonValue> choices, List<JsonValue> fields, JsonValue value) {
    switch (type) {
      case "INTEGER" -> integer(value);
      case "RESOURCE_ID" -> {
        if (!text(value).matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) throw invalid();
      }
      case "CHOICE" -> {
        if (integer(value) < 0 || integer(value) >= choices.size()) throw invalid();
      }
      case "BOX" -> box(value);
      case "POSITIONS" -> array(value).forEach(SolvedData::position);
      case "INTEGERS" -> array(value).forEach(SolvedData::integer);
      case "NUMBER" -> {
        List<JsonValue> terms = exact(value, PAIR_SIZE);
        new Rational(integer(terms.get(FIRST_INDEX)), integer(terms.get(SECOND_INDEX)));
      }
      case "RECORDS" -> {
        for (JsonValue item : array(value)) {
          List<JsonValue> record = exact(item, fields.size());
          for (int i = 0; i < fields.size(); i++) {
            List<JsonValue> field = exact(fields.get(i), FIELD_SIZE);
            typed(
                text(field.get(SECOND_INDEX)),
                array(field.get(FOURTH_INDEX)),
                List.of(),
                record.get(i));
          }
        }
      }
      default -> throw new IllegalArgumentException("invalid setting type");
    }
  }

  /// Checks the two ordered corners of a box.
  private static void box(JsonValue value) {
    List<JsonValue> corners = exact(value, PAIR_SIZE);
    List<JsonValue> min = position(corners.get(FIRST_INDEX));
    List<JsonValue> max = position(corners.get(SECOND_INDEX));
    for (int i = 0; i < POSITION_SIZE; i++)
      if (integer(min.get(i)) > integer(max.get(i))) throw invalid();
  }

  private static List<JsonValue> position(JsonValue value) {
    List<JsonValue> position = exact(value, POSITION_SIZE);
    position.forEach(SolvedData::integer);
    return position;
  }

  private static List<JsonValue> exact(JsonValue value, int size) {
    List<JsonValue> result = array(value);
    if (result.size() != size) throw invalid();
    return result;
  }

  private static List<JsonValue> array(JsonValue value) {
    return ((JsonArray) value).elements();
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }

  private static String name(JsonValue value) {
    return new Name(text(value)).text();
  }

  private static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  private static boolean bool(JsonValue value) {
    if (!(value instanceof JsonBoolean)) throw invalid();
    return value == JsonBoolean.TRUE;
  }

  /// A malformed context, distinguished from faults in the snapshot used for comparison.
  static final class InvalidContext extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    private InvalidContext() {
      super("invalid solved context");
    }

    InvalidContext(Throwable cause) {
      super("invalid solved context", cause);
    }
  }

  static InvalidContext invalid() {
    return new InvalidContext();
  }
}

package org.assemblyengine.engine.plan.lower;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;

/// A test component whose kinds write a structure as data. A `structure_type` is data-only: flat
/// records of its sections, its curves, its braces and its slots, every place in them given
/// relative to the span. A `span` names a type and gives the path, and its lowerer turns the type's
/// records into one sweep for that path. An `ornament` is a part that stamps one block on a slot of
/// a span. Nothing here knows any kind of structure: each type's records are turned into sections,
/// keys, braces and slots the same way.
///
/// The sweep's pieces take places as station indexes, so the lowerer computes them from the span's
/// own stations: a fraction of the span is the station nearest it, rounded half up, and a curve is
/// a key wherever its height changes, each height a parabola through the curve's ends and middle
/// rounded half up in exact integers.
final class StructureTypes {
  static final String COMPONENT = "fixture.structures";
  static final String TYPE = "structure_type";
  static final Role BODY =
      new Role(new RoleName("structures:body"), SpatialClass.BODY, Scope.UNSCOPED);
  static final String FACING = "facing";

  private static final Name SECTIONS = new Name("sections");
  private static final Name CURVES = new Name("curves");
  private static final Name BRACES = new Name("braces");
  private static final Name SLOTS = new Name("slots");
  private static final Name LINE = new Name("line");
  private static final Name AT = new Name("at");
  private static final Name ACROSS = new Name("across");
  private static final Name UP = new Name("up");
  private static final Name TOP = new Name("top");
  private static final Name ENDS = new Name("ends");
  private static final Name MIDDLE = new Name("middle");
  private static final Name PART = new Name("part");
  private static final Name FROM = new Name("from");
  private static final Name FROM_ACROSS = new Name("from_across");
  private static final Name FROM_UP = new Name("from_up");
  private static final Name TO = new Name("to");
  private static final Name TO_ACROSS = new Name("to_across");
  private static final Name TO_UP = new Name("to_up");
  private static final Name STEP = new Name("step");
  private static final Name REACH = new Name("reach");
  private static final Name EVERY = new Name("every");
  private static final Name START = new Name("start");
  private static final Name FLAT = new Name("flat");
  private static final Name GENTLE = new Name("gentle");
  private static final Name DIAGONAL = new Name("diagonal");
  private static final Name STEEP = new Name("steep");
  private static final Name NAME = new Name("name");
  private static final Name FOLLOWS = new Name("follows");
  private static final Name OF_TYPE = new Name("type");
  private static final Name PATH = new Name("path");
  private static final Name RADIUS = new Name("radius");

  // The scopes of the names of a structure type: the lines its sections and curves define and its
  // braces and slots refer to, the slots, and the roles of its parts, which no member defines.
  private static final Name LINES = new Name("line");
  private static final Name SLOT_NAMES = new Name("slot");
  private static final Name ROLES = new Name("role");

  /// The members of a structure type. A section is at every station, or with `at` at the one
  /// station nearest that fraction of the span. A curve is a section one cell high whose height
  /// goes from its `ends` to its `middle` and back along the span. A brace goes `step` stations on,
  /// or `reach` of the span; it starts at station `start`, or at the fraction `at`, and repeats
  /// `every` stations, or stands once when it gives no `every`.
  static final List<Member> TYPE_MEMBERS =
      List.of(
          Member.optional(
              Member.records(
                  SECTIONS,
                  Member.optional(Member.definesName(LINE, LINES)),
                  Member.optional(Member.number(AT)),
                  Member.optional(ACROSS, Member.Type.INTEGER),
                  Member.required(UP, Member.Type.INTEGER),
                  Member.optional(TOP, Member.Type.INTEGER),
                  Member.openName(PART, ROLES))),
          Member.optional(
              Member.records(
                  CURVES,
                  Member.optional(Member.definesName(LINE, LINES)),
                  Member.optional(ACROSS, Member.Type.INTEGER),
                  Member.required(ENDS, Member.Type.INTEGER),
                  Member.required(MIDDLE, Member.Type.INTEGER),
                  Member.openName(PART, ROLES))),
          Member.optional(
              Member.records(
                  BRACES,
                  Member.refersToName(FROM, LINES),
                  Member.optional(FROM_ACROSS, Member.Type.INTEGER),
                  Member.optional(FROM_UP, Member.Type.INTEGER),
                  Member.refersToName(TO, LINES),
                  Member.optional(TO_ACROSS, Member.Type.INTEGER),
                  Member.optional(TO_UP, Member.Type.INTEGER),
                  Member.optional(STEP, Member.Type.INTEGER),
                  Member.optional(Member.number(REACH)),
                  Member.optional(START, Member.Type.INTEGER),
                  Member.optional(Member.number(AT)),
                  Member.optional(EVERY, Member.Type.INTEGER),
                  Member.openName(FLAT, ROLES),
                  Member.openName(GENTLE, ROLES),
                  Member.openName(DIAGONAL, ROLES),
                  Member.openName(STEEP, ROLES))),
          Member.optional(
              Member.records(
                  SLOTS,
                  Member.definesName(NAME, SLOT_NAMES),
                  Member.optional(Member.refersToName(FOLLOWS, LINES)),
                  Member.optional(ACROSS, Member.Type.INTEGER),
                  Member.optional(UP, Member.Type.INTEGER),
                  Member.required(EVERY, Member.Type.INTEGER))));

  private static final List<Member> SPAN_MEMBERS =
      List.of(
          Member.required(OF_TYPE, Member.Type.ELEMENT),
          Member.required(PATH, Member.Type.POSITIONS),
          Member.optional(RADIUS, Member.Type.INTEGER));

  private StructureTypes() {}

  /// The kinds as the component registers them, with `types` giving the records of the type a span
  /// names.
  static List<Registration> registrations(Function<Name, Element> types) {
    ElementKind type = ElementKind.dataOnly(new Name(TYPE), TYPE_MEMBERS);
    var span =
        new ElementKind(
            new Name("span"),
            SPAN_MEMBERS,
            List.of(),
            List.of(),
            element -> List.of(sweep(types.apply(element.element(OF_TYPE)), element)));

    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    Lowers ornament = new Lowers.Parts(_ -> Map.of(new Position(0, 0, 0), part("ornament", false)));
    return List.of(
        registration(type, roles),
        registration(span, roles),
        new Registration("ornament", COMPONENT, List.of(), List.of(), List.of(), ornament, roles));
  }

  private static Registration registration(ElementKind kind, Map<String, Role> roles) {
    Lowers lowers =
        kind.dataOnly()
            ? new Lowers.DataOnly()
            : new Lowers.Forms(kind.lowerer(), kind.requiresEmptyForms());
    return new Registration(
        kind.name().text(),
        COMPONENT,
        kind.members(),
        kind.features(),
        kind.reads(),
        lowers,
        new TreeMap<>(roles));
  }

  /// A part named by a word of the records, of a block named for it. A brace's part faces east, so
  /// that an instance turns it the way it climbs.
  static Part part(String word, boolean directional) {
    Map<String, String> properties = directional ? Map.of(FACING, "east") : Map.of();
    return Part.of(BODY, word, new BlockState("fixture:" + word, properties));
  }

  // The sweep of a span: its path, walked with the span's radius at each inner corner when it has
  // one, and the type's records laid on the span's stations.
  private static Form.Sweep sweep(Element type, Element span) {
    List<Position> corners = span.positions(PATH);
    long radius = span.has(RADIUS) ? span.integer(RADIUS) : 0;
    var radii = new ArrayList<Long>();
    for (int i = 0; i < corners.size(); i++) {
      boolean inner = i > 0 && i + 1 < corners.size();
      radii.add(inner ? radius : 0L);
    }
    Path.Laying laying = radius > 0 ? Path.Laying.WALKED : Path.Laying.SEGMENTED;
    var stations = new Stations(new Path(corners, radii, laying).cells(0).size());

    List<RecordValue> sections = records(type, SECTIONS);
    List<RecordValue> curves = records(type, CURVES);
    boolean fixed = curves.isEmpty() && sections.stream().noneMatch(r -> r.has(AT));
    List<Section> profile =
        fixed ? sections.stream().map(StructureTypes::section).toList() : List.of();
    List<Key> keys = fixed ? List.of() : stations.keys(sections, curves);

    return new Form.Sweep(
        corners.stream().<Anchor>map(Anchor.At::new).toList(),
        radii,
        laying,
        profile,
        records(type, SLOTS).stream().map(StructureTypes::slot).toList(),
        keys,
        records(type, BRACES).stream().map(stations::brace).toList());
  }

  private static List<RecordValue> records(Element type, Name member) {
    var records = new ArrayList<RecordValue>();
    int count = type.has(member) ? type.count(member) : 0;
    for (int i = 0; i < count; i++) {
      records.add(type.record(member, i));
    }
    return records;
  }

  private static Section section(RecordValue record) {
    long up = record.integer(UP);
    return new Section(
        integer(record, ACROSS),
        up,
        record.has(TOP) ? record.integer(TOP) : up,
        part(record.name(PART).text(), false),
        line(record));
  }

  private static Optional<Name> line(RecordValue record) {
    return record.has(LINE) ? Optional.of(record.name(LINE)) : Optional.empty();
  }

  private static Slot slot(RecordValue record) {
    return new Slot(
        record.name(NAME),
        integer(record, ACROSS),
        integer(record, UP),
        record.integer(EVERY),
        record.has(FOLLOWS) ? Optional.of(record.name(FOLLOWS)) : Optional.empty());
  }

  // An optional integer field, 0 when the record leaves it out.
  private static long integer(RecordValue record, Name field) {
    return record.has(field) ? record.integer(field) : 0;
  }

  /// The stations of one span, numbered from 0 to `count - 1`, which turn the places a type gives
  /// relative to the span into station indexes.
  private record Stations(int count) {
    // The station nearest a fraction of the span, or the number of stations nearest a signed
    // fraction of its length: `fraction * (count - 1)` rounded half up in exact integers.
    long of(Rational fraction) {
      long length = count - 1L;
      return Math.floorDiv(
          2 * fraction.numerator() * length + fraction.denominator(), 2 * fraction.denominator());
    }

    // The height of a curve at a station: a parabola through its ends at the first and the last
    // station and its middle halfway, rounded half up in exact integers.
    long height(RecordValue curve, int station) {
      long length = count - 1L;
      long ends = curve.integer(ENDS);
      long rise = (curve.integer(MIDDLE) - ends) * 4 * station * (length - station);
      long square = length * length;
      return Math.floorDiv(2 * (ends * square + rise) + square, 2 * square);
    }

    // A key at the first station and at each station whose sections differ from the station
    // before: the sections at every station in the order of the records, then the curves at their
    // heights, then each section placed at this station.
    List<Key> keys(List<RecordValue> sections, List<RecordValue> curves) {
      var keys = new ArrayList<Key>();
      List<Section> before = List.of();
      for (int station = 0; station < count; station++) {
        List<Section> here = at(station, sections, curves);
        if (station == 0 || !here.equals(before)) {
          keys.add(new Key(new Place.Station(station), here));
        }
        before = here;
      }
      return keys;
    }

    private List<Section> at(int station, List<RecordValue> sections, List<RecordValue> curves) {
      var here = new ArrayList<Section>();
      sections.stream().filter(r -> !r.has(AT)).map(StructureTypes::section).forEach(here::add);
      for (RecordValue curve : curves) {
        long height = height(curve, station);
        Part part = part(curve.name(PART).text(), false);
        here.add(new Section(integer(curve, ACROSS), height, height, part, line(curve)));
      }

      sections.stream()
          .filter(r -> r.has(AT) && of(r.number(AT)) == station)
          .map(StructureTypes::section)
          .forEach(here::add);
      return here;
    }

    // A brace whose places are fractions of the span is laid at the stations nearest them. One
    // without `every` stands once: it repeats every `count` stations, and no station lies that far
    // past its start.
    Brace brace(RecordValue record) {
      long step = record.has(REACH) ? of(record.number(REACH)) : integer(record, STEP);
      long start = record.has(AT) ? of(record.number(AT)) : integer(record, START);
      long every = record.has(EVERY) ? record.integer(EVERY) : count;
      var parts =
          new Brace.Parts(
              part(record.name(FLAT).text(), true),
              part(record.name(GENTLE).text(), true),
              part(record.name(DIAGONAL).text(), true),
              part(record.name(STEEP).text(), true));

      return new Brace(
          new Brace.End(record.name(FROM), integer(record, FROM_ACROSS), integer(record, FROM_UP)),
          new Brace.End(record.name(TO), integer(record, TO_ACROSS), integer(record, TO_UP)),
          step,
          every,
          start,
          parts);
    }
  }
}

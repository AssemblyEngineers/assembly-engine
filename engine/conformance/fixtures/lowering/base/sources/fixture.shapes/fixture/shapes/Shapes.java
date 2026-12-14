package fixture.shapes;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The component of the lowering fixtures. Its kinds and roles are those of `kinds.txt` and
/// `roles.txt`, and what each lowerer gives is what the cases' `lowered.txt` lists. Every rule this
/// class probes ends the plan with an `IllegalStateException` when the engine breaks it, so a case
/// that expects a plan fails. It names only what the allow-list gives, so its lowerers are one
/// class, `Kind`, rather than lambdas, and its part lowerer is the class `Fitting`.
public final class Shapes implements Component {
  private static final Class<?> NPE = NullPointerException.class;
  private static final Class<?> IAE = IllegalArgumentException.class;
  private static final Class<?> ISE = IllegalStateException.class;

  // The names of the members, marks and slots the kinds declare and give.
  private static final Name ACROSS = new Name("across");
  private static final Name AT = new Name("at");
  private static final Name BASE = new Name("base");
  private static final Name BEND = new Name("bend");
  private static final Name BLOCK = new Name("block");
  private static final Name BODY = new Name("body");
  private static final Name DATA = new Name("data");
  private static final Name END = new Name("end");
  private static final Name EVERY = new Name("every");
  private static final Name FROM = new Name("from");
  private static final Name LEVEL = new Name("level");
  private static final Name LIFT = new Name("lift");
  private static final Name MODE = new Name("mode");
  private static final Name ON = new Name("on");
  private static final Name PASS = new Name("pass");
  private static final Name POSTS = new Name("posts");
  private static final Name ROLE = new Name("role");
  private static final Name SLOT = new Name("slot");
  private static final Name START = new Name("start");
  private static final Name TO = new Name("to");
  private static final Name TOP = new Name("top");
  private static final Name TURNS = new Name("turns");
  private static final Name UP = new Name("up");
  private static final Name VARIANT = new Name("variant");
  private static final Name LATE = new Name("late");
  private static final Name ABSENT = new Name("absent");
  private static final RoleName BODY_ROLE = new RoleName("shapes:body");
  private static final RoleName SURFACE_ROLE = new RoleName("shapes:surface");
  private static final RoleName EARTH_ROLE = new RoleName("shapes:earth");

  // Every extension element the cases lower, in the order the engine lowers them in each case:
  // code point order of the names, with a reader after the elements it reads. So each element is
  // lowered at most once and in that order, and one the engine must not lower is not here.
  private static final String[] ORDER = {
    "alpha",
    "arrow",
    "bank",
    "beam",
    "bed",
    "beta",
    "bog",
    "bomb",
    "clean",
    "crate",
    "cut",
    "delta",
    "dot",
    "duct",
    "dune",
    "entity",
    "everything",
    "gamma",
    "gap",
    "glow",
    "heap",
    "hill",
    "kerb",
    "knoll",
    "lane",
    "ledge",
    "left",
    "loose",
    "many",
    "mark",
    "moss",
    "mound",
    "odd_property",
    "odd_value",
    "outside",
    "overlap",
    "path",
    "pipe",
    "pit",
    "post",
    "right",
    "rim",
    "road",
    "shielded",
    "shine",
    "soil",
    "spot",
    "stub",
    "tube",
    "tunnel",
    "unknown",
    "unlisted",
    "walk",
    "zebra",
    "zeta",
    "cairn",
    "podium",
    "bust",
    "lantern",
    "obelisk",
    "cinder",
    "pyre",
    "mist",
    "scout",
    "rook",
    "slab",
    "smoke",
    "torch",
    "veil",
    "wisp",
    "crier",
    "scree",
    "spire",
    "watch",
    "brink",
    "causeway",
    "cleat",
    "fender",
    "ghost",
    "hollow",
    "hull",
    "husk",
    "knob",
    "loop",
    "nail",
    "pair",
    "peg",
    "quay",
    "rivet",
    "scrap",
    "spine",
    "stake",
    "tack",
    "twins",
    "verge",
    "wreck",
    "slate",
    "tablet",
    "tile"
  };

  // The elements a named anchor may name, by the integer member that chooses one, since a member
  // gives a string only as a resource id, which has a colon that no element name has.
  private static final String[] NAMES = {
    "alpha", "beta", "gamma", "delta", "zeta", "stub", "nobody", "road"
  };

  // The index in ORDER of the element lowered last in this load, or -1 before the first.
  private static int last = -1;

  private Registry registry;
  private Role solid;
  private Role earth;
  private Role surface;
  private Role envelope;
  private Role overlay;
  private Role glaze;

  @Override
  public void register(Registry registry) {
    this.registry = registry;
    Member at = member(AT, Member.Type.BOX);
    solid = role(registry, "body", SpatialClass.BODY, Scope.UNSCOPED);
    earth = role(registry, "earth", SpatialClass.EARTH, Scope.UNSCOPED);
    surface = role(registry, "surface", SpatialClass.SURFACE, Scope.SCOPED);
    envelope = role(registry, "envelope", SpatialClass.ENVELOPE, Scope.UNSCOPED);
    overlay = role(registry, "overlay", SpatialClass.OVERLAY, Scope.UNSCOPED);
    glaze = role(registry, "glaze", SpatialClass.OVERLAY, Scope.SCOPED);
    // A message joins only strings, since `javac` joins another object through
    // `String.valueOf`, which the allow-list does not give.
    named(solid, "shapes:body", SpatialClass.BODY, Scope.UNSCOPED);
    named(earth, "shapes:earth", SpatialClass.EARTH, Scope.UNSCOPED);
    named(surface, "shapes:surface", SpatialClass.SURFACE, Scope.SCOPED);
    named(envelope, "shapes:envelope", SpatialClass.ENVELOPE, Scope.UNSCOPED);
    named(overlay, "shapes:overlay", SpatialClass.OVERLAY, Scope.UNSCOPED);
    named(glaze, "shapes:glaze", SpatialClass.OVERLAY, Scope.SCOPED);

    registry.elementKind(new ElementKind(new Name("marker")));
    kind(
        "pillar",
        List.of(
            member(BASE, Member.Type.RESOURCE_ID),
            member(BODY, Member.Type.BOX),
            member(LIFT, Member.Type.INTEGER)),
        Kind.PILLAR);
    kind("ranked", List.of(at), Kind.RANKED);
    kind("stated", List.of(at, member(VARIANT, Member.Type.INTEGER)), Kind.STATED);
    kind("huge", List.of(), Kind.HUGE);
    kind("refusing", List.of(), Kind.REFUSING);
    kind("throwing", List.of(), Kind.THROWING);
    kind("erring", List.of(), Kind.ERRING);
    kind("sneaky", List.of(), Kind.SNEAKY);
    kind("nothing", List.of(), Kind.NOTHING);
    kind("stranger", List.of(at), Kind.STRANGER);
    Member turns = member(TURNS, Member.Type.INTEGER);
    Member block = member(BLOCK, Member.Type.RESOURCE_ID);
    Member pass = member(PASS, Member.Type.RESOURCE_ID);
    kind("stamp", List.of(at, turns), Kind.STAMP);
    kind("single", List.of(at, turns, block), Kind.SINGLE);
    kind(
        "swept",
        List.of(
            member(START, Member.Type.BOX),
            member(BEND, Member.Type.BOX),
            member(END, Member.Type.BOX)),
        Kind.SWEPT);
    kind("fill", List.of(at, block, pass), Kind.FILL);
    kind("strip", List.of(at, block), Kind.STRIP);
    kind("beacon", List.of(at), Kind.BEACON);
    kind("lamp", List.of(at, pass), Kind.LAMP);
    kind(
        "bridge",
        List.of(member(FROM, Member.Type.INTEGER), member(TO, Member.Type.INTEGER)),
        Kind.BRIDGE);
    kind("pit", List.of(member(ON, Member.Type.INTEGER)), Kind.PIT);
    kind("twice", List.of(), Kind.TWICE);
    kind("piece", List.of(at, block, member(ROLE, Member.Type.INTEGER)), Kind.PIECE);
    kind("tower", List.of(at), Kind.TOWER);
    reads(at);
    slots(block);
  }

  private static Member member(Name name, Member.Type type) {
    return new Member(name, type);
  }

  private static Role role(Registry registry, String name, SpatialClass spatialClass, Scope scope) {
    return registry.role(new RoleDeclaration(new Name(name), spatialClass, scope));
  }

  // That the registry named a role by the component's last id segment, a colon and the name it was
  // given, with the class and scope it was given.
  private static void named(Role role, String name, SpatialClass spatialClass, Scope scope) {
    check(
        role.equals(new Role(new RoleName(name), spatialClass, scope)),
        "R-LOWER-15: " + role.name().text());
  }

  private void kind(String name, List<Member> members, int kind) {
    kind(name, members, List.of(), List.of(), kind);
  }

  private void kind(
      String name, List<Member> members, List<Member> features, List<Read> reads, int kind) {
    registry.elementKind(
        new ElementKind(new Name(name), members, features, reads, new Kind(kind, this)));
  }

  // Registers the kinds whose sweeps have slots and the one part kind.
  private void slots(Member block) {
    Member mode = member(MODE, Member.Type.INTEGER);
    kind(
        "track",
        List.of(
            member(START, Member.Type.BOX),
            member(BEND, Member.Type.BOX),
            member(END, Member.Type.BOX),
            member(ACROSS, Member.Type.INTEGER),
            member(UP, Member.Type.INTEGER),
            member(EVERY, Member.Type.INTEGER)),
        Kind.TRACK);
    kind("twin", List.of(mode), Kind.TWIN);
    registry.partKind(new PartKind(new Name("bollard"), List.of(block, mode), new Fitting(this)));
  }

  // Registers the kinds that publish and read.
  private void reads(Member at) {
    Member on = member(ON, Member.Type.ELEMENT);
    Member mode = member(MODE, Member.Type.INTEGER);
    Member level = member(LEVEL, Member.Type.INTEGER);
    Read ofBody = new Read.OfFacet(ON, BODY_ROLE);
    List<Member> levels = List.of(level);
    kind("plinth", List.of(at, level), levels, List.of(), Kind.PLINTH);
    kind(
        "statue",
        List.of(on),
        List.of(),
        List.of(new Read.OfFeature(ON, LEVEL), ofBody, new Read.OfFacet(ON, SURFACE_ROLE)),
        Kind.STATUE);
    kind("shadow", List.of(mode, on), List.of(), List.of(ofBody), Kind.SHADOW);
    kind("herald", List.of(mode), levels, List.of(), Kind.HERALD);
    kind("reader", List.of(at, member(DATA, Member.Type.DATA_FILE)), Kind.READER);
  }

  /// The lowerer of one kind, chosen by its number.
  private static final class Kind implements Lowerer {
    static final int NONE = 0;
    static final int PILLAR = 1;
    static final int RANKED = 2;
    static final int STATED = 3;
    static final int HUGE = 4;
    static final int REFUSING = 5;
    static final int THROWING = 6;
    static final int ERRING = 7;
    static final int SNEAKY = 8;
    static final int NOTHING = 9;
    static final int STRANGER = 10;
    static final int STAMP = 11;
    static final int SINGLE = 12;
    static final int SWEPT = 13;
    static final int FILL = 14;
    static final int STRIP = 15;
    static final int BEACON = 16;
    static final int LAMP = 17;
    static final int BRIDGE = 18;
    static final int PIT = 19;
    static final int TWICE = 20;
    static final int PIECE = 21;
    static final int PLINTH = 22;
    static final int STATUE = 23;
    static final int SHADOW = 24;
    static final int HERALD = 25;
    static final int TOWER = 26;
    static final int TRACK = 27;
    static final int TWIN = 28;
    static final int READER = 29;

    private final int kind;
    private final Shapes shapes;

    Kind(int kind, Shapes shapes) {
      this.kind = kind;
      this.shapes = shapes;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (kind == NONE) {
        return List.of();
      }
      guard(element);
      switch (kind) {
        case PILLAR:
          return shapes.pillar(element);
        case RANKED:
          return shapes.ranked(element);
        case STATED:
          return shapes.stated(element);
        case HUGE:
          return List.of(
              new Form.Solid(huge(), Part.of(shapes.solid, "huge", state("minecraft:glass"))));
        case REFUSING:
          throw new LoweringRefusal();
        case THROWING:
          return negative(-1);
        case ERRING:
          throw new AssertionError("thrown by the lowerer of erring");
        case SNEAKY:
          // `lower` declares only a refusal, and this throws a checked exception all the same.
          return Shapes.<RuntimeException>sneak(new Exception("thrown by the lowerer of sneaky"));
        case NOTHING:
          return null;
        case STRANGER:
          return List.of(stranger(element));
        case STAMP:
          return shapes.stamp(element);
        case SINGLE:
          return List.of(shapes.singleStamp(element));
        case SWEPT:
          return shapes.swept(element);
        case FILL:
          return List.of(
              new Form.Columns(
                  element.box(AT),
                  Part.of(shapes.solid, "fill", state(element.resourceId(BLOCK))),
                  List.of(element.resourceId(PASS))));
        case STRIP:
          return List.of(new Form.Removal(element.box(AT), List.of(element.resourceId(BLOCK))));
        case BEACON:
          return shapes.beacon(element);
        case LAMP:
          return shapes.lamp(element);
        case BRIDGE:
          return shapes.bridge(element);
        case PIT:
          return List.of(shapes.pitStamp(element));
        case TWICE:
          // Two marks of one name, which give the element `duplicate_mark`.
          return List.of(
              new Form.Mark(TOP, new Anchor.At(new Position(0, 0, 0))),
              new Form.Mark(TOP, new Anchor.At(new Position(1, 1, 1))));
        case PIECE:
          return List.of(new Form.Solid(element.box(AT), shapes.piece(element)));
        case PLINTH:
          // Grass filling `at`, publishing the member `level` as the feature of that name.
          return List.of(
              new Form.Solid(
                  element.box(AT), Part.of(shapes.solid, "plinth", state("minecraft:grass_block"))),
              new Form.Feature(LEVEL, new Value.OfInteger(element.integer(LEVEL))));
        case STATUE:
          return shapes.statue(element);
        case SHADOW:
          return shapes.shadow(element);
        case HERALD:
          return herald(element.integer(MODE));
        case TOWER:
          return shapes.tower(element);
        case TRACK:
          return shapes.track(element);
        case TWIN:
          return twin(element.integer(MODE));
        case READER:
          return shapes.reader(element);
        default:
          throw new IllegalStateException("no kind " + kind);
      }
    }
  }

  /// The part lowerer of `bollard`, a class of its own since a `Lowerer` and a `PartLowerer` each
  /// declare a `lower` of one element.
  private static final class Fitting implements PartLowerer {
    private final Shapes shapes;

    Fitting(Shapes shapes) {
      this.shapes = shapes;
    }

    @Override
    public Map<Position, Part> lower(Element element) throws LoweringRefusal {
      guard(element);
      return shapes.bollard(element);
    }
  }

  // Lowering runs after the registry has reported the result of registration.
  private void checkRegistryClosed() {
    Lowerer none = new Kind(Kind.NONE, this);
    Throwable thrown = null;
    try {
      registry.elementKind(new ElementKind(LATE));
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, ISE, "R-LOWER-19: a kind by its name");
    thrown = null;
    try {
      registry.elementKind(new ElementKind(LATE, List.of(), List.of(), List.of(), none));
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, ISE, "R-LOWER-19: a kind with a lowerer");
    thrown = null;
    try {
      registry.role(new RoleDeclaration(LATE, SpatialClass.BODY, Scope.UNSCOPED));
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, ISE, "R-LOWER-19: a role");
  }

  // A pillar of `base` filling `body` moved up by `lift`, after probing the registry and the
  // element, which gives only the members its kind declares with their types and refuses a null
  // name.
  private List<Form> pillar(Element element) {
    checkRegistryClosed();
    Throwable thrown = null;
    try {
      element.box(ABSENT);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-LOWER-26: no member");
    thrown = null;
    try {
      element.integer(BODY);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-LOWER-26: a box as an integer");
    thrown = null;
    try {
      element.resourceId(LIFT);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-LOWER-26: an integer as a resource id");
    thrown = null;
    try {
      element.box(BASE);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-LOWER-26: a resource id as a box");
    thrown = null;
    try {
      element.box(null);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-LOWER-27: a box");
    thrown = null;
    try {
      element.integer(null);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-LOWER-27: an integer");
    thrown = null;
    try {
      element.resourceId(null);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-LOWER-27: a resource id");
    Box box = element.box(BODY);
    long up = element.integer(LIFT);
    Box lifted =
        new Box(
            new Position(box.min().x(), box.min().y() + up, box.min().z()),
            new Position(box.max().x(), box.max().y() + up, box.max().z()));
    return List.of(
        new Form.Solid(lifted, Part.of(solid, "pillar", state(element.resourceId(BASE)))));
  }

  // A solid of `at` whose block the first byte of the data file `data` picks: `a` is stone, `b` is
  // dirt, any other byte is bedrock, and an empty file is refused. It probes the element and
  // the buffer first.
  private List<Form> reader(Element element) throws LoweringRefusal {
    Throwable thrown = null;
    try {
      element.dataFile(AT);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-LOWER-292: a box as a data file");
    thrown = null;
    try {
      element.dataFile(ABSENT);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-LOWER-292: no member");
    thrown = null;
    try {
      element.box(DATA);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-LOWER-26: a data file as a box");
    thrown = null;
    try {
      element.dataFile(null);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-LOWER-293");
    ByteBuffer first = element.dataFile(DATA);
    ByteBuffer second = element.dataFile(DATA);
    int size = first.remaining();
    if (size == 0) {
      throw new LoweringRefusal();
    }
    // Reading from one buffer moves its position and no other's, and a buffer starts at position
    // 0 with every byte of the file left.
    check(second.remaining() == size, "R-LOWER-291: a second buffer is shorter");
    byte head = first.get();
    check(first.remaining() == size - 1, "R-LOWER-290: the position did not move by one");
    check(second.remaining() == size, "R-LOWER-291: a read moved another buffer");
    check(second.get(0) == head, "R-LOWER-290: the buffers hold other bytes");
    check(element.dataFile(DATA).remaining() == size, "R-LOWER-291: a new buffer is shorter");
    String block =
        head == 'a' ? "minecraft:stone" : head == 'b' ? "minecraft:dirt" : "minecraft:bedrock";
    return List.of(new Form.Solid(element.box(AT), Part.of(solid, "reader", state(block))));
  }

  // A grass block filling `at` in a state the registry dump does not list: with `snowy` at a value
  // it does not have for `variant` 0, and with a property it does not have otherwise.
  private List<Form> stated(Element element) {
    BlockState content =
        element.integer(VARIANT) == 0
            ? state("minecraft:grass_block", "snowy", "maybe")
            : state("minecraft:grass_block", "colour", "red");
    return List.of(new Form.Solid(element.box(AT), Part.of(solid, "stated", content)));
  }

  // The role of `body` but scoped, which the component never registered.
  private static Form.Solid stranger(Element element) {
    return new Form.Solid(
        element.box(AT),
        Part.of(
            new Role(BODY_ROLE, SpatialClass.BODY, Scope.SCOPED),
            "stranger",
            state("minecraft:dirt")));
  }

  // The part of `block` under the role that `role` picks, for composition across elements: 0 body,
  // 1 surface, 2 overlay, 3 envelope, 4 firm earth, 5 yielding earth and 6 glaze, an overlay under
  // a scoped role.
  private Part piece(Element element) {
    BlockState content = state(element.resourceId(BLOCK));
    long role = element.integer(ROLE);
    if (role == 0) {
      return Part.of(solid, "piece", content);
    } else if (role == 1) {
      return Part.of(surface, "piece", content);
    } else if (role == 2) {
      return Part.of(overlay, "piece", content);
    } else if (role == 3) {
      return Part.of(envelope, "piece", content);
    } else if (role == 6) {
      return Part.of(glaze, "piece", content);
    }
    return Part.earth(earth, "piece", content, role == 4 ? Firmness.FIRM : Firmness.YIELDING);
  }

  // Seven forms over a row of nine cells from the corner `at.min` along x, each cell showing one
  // rule of ranking and composition. The case `composed` lists them.
  private List<Form> ranked(Element element) {
    Position from = element.box(AT).min();
    return List.of(
        new Form.Solid(row(from, 0, 5), Part.of(solid, "b", state("minecraft:dirt"))),
        new Form.Clear(row(from, 0, 0)),
        new Form.Solid(
            row(from, 1, 1),
            Part.of(surface, "a", state("minecraft:grass_block", "snowy", "true"))),
        new Form.Cells(
            Map.of(
                cell(from, 2), Part.of(solid, "c", state("minecraft:grass_block")),
                cell(from, 7), Part.earth(earth, "e", state("minecraft:air"), Firmness.FIRM),
                cell(from, 8), Part.earth(earth, "e", state("minecraft:dirt"), Firmness.YIELDING))),
        new Form.Solid(row(from, 3, 3), Part.of(solid, "b", state("minecraft:bedrock"))),
        new Form.Solid(
            row(from, 4, 4), Part.earth(earth, "z", state("minecraft:grass_block"), Firmness.FIRM)),
        new Form.Clear(row(from, 6, 6)));
  }

  // Five parts placed from the corner `at.min` and turned `turns` times, one for each kind of
  // declared directional property and one that sets none.
  private List<Form> stamp(Element element) {
    return List.of(
        new Form.Stamp(
            new Anchor.At(element.box(AT).min()),
            (int) element.integer(TURNS),
            Map.of(
                new Position(0, 0, 0),
                Part.of(
                    solid,
                    "s",
                    new BlockState(
                        "minecraft:oak_stairs", Map.of("facing", "north", "half", "top"))),
                new Position(1, 0, 0),
                Part.of(solid, "l", state("minecraft:oak_log", "axis", "x")),
                new Position(2, 0, 0),
                Part.of(solid, "d", state("fixture:dial", "rotation", "14")),
                new Position(0, 0, 1),
                Part.of(solid, "f", state("minecraft:oak_fence", "east", "true")),
                new Position(0, 1, 0),
                Part.of(solid, "t", state("minecraft:oak_stairs")))));
  }

  private Form.Stamp singleStamp(Element element) {
    return new Form.Stamp(
        new Anchor.At(element.box(AT).min()),
        (int) element.integer(TURNS),
        Map.of(new Position(0, 0, 0), Part.of(solid, "single", state(element.resourceId(BLOCK)))));
  }

  // A profile of six sections laid along the corners `start.min`, `bend.min` and `end.min`: two
  // on the path ranked by class, two one cell to its right ranked by tag, and two one cell above
  // it of one class and tag, ranked by their order. The two that win to the right and above are
  // of different blocks, so a sweep that took `across` for `up` would show.
  private List<Form> swept(Element element) {
    return List.of(
        new Form.Sweep(
            List.of(
                new Anchor.At(element.box(START).min()),
                new Anchor.At(element.box(BEND).min()),
                new Anchor.At(element.box(END).min())),
            List.of(
                new Section(0, 0, Part.of(surface, "a", state("minecraft:grass_block"))),
                new Section(0, 0, Part.of(solid, "z", state("minecraft:dirt"))),
                new Section(1, 0, Part.of(solid, "c", state("minecraft:stone"))),
                new Section(1, 0, Part.of(solid, "b", state("minecraft:dirt"))),
                new Section(0, 1, Part.of(solid, "d", state("minecraft:stone"))),
                new Section(0, 1, Part.of(solid, "d", state("minecraft:bedrock"))))));
  }

  // Stone filling `at`, with the mark `top` on the cell above the corner `at.max`.
  private List<Form> beacon(Element element) {
    Position top = element.box(AT).max();
    return List.of(
        new Form.Solid(element.box(AT), Part.of(solid, "beacon", state("minecraft:stone"))),
        new Form.Mark(TOP, new Anchor.At(new Position(top.x(), top.y() + 1, top.z()))));
  }

  // A fence on the ground below the corner `at.min`, found by a read that passes `pass` and
  // bedrock.
  private List<Form> lamp(Element element) {
    return List.of(
        new Form.Stamp(
            new Anchor.GroundBelow(
                new Anchor.At(element.box(AT).min()),
                List.of(element.resourceId(PASS), "minecraft:bedrock")),
            0,
            Map.of(new Position(0, 1, 0), Part.of(solid, "lamp", state("minecraft:oak_fence")))));
  }

  // A deck of dirt swept from the mark `top` of the element `from` names to that of the element
  // `to` names, with its own mark `top` on the first.
  private List<Form> bridge(Element element) {
    Anchor from = new Anchor.Named(new Name(NAMES[(int) element.integer(FROM)]), TOP);
    Anchor to = new Anchor.Named(new Name(NAMES[(int) element.integer(TO)]), TOP);
    return List.of(
        new Form.Sweep(
            List.of(from, to),
            List.of(new Section(0, 0, Part.of(solid, "deck", state("minecraft:dirt"))))),
        new Form.Mark(TOP, from));
  }

  // The cell below the mark `top` of the element `on` names, set to air under an `EARTH`
  // role, which composes to air and leaves the cell with no owner.
  private Form.Stamp pitStamp(Element element) {
    return new Form.Stamp(
        new Anchor.Named(new Name(NAMES[(int) element.integer(ON)]), TOP),
        0,
        Map.of(
            new Position(0, -1, 0),
            Part.earth(earth, "pit", state("minecraft:air"), Firmness.FIRM)));
  }

  // Stone, the part tagged `a`, filling `at`, and grass, the part tagged `b`, one cell above the
  // ground a read finds below the cell over `at.max`. When that ground is the cell below the
  // box's top or the one below its bottom, the grass is a cell of the stone's, and the tag `b`
  // ranks over `a`, so a ground that moves by one cell swaps the contents of the same two cells.
  private List<Form> tower(Element element) {
    Box box = element.box(AT);
    Position over = new Position(box.max().x(), box.max().y() + 1, box.max().z());
    return List.of(
        new Form.Solid(box, Part.of(solid, "a", state("minecraft:stone"))),
        new Form.Stamp(
            new Anchor.GroundBelow(new Anchor.At(over), List.of("minecraft:bedrock")),
            0,
            Map.of(new Position(0, 1, 0), Part.of(solid, "b", state("minecraft:grass_block")))));
  }

  // A rail of dirt laid along the corners `start.min`, `bend.min` and `end.min`, with the slot
  // `posts` `across` cells to the path's right, `up` cells above it and every `every` cells along
  // it.
  private List<Form> track(Element element) {
    return List.of(
        new Form.Sweep(
            List.of(
                new Anchor.At(element.box(START).min()),
                new Anchor.At(element.box(BEND).min()),
                new Anchor.At(element.box(END).min())),
            List.of(new Section(0, 0, Part.of(solid, "rail", state("minecraft:dirt")))),
            List.of(
                new Slot(
                    POSTS, element.integer(ACROSS), element.integer(UP), element.integer(EVERY)))));
  }

  // Two slots named `posts` with no sections, in one sweep for `mode` 0 and in two for any other,
  // which end the plan.
  private static List<Form> twin(long mode) {
    List<Anchor> path =
        List.of(new Anchor.At(new Position(1, 0, 1)), new Anchor.At(new Position(3, 0, 1)));
    Slot posts = new Slot(POSTS, 0, 0, 1);
    if (mode == 0) {
      return List.of(new Form.Sweep(path, List.of(), List.of(posts, new Slot(POSTS, 1, 0, 1))));
    }
    return List.of(
        new Form.Sweep(path, List.of(), List.of(posts)),
        new Form.Sweep(path, List.of(), List.of(posts)));
  }

  // The parts of a `bollard` element by its `mode`, after probing the registry and the element:
  // for 0, the block `block` at the point and stairs facing east one cell ahead of it, both tagged
  // `bollard`; for 1, null; for 2, a part of the role `shapes:body` scoped, which the component
  // registered unscoped; for 3, a refusal; and for any other, no part.
  private Map<Position, Part> bollard(Element element) throws LoweringRefusal {
    Throwable thrown = null;
    try {
      registry.partKind(new PartKind(LATE, List.of(), new Fitting(this)));
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, ISE, "R-LOWER-19: a part kind");
    thrown = null;
    try {
      element.box(ON);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-LOWER-26: the host as a box");
    thrown = null;
    try {
      element.resourceId(SLOT);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-LOWER-26: the slot as a resource id");
    thrown = null;
    try {
      element.element(ON);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-READ-8: the host as an element");
    BlockState content = state(element.resourceId(BLOCK));
    long mode = element.integer(MODE);
    if (mode == 0) {
      return Map.of(
          new Position(0, 0, 0),
          Part.of(solid, "bollard", content),
          new Position(1, 0, 0),
          Part.of(solid, "bollard", state("minecraft:oak_stairs", "facing", "east")));
    } else if (mode == 1) {
      return null;
    } else if (mode == 2) {
      return Map.of(
          new Position(0, 0, 0),
          Part.of(new Role(BODY_ROLE, SpatialClass.BODY, Scope.SCOPED), "bollard", content));
    } else if (mode == 3) {
      throw new LoweringRefusal();
    }
    return Map.of();
  }

  private static void checkStatueReadArguments(Element element) {
    Throwable thrown = null;
    try {
      element.element(ABSENT);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-READ-8: no member");
    thrown = null;
    try {
      element.element(null);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-READ-9: an element");
    thrown = null;
    try {
      element.feature(null, LEVEL);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-READ-9: a feature's member");
    thrown = null;
    try {
      element.feature(ON, null);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-READ-9: a feature");
    thrown = null;
    try {
      element.facet(null, BODY_ROLE);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-READ-9: a facet's member");
    thrown = null;
    try {
      element.facet(ON, null);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-READ-9: a facet");
    thrown = null;
    try {
      element.feature(ON, new Name("height"));
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-READ-18: a feature the kind does not read");
    thrown = null;
    try {
      element.facet(ON, EARTH_ROLE);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-READ-20: a role the kind does not read");
  }

  // The top corner cell of the `shapes:body` facet of the element `on` names, copied with its
  // composed content as many cells above it as that element's feature `level` gives, after
  // probing the reads. The one statue a case lowers is `bust`, on `podium`.
  private List<Form> statue(Element element) {
    String on = element.element(ON).text();
    check(((Object) on).equals("podium"), "R-READ-7: " + on);
    checkStatueReadArguments(element);
    Value level = element.feature(ON, LEVEL);
    check(level instanceof Value.OfInteger, "R-READ-17: a feature of another type");
    long up = ((Value.OfInteger) level).integer();

    Facet body = element.facet(ON, BODY_ROLE);
    check(!body.isEmpty(), "R-READ-21: an empty facet of podium's body");
    Box bounds = body.bounds();
    Position min = bounds.min();
    Position top = bounds.max();
    Position above = new Position(top.x(), top.y() + 1, top.z());
    check(body.sets(min) && body.sets(top), "R-READ-21: a corner of the bounds is not set");
    check(!body.sets(above), "R-READ-21: a cell above the bounds is set");
    Throwable thrown = null;
    try {
      body.content(above);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-READ-22: the content of a cell the facet does not hold");
    thrown = null;
    try {
      body.sets(null);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-READ-22: sets");
    thrown = null;
    try {
      body.content(null);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, NPE, "R-READ-22: content");

    Facet surface = element.facet(ON, SURFACE_ROLE);
    check(surface.isEmpty(), "R-READ-21: podium sets a cell under its surface");
    check(!surface.sets(top), "R-READ-21: an empty facet sets a cell");
    thrown = null;
    try {
      surface.bounds();
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, ISE, "R-READ-22: the bounds of an empty facet");
    return List.of(
        new Form.Cells(
            Map.of(
                new Position(top.x(), top.y() + up, top.z()),
                Part.of(solid, "statue", body.content(top)))));
  }

  // For `mode` 0, the top corner cell of the `shapes:body` facet of the element `on` names, copied
  // with its composed content to the cell east of it; for any other, a refusal once the facet is
  // read. It first probes `element` on a member of another type.
  private List<Form> shadow(Element element) throws LoweringRefusal {
    Throwable thrown = null;
    try {
      element.element(MODE);
    } catch (Exception t) {
      thrown = t;
    }
    expect(thrown, IAE, "R-READ-8: an integer as an element");
    Facet body = element.facet(ON, BODY_ROLE);
    if (element.integer(MODE) != 0) {
      throw new LoweringRefusal();
    }
    Position top = body.bounds().max();
    return List.of(
        new Form.Cells(
            Map.of(
                new Position(top.x() + 1, top.y(), top.z()),
                Part.of(solid, "shadow", body.content(top)))));
  }

  // The output wrong in each of six ways, by `mode`: the feature `level` missing, given twice, of
  // another type, and beside a feature the kind does not declare, and then two marks of one name
  // with no `level`, and a part of a role the component did not register before the same two
  // marks.
  private static List<Form> herald(long mode) {
    Form level = new Form.Feature(LEVEL, new Value.OfInteger(1));
    Position origin = new Position(0, 0, 0);
    Form first = new Form.Mark(TOP, new Anchor.At(origin));
    Form second = new Form.Mark(TOP, new Anchor.At(new Position(1, 1, 1)));
    if (mode == 0) {
      return List.of();
    }
    if (mode == 1) {
      return List.of(level, level);
    }
    if (mode == 2) {
      return List.of(new Form.Feature(LEVEL, new Value.OfBox(new Box(origin, origin))));
    }
    if (mode == 4) {
      return List.of(first, second);
    }
    if (mode == 5) {
      Part foreign =
          Part.of(
              new Role(BODY_ROLE, SpatialClass.BODY, Scope.SCOPED),
              "herald",
              state("minecraft:dirt"));
      return List.of(new Form.Solid(new Box(origin, origin), foreign), first, second);
    }
    return List.of(level, new Form.Feature(new Name("height"), new Value.OfInteger(0)));
  }

  private static Box row(Position from, long first, long end) {
    return new Box(cell(from, first), cell(from, end));
  }

  private static Position cell(Position from, long offset) {
    return new Position(from.x() + offset, from.y(), from.z());
  }

  // The largest box a `Box` holds. The bounds are literals, since `javac` names `java.lang.Long`, a
  // class the allow-list does not give, for a use of `Long.MIN_VALUE`.
  private static Box huge() {
    long least = -9223372036854775808L;
    long most = 9223372036854775807L;
    return new Box(new Position(least, least, least), new Position(most, most, most));
  }

  private static BlockState state(String block) {
    return new BlockState(block, Map.of());
  }

  private static BlockState state(String block, String property, String value) {
    return new BlockState(block, Map.of(property, value));
  }

  // Allocates an array of a negative length, which the Java Virtual Machine refuses with an
  // unchecked exception of a class this component never names.
  private static List<Form> negative(int length) {
    Object[] cells = new Object[length];
    throw new IllegalStateException("allocated " + cells.length + " cells");
  }

  private static synchronized void guard(Element element) {
    String name = element.name().text();
    int index = 0;
    while (index < ORDER.length && !((Object) ORDER[index]).equals(name)) {
      index++;
    }
    check(
        index < ORDER.length,
        "R-LOWER-170, R-LOWER-171, R-READ-13, R-READ-14: " + name + " is no element a case lowers");
    if (index <= last) {
      throw new IllegalStateException(
          "R-LOWER-170, R-LOWER-171, R-READ-13: " + name + " lowered after " + ORDER[last]);
    }
    last = index;
  }

  // That a call threw exactly a class, compared by its class literal.
  private static void expect(Throwable thrown, Class<?> type, String rule) {
    if (thrown == null) {
      throw new IllegalStateException(rule + ": threw nothing");
    }
    Object thrownClass = ((Object) thrown).getClass();
    check(thrownClass == type, rule + ": threw another class");
  }

  private static void check(boolean holds, String rule) {
    if (!holds) {
      throw new IllegalStateException(rule);
    }
  }

  @SuppressWarnings("unchecked")
  private static <T extends Throwable> List<Form> sneak(Throwable thrown) throws T {
    throw (T) thrown;
  }
}

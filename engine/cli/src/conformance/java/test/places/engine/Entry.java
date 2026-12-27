package test.places.engine;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.ReferencePlace.Bound;
import org.assemblyengine.extension.api.ReferencePlace.Path;
import org.assemblyengine.extension.api.ReferencePlace.Projection;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A contact across the shared interval of two spans. A style can extend both the end and the
/// outline. A follower has a reliable line only when its guide agrees.
public final class Entry implements Component, Lowerer, ReferencePlace.Calculation {
  private static final String ID = "test.places";
  private static final Name AT = new Name("at");
  private static final Name LINE = new Name("line");
  private static final Name ANSWER = new Name("answer");
  private static final Name STYLE = new Name("style");
  private static final Name EXTENT = new Name("extent");
  private static final Name PLAN = new Name("plan");
  private static final Role BODY =
      new Role(new RoleName("places:contact"), SpatialClass.BODY, Scope.UNSCOPED);
  // Deliberately expose the calculation's side effect to detect any shared generation.
  private static long lastPad;
  private final String rule;
  private final long defaultPad;

  /// The component entry also calculates ordinary interval bounds.
  public Entry() {
    this(9);
  }

  /// The alternate release uses the same implementation with a different scalar fallback.
  Entry(long defaultPad) {
    this.rule = "joint";
    this.defaultPad = defaultPad;
  }

  private Entry(String rule) {
    this.rule = rule;
    this.defaultPad = 9;
  }

  private static final Path LINE_PATH = Path.value("line", Member.Type.POSITIONS);
  private static final List<Path> FOLLOWER =
      List.of(
          LINE_PATH,
          Path.reference(
                  "plan",
                  Member.Type.ELEMENT,
                  ID,
                  "adjustment",
                  List.of(Path.value("pad", Member.Type.INTEGER)))
              .allowOmission(),
          Path.reference("source", Member.Type.ELEMENT, ID, "guide", List.of(LINE_PATH))
              .allowOmission());

  @Override
  public void register(Registry registry) {
    registry.role(new RoleDeclaration(new Name("contact"), SpatialClass.BODY, Scope.UNSCOPED));
    defaults(registry);
    contacts(registry);
    standard(registry);
    staged(registry);
    registry.elementKindWithReferencePlace(
        new ElementKind(
            new Name("follower"),
            List.of(
                new Member(LINE, Member.Type.POSITIONS),
                Member.optional(new Name("source"), Member.Type.ELEMENT),
                Member.optional(PLAN, Member.Type.ELEMENT),
                Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(new Read.OfDigest(PLAN, ANSWER)),
            this),
        new ReferencePlace("copy_1", FOLLOWER, new Entry("follower")));
    registry.elementKind(
        ElementKind.dataOnly(new Name("span"), List.of(new Member(LINE, Member.Type.POSITIONS))));
    registry.elementKind(
        ElementKind.dataOnly(new Name("guide"), List.of(new Member(LINE, Member.Type.POSITIONS))));
    registry.elementKind(
        new ElementKind(
            new Name("reader"),
            List.of(
                new Member(AT, Member.Type.BOX),
                Member.optional(Member.openName(new Name("mode"), new Name("modes"))),
                Member.optional(new Name("note"), Member.Type.INTEGER),
                Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            new Entry("reader")),
        new PeerPlace(List.of(AT), 0, 0, 0, List.of(), List.of(), List.of()));
  }

  /// The follower's solve reads the adjustment first. The place sees the staged design through its
  /// own path, independently of that solved-data dependency.
  private void staged(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("adjustment"),
            List.of(
                new Member(new Name("pad"), Member.Type.INTEGER), Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            this));
    var members =
        List.of(
            new Member(new Name("first"), Member.Type.ELEMENT),
            new Member(new Name("second"), Member.Type.ELEMENT),
            new Member(STYLE, Member.Type.ELEMENT),
            Member.optional(new Name("details"), Member.Type.INTEGER));
    registry.elementKindWithReferencePlace(
        ElementKind.dataOnly(new Name("staged"), members),
        new ReferencePlace(
            "interval_1",
            List.of(
                Path.reference("first", Member.Type.ELEMENT, ID, "follower", FOLLOWER),
                Path.reference("second", Member.Type.ELEMENT, ID, "span", List.of(LINE_PATH)),
                Path.reference(
                    "style",
                    Member.Type.ELEMENT,
                    ID,
                    "adjustment",
                    List.of(Path.value("pad", Member.Type.INTEGER))),
                Path.value("details", Member.Type.INTEGER).allowOmission()),
            new Entry("followed")));
  }

  /// A second source uses a member default. The host of a part is a reference supplied by the
  /// registry, so its line can be projected even when the part declares no writable members.
  private void standard(Registry registry) {
    var pad = Member.optional(new Name("pad"), Member.Type.INTEGER);
    registry.elementKind(
        ElementKind.dataOnly(new Name("scale"), List.of(pad))
            .withPresentation(
                presentation(pad, MemberPresentation.builder().defaultValue(defaultPad).build())));
    var members =
        List.of(
            new Member(new Name("first"), Member.Type.ELEMENT),
            new Member(new Name("second"), Member.Type.ELEMENT),
            new Member(STYLE, Member.Type.ELEMENT),
            Member.optional(new Name("details"), Member.Type.INTEGER));
    registry.elementKindWithReferencePlace(
        ElementKind.dataOnly(new Name("scaled"), members),
        new ReferencePlace(
            "interval_1",
            List.of(
                Path.reference("first", Member.Type.ELEMENT, ID, "span", List.of(LINE_PATH)),
                Path.reference("second", Member.Type.ELEMENT, ID, "span", List.of(LINE_PATH)),
                Path.reference(
                    "style",
                    Member.Type.ELEMENT,
                    ID,
                    "scale",
                    List.of(Path.value("pad", Member.Type.INTEGER))),
                Path.value("details", Member.Type.INTEGER).allowOmission()),
            this));
    registry.elementKindWithReferencePlace(
        ElementKind.dataOnly(
            new Name("framed"), List.of(new Member(new Name("part"), Member.Type.ELEMENT))),
        new ReferencePlace(
            "host_1",
            List.of(
                Path.reference(
                    "part",
                    Member.Type.ELEMENT,
                    ID,
                    "fitting",
                    List.of(
                        Path.reference(
                            "on", Member.Type.ELEMENT, ID, "span", List.of(LINE_PATH))))),
            new Entry("host")));
    registry.partKind(new PartKind(new Name("fitting"), List.of(), new Alternate()));
  }

  /// The same interval can depend on a default, a record or a checked follower.
  private void contacts(Registry registry) {
    var style = Member.optional(STYLE, Member.Type.ELEMENT);
    var members =
        List.of(
            new Member(AT, Member.Type.BOX),
            new Member(new Name("first"), Member.Type.ELEMENT),
            new Member(new Name("second"), Member.Type.ELEMENT),
            style,
            Member.optional(new Name("details"), Member.Type.INTEGER));
    var paths =
        List.of(
            Path.reference("first", Member.Type.ELEMENT, ID, "span", List.of(LINE_PATH)),
            Path.reference("second", Member.Type.ELEMENT, ID, "span", List.of(LINE_PATH)),
            Path.reference(
                "style",
                Member.Type.ELEMENT,
                ID,
                "style",
                List.of(Path.value("pad", Member.Type.INTEGER))),
            Path.value("details", Member.Type.INTEGER).allowOmission());
    registry.elementKindWithReferencePlace(
        ElementKind.dataOnly(new Name("joint"), members)
            .withPresentation(
                presentation(
                    style, MemberPresentation.builder().defaultElement(new Name("t")).build())),
        new ReferencePlace("interval_1", paths, this));
    var layers = Member.records(new Name("layers"), new Member(STYLE, Member.Type.ELEMENT));
    registry.elementKindWithReferencePlace(
        ElementKind.dataOnly(
            new Name("layered"),
            List.of(members.get(0), members.get(1), members.get(2), layers, members.get(4))),
        new ReferencePlace(
            "interval_1",
            List.of(
                paths.get(0),
                paths.get(1),
                Path.records("layers", List.of(paths.get(2))),
                paths.get(3)),
            new Entry("layers")));
    registry.elementKindWithReferencePlace(
        ElementKind.dataOnly(new Name("followed"), members),
        new ReferencePlace(
            "interval_1",
            List.of(
                Path.reference("first", Member.Type.ELEMENT, ID, "follower", FOLLOWER),
                paths.get(1),
                paths.get(2),
                paths.get(3)),
            new Entry("followed")));
    registry.elementKind(
        ElementKind.dataOnly(new Name("broad"), members),
        new PeerPlace(List.of(AT), 0, 0, 0, List.of(), List.of(), List.of()));
  }

  /// A style can inherit an omitted pad, including the setting's registered default.
  private static void defaults(Registry registry) {
    var extent = Member.optional(EXTENT, Member.Type.INTEGER);
    registry.settings(
        new SettingsDeclaration(
            new Name("limits"),
            List.of(extent),
            presentation(extent, MemberPresentation.builder().defaultValue(9).build())));
    var pad = Member.optional(new Name("pad"), Member.Type.INTEGER);
    registry.elementKind(
        ElementKind.dataOnly(
                STYLE, List.of(pad, Member.optional(new Name("note"), Member.Type.INTEGER)))
            .withPresentation(
                presentation(pad, MemberPresentation.builder().inherits(EXTENT).build())));
  }

  private static MemberPresentation.Kind presentation(Member member, MemberPresentation facts) {
    return new MemberPresentation.Kind(
        List.of(new MemberPresentation.Declaration(member, facts, List.of())), List.of());
  }

  @Override
  public Optional<Bound> calculate(Projection design) {
    if (lastPad != 0) throw new IllegalStateException("calculation was reused");
    if (rule.equals("host")) {
      var points = line(design.element("part").element("on"));
      return Optional.of(new Bound(List.of(new Box(points.get(0), points.get(1))), 0, 0, 0));
    }
    if (rule.equals("follower")) return span(design);
    if (rule.equals("followed")) return followed(design);
    if (rule.equals("layers")) {
      var layers = design.records("layers");
      if (layers.size() != 1) return Optional.empty();
      return contact(design, layers.get(0).element("style"));
    }
    return contact(design, design.element("style"));
  }

  /// Restrict this calculation to a straight increasing segment at Y and Z zero.
  private static List<Position> line(Projection design) {
    var points = design.positions("line");
    if (points.size() != 2
        || points.get(0).x() > points.get(1).x()
        || points.get(0).y() != 0
        || points.get(0).z() != 0
        || points.get(1).y() != 0
        || points.get(1).z() != 0) {
      throw new IllegalStateException("unproved segment");
    }
    return points;
  }

  /// A checked follower must copy the complete guide, including its order and height.
  private static List<Position> follower(Projection design) {
    var points = line(design);
    if (design.has("source")) {
      var guide = design.element("source").positions("line");
      if (guide.size() != points.size()
          || !points.get(0).equals(guide.get(0))
          || !points.get(1).equals(guide.get(1))) throw new IllegalStateException("unproved copy");
    }
    return points;
  }

  private static Optional<Bound> span(Projection design) {
    var points = follower(design);
    return Optional.of(new Bound(List.of(new Box(points.get(0), points.get(1))), 0, 0, 0));
  }

  /// Validate the dependency before using the line in the contact.
  private static Optional<Bound> followed(Projection design) {
    follower(design.element("first"));
    return contact(design, design.element("style"));
  }

  /// Enclose the entire shared interval, with the full corner, outer mark and fitting.
  private static Optional<Bound> contact(Projection design, Projection style) {
    var first = line(design.element("first"));
    var second = line(design.element("second"));
    long start = StrictMath.max(first.get(0).x(), second.get(0).x());
    long end = StrictMath.min(first.get(1).x(), second.get(1).x());
    long pad = style.integer("pad");
    lastPad = pad;
    if (start > end || pad < 0) return Optional.empty();
    long side = design.has("details") ? pad : 0;
    long height = design.has("details") ? StrictMath.multiplyExact(2, pad) : 0;
    var box =
        new Box(
            new Position(StrictMath.subtractExact(start, pad), 0, StrictMath.negateExact(side)),
            new Position(StrictMath.addExact(end, pad), height, side));
    return Optional.of(new Bound(List.of(box), 2, 0, 0));
  }

  /// A worker must never receive even the value read by its own excluded candidate.
  public static long lastPad() {
    return lastPad;
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
    if (rule.equals("reader") && element.dataFile(ANSWER).get(0) == 1) {
      var stone = new BlockState("minecraft:stone", Map.of());
      return List.of(new Form.Solid(element.box(AT), Part.of(BODY, "contact", stone)));
    }
    return List.of();
  }
}

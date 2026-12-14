package fixture.presentation;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;

/// Registers the kind `profile`, which declares every presentation fact once and lowers each scalar
/// through the fallback accessors.
public final class Entry implements Component {
  static final Name SHAPE = new Name("shape");
  static final Name STYLE = new Name("style");
  static final Member HEIGHT = Member.optional(new Name("height"), Member.Type.INTEGER);
  static final Member GRADE = Member.optional(Member.number(new Name("grade")));
  static final Member MODE =
      Member.optional(Member.choice(new Name("mode"), "change", "hold", "match"));
  static final Member AREA = Member.required(new Name("area"), Member.Type.BOX);
  static final Member RISE = Member.optional(new Name("rise"), Member.Type.INTEGER);
  static final Member SLOPE = Member.optional(Member.number(new Name("slope")));
  static final Member EDGE = Member.optional(Member.choice(new Name("edge"), "closed", "open"));
  static final Member ROWS = Member.records(new Name("rows"), AREA, RISE, SLOPE, EDGE);
  static final Member MATERIAL = Member.optional(new Name("material"), Member.Type.RESOURCE_ID);

  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    var kind =
        new ElementKind(
            new Name("profile"),
            List.of(HEIGHT, GRADE, MODE, ROWS, MATERIAL),
            List.of(),
            List.of(),
            new Profile(body));
    registry.elementKind(kind.withPresentation(presentation()));
  }

  private static MemberPresentation.Kind presentation() {
    return new MemberPresentation.Kind(
        List.of(height(), grade(), mode(), rows()),
        List.of(
            new MemberPresentation.Group(STYLE, "Style"),
            new MemberPresentation.Group(SHAPE, "Shape")));
  }

  private static MemberPresentation.Declaration height() {
    return HEIGHT.withPresentation(
        MemberPresentation.builder()
            .label("Height")
            .description("Height above the row origin.")
            .unit("blocks")
            .group(SHAPE)
            .defaultValue(3L)
            .minimum(0L)
            .maximum(10L)
            .build());
  }

  private static MemberPresentation.Declaration grade() {
    return GRADE.withPresentation(
        MemberPresentation.builder()
            .label("Grade")
            .defaultValue(new Rational(3, 2))
            .minimum(new Rational(1, 2))
            .maximum(new Rational(5, 2))
            .build());
  }

  private static MemberPresentation.Declaration mode() {
    return MODE.withPresentation(
        MemberPresentation.builder()
            .group(STYLE)
            .defaultValue("hold")
            .choice("hold", "Hold", "Keep the existing profile.")
            .choice("change", "Change", "Use the proposed profile.")
            .build());
  }

  private static MemberPresentation.Declaration rows() {
    var area = AREA.withPresentation(MemberPresentation.builder().label("Area").build());
    var rise =
        RISE.withPresentation(
            MemberPresentation.builder()
                .label("Rise")
                .description("Rise at the row origin.")
                .unit("blocks")
                .group(SHAPE)
                .defaultValue(1L)
                .build());
    var slope =
        SLOPE.withPresentation(
            MemberPresentation.builder().defaultValue(new Rational(5, 2)).build());
    var edge =
        EDGE.withPresentation(
            MemberPresentation.builder()
                .defaultValue("open")
                .choice("open", "Open", "Leave the edge open.")
                .build());
    return ROWS.withPresentation(MemberPresentation.builder().label("Rows").singular("Row").build())
        .withFields(area, rise, slope, edge);
  }
}

package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins that a lowerer reading an optional scalar through the fallback accessor gets the value the
/// design wrote, or else the default the kind's presentation declares, and that nothing else is
/// changed by presenting a member.
class PresentationDefaultsTest {
  private static final Role BODY =
      new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(7, 7, 7));
  private static final Member HEIGHT = Member.optional(new Name("height"), Member.Type.INTEGER);
  private static final Member GRADE = Member.optional(Member.number(new Name("grade")));
  private static final Member MODE =
      Member.optional(Member.choice(new Name("mode"), "change", "hold"));
  private static final Member AT = Member.required(new Name("at"), Member.Type.INTEGER);
  private static final Member RISE = Member.optional(new Name("rise"), Member.Type.INTEGER);
  private static final Member SLOPE = Member.optional(Member.number(new Name("slope")));
  private static final Member EDGE =
      Member.optional(Member.choice(new Name("edge"), "closed", "open"));
  private static final Member RAW = Member.optional(new Name("raw"), Member.Type.INTEGER);
  private static final Member EXTRA = Member.optional(new Name("extra"), Member.Type.INTEGER);
  private static final Member ROWS = Member.records(new Name("rows"), AT, RISE, SLOPE, EDGE, RAW);

  private static MemberPresentation.Declaration declared(Member member, MemberPresentation facts) {
    return member.withPresentation(facts);
  }

  private static MemberPresentation.Kind presentation() {
    var rows =
        declared(ROWS, MemberPresentation.builder().label("Rows").build())
            .withFields(
                declared(RISE, MemberPresentation.builder().defaultValue(1L).build()),
                declared(
                    SLOPE, MemberPresentation.builder().defaultValue(new Rational(5, 2)).build()),
                declared(EDGE, MemberPresentation.builder().defaultValue("open").build()));
    return new MemberPresentation.Kind(
        List.of(
            declared(HEIGHT, MemberPresentation.builder().defaultValue(3L).build()),
            declared(GRADE, MemberPresentation.builder().defaultValue(new Rational(3, 2)).build()),
            declared(MODE, MemberPresentation.builder().defaultValue("hold").build()),
            rows),
        List.of());
  }

  /// Puts each scalar the element reads at x equal to its value and z equal to its position.
  private static final class Reader implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      RecordValue row = element.record(ROWS.name(), 0);
      long[] values = {
        element.integerOrDefault(HEIGHT),
        element.numberOrDefault(GRADE).floor(),
        element.choiceOrDefault(MODE),
        row.integerOrDefault(RISE),
        row.numberOrDefault(SLOPE).floor(),
        row.choiceOrDefault(EDGE)
      };
      var cells = new LinkedHashMap<Position, Part>();
      for (int z = 0; z < values.length; z++) {
        cells.put(
            new Position(values[z], 0, z),
            Part.of(BODY, "read", new BlockState("minecraft:stone", Map.of())));
      }
      return List.of(new Form.Cells(cells));
    }
  }

  private static Set<Position> lowered(
      Map<String, Site.MemberValue> members, Map<String, Site.MemberValue> row) {
    return lowered(members, row, new Reader());
  }

  private static Set<Position> lowered(
      Map<String, Site.MemberValue> members, Map<String, Site.MemberValue> row, Lowerer reader) {
    var all = new LinkedHashMap<>(members);
    all.put("rows", new Site.MemberValue.RecordsValue(List.of(row)));
    var extension =
        new Site.Extension(
            "slab", new Place.Position("slab.ae", 1, 7), "fixture.shapes", "slab", all, Map.of());
    var site =
        new Site(
            "minecraft:overworld", BOUNDS, List.of(), List.of(extension), List.of(), List.of());
    var roles = new TreeMap<String, Role>();
    roles.put("shapes:body", BODY);
    var registration =
        new Registration(
            "slab",
            "fixture.shapes",
            List.of(HEIGHT, GRADE, MODE, ROWS, RAW, EXTRA),
            List.of(),
            List.of(),
            new Lowers.Forms(reader),
            roles,
            presentation());

    List<Lowered> result =
        TestLowering.lower(site, List.of(registration), PlanData.airChunk(), PlanData.registry());

    return Set.copyOf(assertInstanceOf(Lowered.Composed.class, result.getFirst()).cells().keySet());
  }

  @Test
  void anUnsetScalarLowersAsItsDeclaredDefaultInAMemberAndInARecordField() {
    var row = Map.<String, Site.MemberValue>of("at", new Site.MemberValue.IntegerValue(0));

    Set<Position> cells = lowered(Map.of(), row);

    // 3, floor(3/2) = 1, the index of hold = 1, then 1, floor(5/2) = 2 and the index of open = 1.
    assertEquals(
        Set.of(
            new Position(3, 0, 0),
            new Position(1, 0, 1),
            new Position(1, 0, 2),
            new Position(1, 0, 3),
            new Position(2, 0, 4),
            new Position(1, 0, 5)),
        cells);
  }

  @Test
  void aWrittenScalarLowersAsWrittenAndIgnoresTheDefault() {
    var members =
        Map.<String, Site.MemberValue>of(
            "height", new Site.MemberValue.IntegerValue(6),
            "grade", new Site.MemberValue.NumberValue(new Rational(5, 2)),
            "mode", new Site.MemberValue.ChoiceValue("change"));
    var row =
        Map.<String, Site.MemberValue>of(
            "at", new Site.MemberValue.IntegerValue(0),
            "rise", new Site.MemberValue.IntegerValue(0),
            "slope", new Site.MemberValue.NumberValue(new Rational(1, 1)),
            "edge", new Site.MemberValue.ChoiceValue("closed"));

    Set<Position> cells = lowered(members, row);

    assertEquals(
        Set.of(
            new Position(6, 0, 0),
            new Position(2, 0, 1),
            new Position(0, 0, 2),
            new Position(0, 0, 3),
            new Position(1, 0, 4),
            new Position(0, 0, 5)),
        cells);
  }

  @Test
  void bothViewsKeepPresenceAndRefuseAnUnsetScalarWithoutADefault() {
    var row = Map.<String, Site.MemberValue>of("at", new Site.MemberValue.IntegerValue(9));
    var members = Map.<String, Site.MemberValue>of("raw", new Site.MemberValue.IntegerValue(8));
    Lowerer reader =
        element -> {
          RecordValue record = element.record(ROWS.name(), 0);
          assertEquals(8, element.integerOrDefault(RAW));
          assertEquals(9, record.integerOrDefault(AT));
          assertFalse(element.has(HEIGHT.name()));
          assertFalse(record.has(RISE.name()));
          assertThrows(IllegalStateException.class, () -> element.integer(HEIGHT.name()));
          assertThrows(IllegalStateException.class, () -> record.integer(RISE.name()));

          assertThrows(IllegalArgumentException.class, () -> record.integerOrDefault(RAW));
          assertThrows(IllegalArgumentException.class, () -> element.integerOrDefault(EXTRA));
          assertThrows(IllegalArgumentException.class, () -> element.numberOrDefault(HEIGHT));
          var other = Member.required(RAW.name(), Member.Type.INTEGER);
          assertThrows(IllegalArgumentException.class, () -> element.integerOrDefault(other));
          return new Reader().lower(element);
        };

    assertFalse(lowered(members, row, reader).isEmpty());
  }
}

package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.SurveyDeclaration;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.junit.jupiter.api.Test;

/// Which settings of a request a survey accepts, and how it reads them.
class SurveySettingsTest {
  private static final Member WIDTH = Member.optional(new Name("width"), Member.Type.INTEGER);
  private static final Member GRADE = Member.optional(new Name("grade"), Member.Type.NUMBER);
  private static final Member EDGE = Member.choice(new Name("edge"), "open", "closed");
  private static final Member SURFACE =
      Member.optional(new Name("surface"), Member.Type.RESOURCE_ID);
  private static final Member STYLE = Member.openName(new Name("style"), new Name("style"));

  private static OfferedSurvey survey() {
    var registrar = new Registrar("fixture.roads", List.of());
    registrar.survey(
        new SurveyDeclaration(
            new Name("copy"),
            List.of(WIDTH, GRADE, EDGE, SURFACE, STYLE),
            List.of(
                WIDTH.withPresentation(
                    MemberPresentation.builder().minimum(1).maximum(9).defaultValue(3).build()),
                GRADE.withPresentation(
                    MemberPresentation.builder()
                        .minimum(new Rational(1, 4))
                        .maximum(new Rational(2, 1))
                        .defaultValue(new Rational(1, 2))
                        .build())),
            (problem, job) -> new Stopped("", List.of())));
    return registrar.surveys().getFirst();
  }

  private static Optional<String> refused(Map<String, JsonValue> given) {
    return SurveySettings.refused(survey(), given);
  }

  /// The required settings, and one more.
  private static Map<String, JsonValue> with(String name, JsonValue value) {
    var given = new LinkedHashMap<String, JsonValue>();
    given.put("edge", new JsonString("open"));
    given.put("style", new JsonString("plain"));
    given.put(name, value);
    return given;
  }

  @Test
  void acceptsEachTypeInsideItsLimits() {
    for (var accepted :
        List.of(
            with("width", new JsonInteger(1)),
            with("width", new JsonInteger(9)),
            with("grade", new JsonString("1/4")),
            with("grade", new JsonString("2")),
            with("surface", new JsonString("minecraft:stone")),
            with("edge", new JsonString("closed")))) {
      assertEquals(Optional.empty(), refused(accepted), accepted.toString());
    }
  }

  @Test
  void refusesAWrongTypeAValueOutsideItsLimitsAndAnUnreducedNumber() {
    for (var value : List.of(new JsonInteger(0), new JsonInteger(10), new JsonString("3"))) {
      assertEquals(Optional.of("width"), refused(with("width", value)), value.toString());
    }
    for (String text :
        List.of("1/5", "3", "2/4", "0.5", "1/1", "-0", "0/1", "99999999999999999999", "x")) {
      assertEquals(Optional.of("grade"), refused(with("grade", new JsonString(text))), text);
    }
    assertEquals(Optional.of("edge"), refused(with("edge", new JsonString("ajar"))));
    assertEquals(Optional.of("surface"), refused(with("surface", new JsonString("stone"))));
    assertEquals(Optional.of("style"), refused(with("style", new JsonString("Plain"))));
  }

  @Test
  void namesTheFirstWrongSettingInCodePointOrder() {
    assertEquals(Optional.of("edge"), refused(Map.of("width", new JsonInteger(0))));
    assertEquals(Optional.of("aaa"), refused(Map.of("aaa", new JsonInteger(0))));
    assertEquals(Optional.of("style"), refused(Map.of("edge", new JsonString("open"))));
  }

  @Test
  void readsASettingThatIsLeftOutAsAMissingFieldOfARecord() {
    var record = SurveySettings.record(survey(), with("width", new JsonInteger(5)));
    assertTrue(record.has(WIDTH.name()));
    assertFalse(record.has(GRADE.name()));
    assertEquals(5, record.integerOrDefault(WIDTH));
    assertEquals(new Rational(1, 2), record.numberOrDefault(GRADE));
    assertEquals(0, record.choice(EDGE.name()));
  }
}

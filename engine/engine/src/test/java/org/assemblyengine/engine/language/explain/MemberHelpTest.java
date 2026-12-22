package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult.MemberPresentation;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Pins the difference between storage endpoints and exact limits worth showing to an author.
class MemberHelpTest {
  @Test
  void describesIntegerStorageLimitsInTermsOfWhatToWrite() {
    assertHelp(
        "Write a positive whole number (blocks).",
        "INTEGER",
        new JsonInteger(1),
        new JsonInteger(Integer.MAX_VALUE),
        "blocks");
    assertHelp(
        "Write a list of nonnegative whole numbers in brackets (steps per entry).",
        "INTEGERS",
        new JsonInteger(0),
        new JsonInteger(Long.MAX_VALUE),
        "steps");
    assertHelp(
        "Write a whole number (blocks), with a minus sign for negative values.",
        "INTEGER",
        new JsonInteger(Integer.MIN_VALUE),
        new JsonInteger(Integer.MAX_VALUE),
        "blocks");
    assertHelp(
        "Write a whole number, with a minus sign for negative values.",
        "INTEGER",
        new JsonInteger(Long.MIN_VALUE),
        new JsonInteger(Long.MAX_VALUE));
  }

  @Test
  void keepsExactNumbersFractionalWhenOnlyTheBoundsAreIntegral() {
    assertHelp(
        "Write a nonnegative number (degrees) as an integer, decimal or fraction.",
        "NUMBER",
        new JsonString("0"),
        new JsonString(Long.toString(Long.MAX_VALUE)),
        "degrees");
    assertHelp(
        "Write an integer, decimal or fraction.\nLower limit: 1.",
        "NUMBER",
        new JsonString("1"),
        new JsonString(Integer.toString(Integer.MAX_VALUE)));
    assertHelp(
        "Write an integer, decimal or fraction.\nLower limit: 1/2 (m/s).",
        "NUMBER",
        new JsonString("1/2"),
        new JsonString(Long.toString(Long.MAX_VALUE)),
        "m/s");
    assertHelp(
        "Write an integer, decimal or fraction.\nLimits: 1/2 to 2147483647/2.",
        "NUMBER",
        new JsonString("1/2"),
        new JsonString("2147483647/2"));
  }

  @Test
  void keepsFiniteLimitsAndDoesNotMistakeLargerDomainsForNarrowStorage() {
    assertHelp(
        "Write a list of integers in brackets.\nLimits per entry: 0 to 33554432 (blocks).",
        "INTEGERS",
        new JsonInteger(0),
        new JsonInteger(33554432),
        "blocks");
    assertHelp(
        "Write an integer.\nUpper limit: 10 (steps).",
        "INTEGER",
        new JsonInteger(Long.MIN_VALUE),
        new JsonInteger(10),
        "steps");
    assertHelp(
        "Write an integer.\nLower limit: 4.",
        "INTEGER",
        new JsonInteger(4),
        new JsonInteger(Integer.MAX_VALUE));
    assertHelp(
        "Write an integer.\nLimits: -2147483648 to 2147483648.",
        "INTEGER",
        new JsonInteger(Integer.MIN_VALUE),
        new JsonInteger(2147483648L));
    assertHelp(
        "Write an integer, decimal or fraction.\nLimits: -4294967297/2 to 2147483647.",
        "NUMBER",
        new JsonString("-4294967297/2"),
        new JsonString("2147483647"));
    assertHelp(
        "Write an integer.\nLimits: 2147483647 to 2147483647.",
        "INTEGER",
        new JsonInteger(Integer.MAX_VALUE),
        new JsonInteger(Integer.MAX_VALUE));
  }

  @Test
  void distinguishesUnitsAndOneSidedLimitsFromUnspecifiedBounds() {
    assertHelp(
        "Write a list of integers in brackets.\nUnit per entry: mm.", "INTEGERS", null, null, "mm");
    assertHelp(
        "Write an integer, decimal or fraction.\nUpper limit: 3/2.",
        "NUMBER",
        null,
        new JsonString("3/2"));
    assertHelp("Write an integer.\nLower limit: 0.", "INTEGER", new JsonInteger(0), null);
    assertHelp("Write an integer.", "INTEGER", null, null);
  }

  private static void assertHelp(
      String expected,
      String type,
      @Nullable JsonValue minimum,
      @Nullable JsonValue maximum,
      @Nullable String unit) {
    var facts = new LinkedHashMap<String, JsonValue>();
    Optional.ofNullable(minimum).ifPresent(value -> facts.put("minimum", value));
    Optional.ofNullable(maximum).ifPresent(value -> facts.put("maximum", value));
    Optional.ofNullable(unit).ifPresent(value -> facts.put("unit", new JsonString(value)));
    var help =
        MemberHelp.valueHelp(new MemberPresentation(new JsonObject(facts), Map.of()), type, null);
    assertEquals(
        expected, (help.syntax() + help.guidance().map(value -> "\n" + value).orElse("")).strip());
  }

  private static void assertHelp(
      String expected, String type, @Nullable JsonValue minimum, @Nullable JsonValue maximum) {
    assertHelp(expected, type, minimum, maximum, null);
  }
}

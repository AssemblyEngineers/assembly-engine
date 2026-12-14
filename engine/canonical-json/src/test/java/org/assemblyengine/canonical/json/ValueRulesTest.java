package org.assemblyengine.canonical.json;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/// Pins the value rules as the value types enforce them: a string with a lone surrogate and a value
/// nested deeper than 512 cannot be built, so the writer is never given a non-value.
class ValueRulesTest {
  private static final String LONE_HIGH = Character.toString((char) 0xD800);
  private static final String LONE_LOW = Character.toString((char) 0xDC00);

  @Test
  void loneSurrogateReportsTheFirstUnpairedUtf16Index() {
    assertEquals(OptionalInt.empty(), JsonString.loneSurrogate(""));
    assertEquals(OptionalInt.empty(), JsonString.loneSurrogate("valid 😀 text"));
    assertEquals(OptionalInt.of(0), JsonString.loneSurrogate(LONE_HIGH));
    assertEquals(OptionalInt.of(0), JsonString.loneSurrogate(LONE_LOW));
    assertEquals(OptionalInt.of(3), JsonString.loneSurrogate("a😀" + LONE_LOW + LONE_HIGH));
  }

  @Test
  void aStringCannotHoldALoneSurrogate() {
    assertThrows(IllegalArgumentException.class, () -> new JsonString(LONE_HIGH));
    assertThrows(IllegalArgumentException.class, () -> new JsonString(LONE_LOW));
    assertThrows(IllegalArgumentException.class, () -> new JsonString("a" + LONE_HIGH + "b"));
    // A low surrogate before a high one pairs neither.
    assertThrows(IllegalArgumentException.class, () -> new JsonString(LONE_LOW + LONE_HIGH));
    assertEquals(
        "the string holds a lone surrogate at index 1, which a JSON string cannot hold",
        assertThrows(IllegalArgumentException.class, () -> new JsonString("a" + LONE_HIGH))
            .getMessage());
  }

  @Test
  void aStringCanHoldASurrogatePairAndTheNoncharacters() {
    String pair = Character.toString(0x1F600);
    String noncharacters =
        Character.toString(0xFDD0) + Character.toString(0xFFFE) + Character.toString(0xFFFF);

    assertDoesNotThrow(() -> new JsonString(pair));
    assertDoesNotThrow(() -> new JsonString(noncharacters));
    assertDoesNotThrow(() -> new JsonString(Character.toString(0x10FFFF)));
  }

  @Test
  void anObjectKeyCannotHoldALoneSurrogate() {
    Map<String, JsonValue> members = Map.of(LONE_HIGH, JsonNull.NULL);

    assertThrows(IllegalArgumentException.class, () -> new JsonObject(members));
  }

  @Test
  void keysAreTheSameExactlyWhenTheyHaveTheSameCodePoints() {
    var object = new JsonObject(Map.of("é", JsonNull.NULL, "é", JsonNull.NULL));

    assertEquals(2, object.members().size());
  }

  @Test
  void aValueNestedFiveHundredTwelveDeepIsAValue() {
    assertEquals(512, nestedArrays(512).depth());
    assertEquals(512, nestedObjects(512).depth());
  }

  @Test
  void aValueNestedFiveHundredThirteenDeepIsRefused() {
    assertThrows(IllegalArgumentException.class, () -> nestedArrays(513));
    assertThrows(IllegalArgumentException.class, () -> nestedObjects(513));
  }

  @Test
  void depthCountsContainersAndIsZeroForScalars() {
    var inner = new JsonArray(List.of());
    var mixed =
        new JsonObject(
            Map.of("a", JsonNull.NULL, "b", new JsonArray(List.of(inner, JsonNull.NULL))));

    assertEquals(0, JsonNull.NULL.depth());
    assertEquals(0, new JsonInteger(7).depth());
    assertEquals(0, new JsonString("s").depth());
    assertEquals(1, inner.depth());
    assertEquals(1, new JsonObject(Map.of()).depth());
    assertEquals(3, mixed.depth());
  }

  @Test
  void anArrayKeepsTheElementsItWasBuiltFrom() {
    var elements = new ArrayList<JsonValue>(List.of(new JsonInteger(1)));
    var array = new JsonArray(elements);

    elements.add(new JsonInteger(2));

    assertEquals(List.of(new JsonInteger(1)), array.elements());
  }

  private static JsonValue nestedArrays(int depth) {
    JsonValue value = new JsonArray(List.of());
    for (int i = 1; i < depth; i++) {
      value = new JsonArray(List.of(value));
    }
    return value;
  }

  private static JsonValue nestedObjects(int depth) {
    JsonValue value = new JsonObject(Map.of());
    for (int i = 1; i < depth; i++) {
      value = new JsonObject(Map.of("k", value));
    }
    return value;
  }
}
